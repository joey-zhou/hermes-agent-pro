package io.github.joeyzhou.hermes.ledger;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import io.github.joeyzhou.hermes.audit.AuditEventRecord;
import io.github.joeyzhou.hermes.audit.AuditService;
import io.github.joeyzhou.hermes.common.ApiException;
import io.github.joeyzhou.hermes.common.SecretCrypto;
import io.github.joeyzhou.hermes.config.HermesProperties;
import io.github.joeyzhou.hermes.ledger.entity.HmsUpstreamProvider;
import io.github.joeyzhou.hermes.ledger.entity.HmsVirtualKey;
import io.github.joeyzhou.hermes.ledger.mapper.HmsUpstreamProviderMapper;
import io.github.joeyzhou.hermes.memory.MemoryRoutingService;
import io.github.joeyzhou.hermes.runtime.entity.HmsTenantProfile;
import io.github.joeyzhou.hermes.runtime.mapper.HmsTenantProfileMapper;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * 统一 OpenAI / Anthropic 兼容模型代理：使用 JDK 25 虚拟线程异步流式透传，并在请求前后强制执行硬预算熔断与计费落库。
 */
@Service
public class ModelProxyService {

    private static final Logger log = LoggerFactory.getLogger(ModelProxyService.class);

    private final BudgetService budgetService;
    private final ModelPricingCatalog pricingCatalog;
    private final HmsUpstreamProviderMapper upstreamProviderMapper;
    private final SecretCrypto secretCrypto;
    private final HermesProperties properties;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;
    private final MemoryRoutingService memoryRoutingService;
    private final HmsTenantProfileMapper profileMapper;
    private final AuditService auditService;

    @Autowired
    public ModelProxyService(
            BudgetService budgetService,
            ModelPricingCatalog pricingCatalog,
            HmsUpstreamProviderMapper upstreamProviderMapper,
            SecretCrypto secretCrypto,
            HermesProperties properties,
            ObjectMapper objectMapper,
            ObjectProvider<MemoryRoutingService> memoryRoutingServiceProvider,
            ObjectProvider<HmsTenantProfileMapper> profileMapperProvider,
            ObjectProvider<AuditService> auditServiceProvider
    ) {
        this.budgetService = budgetService;
        this.pricingCatalog = pricingCatalog;
        this.upstreamProviderMapper = upstreamProviderMapper;
        this.secretCrypto = secretCrypto;
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.memoryRoutingService = memoryRoutingServiceProvider != null
                ? memoryRoutingServiceProvider.getIfAvailable() : null;
        this.profileMapper = profileMapperProvider != null
                ? profileMapperProvider.getIfAvailable() : null;
        this.auditService = auditServiceProvider != null
                ? auditServiceProvider.getIfAvailable() : null;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(properties.getRuntime().getConnectTimeoutMs()))
                .executor(Executors.newVirtualThreadPerTaskExecutor())
                .build();
    }

    public ModelProxyService(
            BudgetService budgetService,
            ModelPricingCatalog pricingCatalog,
            HmsUpstreamProviderMapper upstreamProviderMapper,
            SecretCrypto secretCrypto,
            HermesProperties properties,
            ObjectMapper objectMapper
    ) {
        this(budgetService, pricingCatalog, upstreamProviderMapper, secretCrypto, properties, objectMapper,
                null, null, null);
    }

    public ModelProxyService(
            BudgetService budgetService,
            HmsUpstreamProviderMapper upstreamProviderMapper,
            SecretCrypto secretCrypto,
            HermesProperties properties,
            ObjectMapper objectMapper
    ) {
        this(budgetService, new ModelPricingCatalog(properties), upstreamProviderMapper, secretCrypto, properties, objectMapper);
    }

    /**
     * 供上游 Hermes v1.0.0 自定义 OpenAI Provider 启动与运行期拉取可用模型清单。
     */
    public ResponseEntity<?> listModels(String authorizationHeader) {
        String rawVirtualKey = extractBearerToken(authorizationHeader);
        try {
            budgetService.authenticateVirtualKey(rawVirtualKey);
        } catch (ApiException ex) {
            return ResponseEntity.status(ex.getStatus())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(errorBodyMap(ex.getCode(), ex.getMessage()));
        }
        long created = Instant.now().getEpochSecond();
        List<Map<String, Object>> data = pricingCatalog.knownModels().stream()
                .map(id -> Map.<String, Object>of(
                        "id", id,
                        "object", "model",
                        "created", created,
                        "owned_by", "hermes-agent-pro"
                ))
                .toList();
        return ResponseEntity.ok(Map.of("object", "list", "data", data));
    }

    public ResponseEntity<StreamingResponseBody> forwardOpenAiChat(
            String authorizationHeader,
            String userIdHeader,
            String rawRequestBody
    ) {
        return forwardOpenAiChat(authorizationHeader, userIdHeader, null, null, rawRequestBody);
    }

    public ResponseEntity<StreamingResponseBody> forwardOpenAiChat(
            String authorizationHeader,
            String userIdHeader,
            String sensitivityHeader,
            String memoryZoneHeader,
            String rawRequestBody
    ) {
        String rawVirtualKey = extractBearerToken(authorizationHeader);
        return forwardRequest("OPENAI", rawVirtualKey, userIdHeader, null,
                sensitivityHeader, memoryZoneHeader, rawRequestBody);
    }

    public ResponseEntity<StreamingResponseBody> forwardAnthropicMessages(
            String xApiKeyHeader,
            String authorizationHeader,
            String anthropicVersionHeader,
            String userIdHeader,
            String rawRequestBody
    ) {
        return forwardAnthropicMessages(xApiKeyHeader, authorizationHeader, anthropicVersionHeader,
                userIdHeader, null, null, rawRequestBody);
    }

    public ResponseEntity<StreamingResponseBody> forwardAnthropicMessages(
            String xApiKeyHeader,
            String authorizationHeader,
            String anthropicVersionHeader,
            String userIdHeader,
            String sensitivityHeader,
            String memoryZoneHeader,
            String rawRequestBody
    ) {
        String rawVirtualKey = (xApiKeyHeader != null && !xApiKeyHeader.isBlank())
                ? xApiKeyHeader.trim()
                : extractBearerToken(authorizationHeader);
        return forwardRequest("ANTHROPIC", rawVirtualKey, userIdHeader, anthropicVersionHeader,
                sensitivityHeader, memoryZoneHeader, rawRequestBody);
    }

    private ResponseEntity<StreamingResponseBody> forwardRequest(
            String protocol,
            String rawVirtualKey,
            String userIdHeader,
            String anthropicVersionHeader,
            String sensitivityHeader,
            String memoryZoneHeader,
            String rawRequestBody
    ) {
        HmsVirtualKey virtualKey;
        try {
            virtualKey = budgetService.authenticateVirtualKey(rawVirtualKey);
        } catch (ApiException ex) {
            return proxyError(ex.getStatus(), ex.getCode(), ex.getMessage());
        }

        JsonNode requestJson;
        try {
            requestJson = objectMapper.readTree(rawRequestBody);
        } catch (Exception ex) {
            return proxyError(HttpStatus.BAD_REQUEST, "INVALID_JSON", "模型代理请求体不是合法 JSON");
        }

        String model = requestJson.path("model").asString("gpt-4o-mini");
        boolean stream = requestJson.path("stream").asBoolean(false);
        String callerUserId = resolveUserId(userIdHeader, requestJson);
        int estimatedInputTokens = Math.max(32, rawRequestBody.length() / 4);

        MemoryRoutingService.MemoryRouteDecision routeDecision = null;
        if (memoryRoutingService != null) {
            try {
                String effectiveSensitivity = sensitivityHeader;
                if ((effectiveSensitivity == null || effectiveSensitivity.isBlank())
                        && profileMapper != null && virtualKey.getProfileId() != null) {
                    HmsTenantProfile profile = profileMapper.selectById(virtualKey.getProfileId());
                    if (profile != null) {
                        effectiveSensitivity = profile.getSensitivityLevel();
                    }
                }
                routeDecision = memoryRoutingService.resolveRoute(
                        virtualKey.getTenantId(), virtualKey.getDeptId(), virtualKey.getProfileId(),
                        callerUserId, effectiveSensitivity, memoryZoneHeader
                );
            } catch (ApiException ex) {
                return proxyError(ex.getStatus(), ex.getCode(), ex.getMessage());
            }
        }

        BudgetService.BudgetReservation reservation;
        try {
            reservation = budgetService.preCheckAndReserve(virtualKey, model, estimatedInputTokens);
        } catch (ApiException ex) {
            return proxyError(ex.getStatus(), ex.getCode(), ex.getMessage());
        }

        UpstreamTarget upstream = resolveUpstream(protocol);
        String outboundBody = prepareOutboundBody(protocol, requestJson, rawRequestBody, stream);
        String targetUrl = upstream.baseUrl() + ("ANTHROPIC".equals(protocol) ? "/messages" : "/chat/completions");

        HttpRequest.Builder reqBuilder = HttpRequest.newBuilder(URI.create(targetUrl))
                .timeout(Duration.ofMillis(properties.getRuntime().getReadTimeoutMs()))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(outboundBody, StandardCharsets.UTF_8));
        if (routeDecision != null) {
            for (Map.Entry<String, String> entry : routeDecision.toHeaders().entrySet()) {
                reqBuilder.header(entry.getKey(), entry.getValue());
            }
            if (auditService != null) {
                auditService.record(new AuditEventRecord(
                        virtualKey.getTenantId(), virtualKey.getDeptId(), callerUserId, virtualKey.getProfileId(),
                        "MEMORY_ROUTE_INJECTED", model, 0, 0, 0,
                        BigDecimal.ZERO, BigDecimal.ZERO, "ALLOW", null, 200, 0L,
                        "网关注入记忆路由 " + routeDecision.providerType() + ":" + routeDecision.namespace(),
                        null
                ));
            }
        }
        if ("ANTHROPIC".equals(protocol)) {
            if (!upstream.apiKey().isBlank()) {
                reqBuilder.header("x-api-key", upstream.apiKey());
            }
            reqBuilder.header("anthropic-version",
                    (anthropicVersionHeader != null && !anthropicVersionHeader.isBlank())
                            ? anthropicVersionHeader : "2023-06-01");
        } else {
            if (!upstream.apiKey().isBlank()) {
                reqBuilder.header("Authorization", "Bearer " + upstream.apiKey());
            }
        }

        long startNs = System.nanoTime();
        if (stream) {
            return executeStreaming(
                    protocol, virtualKey, reservation, model, callerUserId,
                    estimatedInputTokens, reqBuilder.build(), startNs
            );
        }
        return executeBlocking(
                protocol, virtualKey, reservation, model, callerUserId,
                estimatedInputTokens, reqBuilder.build(), startNs
        );
    }

    private ResponseEntity<StreamingResponseBody> executeBlocking(
            String protocol,
            HmsVirtualKey virtualKey,
            BudgetService.BudgetReservation reservation,
            String model,
            String userId,
            int estimatedInputTokens,
            HttpRequest httpRequest,
            long startNs
    ) {
        try {
            HttpResponse<String> response = httpClient.send(httpRequest, HttpResponse.BodyHandlers.ofString());
            long latencyMs = (System.nanoTime() - startNs) / 1_000_000L;
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                budgetService.releaseReservationOnFailure(reservation);
                return jsonStreamResponse(response.statusCode(), response.body());
            }

            TokenUsage usage = parseBlockingUsage(protocol, response.body(), estimatedInputTokens);
            budgetService.settleUsage(
                    virtualKey, reservation, protocol, model, userId,
                    usage.promptTokens(), usage.completionTokens(), latencyMs, "COMPLETED"
            );
            return jsonStreamResponse(response.statusCode(), response.body());
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            budgetService.releaseReservationOnFailure(reservation);
            return proxyError(HttpStatus.SERVICE_UNAVAILABLE, "UPSTREAM_INTERRUPTED", "上游模型调用被中断");
        } catch (Exception ex) {
            budgetService.releaseReservationOnFailure(reservation);
            log.warn("Upstream blocking proxy call failed protocol={} model={}", protocol, model, ex);
            return proxyError(HttpStatus.BAD_GATEWAY, "UPSTREAM_ERROR", "上游模型服务不可达: " + ex.getMessage());
        }
    }

    private ResponseEntity<StreamingResponseBody> executeStreaming(
            String protocol,
            HmsVirtualKey virtualKey,
            BudgetService.BudgetReservation reservation,
            String model,
            String userId,
            int estimatedInputTokens,
            HttpRequest httpRequest,
            long startNs
    ) {
        HttpResponse<InputStream> response;
        try {
            response = httpClient.send(httpRequest, HttpResponse.BodyHandlers.ofInputStream());
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            budgetService.releaseReservationOnFailure(reservation);
            return proxyError(HttpStatus.SERVICE_UNAVAILABLE, "UPSTREAM_INTERRUPTED", "上游流式调用被中断");
        } catch (Exception ex) {
            budgetService.releaseReservationOnFailure(reservation);
            log.warn("Upstream streaming proxy call failed protocol={} model={}", protocol, model, ex);
            return proxyError(HttpStatus.BAD_GATEWAY, "UPSTREAM_ERROR", "上游模型服务不可达: " + ex.getMessage());
        }

        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            budgetService.releaseReservationOnFailure(reservation);
            try (InputStream errStream = response.body()) {
                String body = new String(errStream.readAllBytes(), StandardCharsets.UTF_8);
                return jsonStreamResponse(response.statusCode(), body);
            } catch (IOException ex) {
                return proxyError(HttpStatus.BAD_GATEWAY, "UPSTREAM_ERROR", "读取上游错误响应失败");
            }
        }

        StreamingResponseBody streamBody = (OutputStream out) -> {
            int promptTokens = 0;
            int completionTokens = 0;
            int streamedChars = 0;
            boolean settled = false;
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(response.body(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    byte[] bytes = (line + "\n").getBytes(StandardCharsets.UTF_8);
                    out.write(bytes);
                    out.flush();

                    if (line.startsWith("data:")) {
                        String payload = line.substring(5).trim();
                        if (!payload.isEmpty() && !"[DONE]".equals(payload)) {
                            StreamChunkUsage parsed = parseStreamChunk(protocol, payload);
                            if (parsed.promptTokens() > 0) {
                                promptTokens = parsed.promptTokens();
                            }
                            if (parsed.completionTokens() > 0) {
                                completionTokens = parsed.completionTokens();
                            }
                            streamedChars += parsed.deltaChars();
                        }
                    }
                }
                int finalPrompt = promptTokens > 0 ? promptTokens : estimatedInputTokens;
                int finalCompletion = completionTokens > 0 ? completionTokens : Math.max(1, streamedChars / 4);
                long latencyMs = (System.nanoTime() - startNs) / 1_000_000L;
                budgetService.settleUsage(
                        virtualKey, reservation, protocol, model, userId,
                        finalPrompt, finalCompletion, latencyMs, "COMPLETED"
                );
                settled = true;
            } finally {
                if (!settled) {
                    long latencyMs = (System.nanoTime() - startNs) / 1_000_000L;
                    int fallbackOut = Math.max(0, streamedChars / 4);
                    if (fallbackOut > 0) {
                        budgetService.settleUsage(
                                virtualKey, reservation, protocol, model, userId,
                                estimatedInputTokens, fallbackOut, latencyMs, "PARTIAL"
                        );
                    } else {
                        budgetService.releaseReservationOnFailure(reservation);
                    }
                }
            }
        };

        return ResponseEntity.ok()
                .header(HttpHeaders.CACHE_CONTROL, "no-cache")
                .header("X-Accel-Buffering", "no")
                .contentType(MediaType.TEXT_EVENT_STREAM)
                .body(streamBody);
    }

    private String prepareOutboundBody(String protocol, JsonNode requestJson, String rawBody, boolean stream) {
        if ("OPENAI".equals(protocol) && stream && requestJson instanceof ObjectNode obj) {
            if (!obj.has("stream_options")) {
                ObjectNode copy = obj.deepCopy();
                copy.putObject("stream_options").put("include_usage", true);
                return objectMapper.writeValueAsString(copy);
            }
        }
        return rawBody;
    }

    private TokenUsage parseBlockingUsage(String protocol, String body, int estimatedInputTokens) {
        try {
            JsonNode root = objectMapper.readTree(body);
            JsonNode usage = root.path("usage");
            if ("ANTHROPIC".equals(protocol)) {
                int in = usage.path("input_tokens").asInt(0);
                int out = usage.path("output_tokens").asInt(0);
                if (in > 0 || out > 0) {
                    return new TokenUsage(in, out);
                }
                String text = root.path("content").path(0).path("text").asString("");
                return new TokenUsage(estimatedInputTokens, Math.max(1, text.length() / 4));
            }
            int in = usage.path("prompt_tokens").asInt(0);
            int out = usage.path("completion_tokens").asInt(0);
            if (in > 0 || out > 0) {
                return new TokenUsage(in, out);
            }
            String text = root.path("choices").path(0).path("message").path("content").asString("");
            return new TokenUsage(estimatedInputTokens, Math.max(1, text.length() / 4));
        } catch (Exception ex) {
            return new TokenUsage(estimatedInputTokens, 16);
        }
    }

    private StreamChunkUsage parseStreamChunk(String protocol, String jsonPayload) {
        try {
            JsonNode node = objectMapper.readTree(jsonPayload);
            if ("ANTHROPIC".equals(protocol)) {
                int in = node.path("message").path("usage").path("input_tokens").asInt(0);
                int out = node.path("usage").path("output_tokens").asInt(0);
                String deltaText = node.path("delta").path("text").asString("");
                return new StreamChunkUsage(in, out, deltaText.length());
            }
            int in = node.path("usage").path("prompt_tokens").asInt(0);
            int out = node.path("usage").path("completion_tokens").asInt(0);
            JsonNode delta = node.path("choices").path(0).path("delta");
            String deltaText = delta.path("content").asString("");
            int chars = deltaText.length();
            if (chars == 0 && delta.has("tool_calls")) {
                chars = delta.path("tool_calls").toString().length();
            }
            return new StreamChunkUsage(in, out, chars);
        } catch (Exception ignored) {
            return new StreamChunkUsage(0, 0, 0);
        }
    }

    private UpstreamTarget resolveUpstream(String protocol) {
        if (upstreamProviderMapper != null) {
            HmsUpstreamProvider provider = upstreamProviderMapper.selectOne(
                    new LambdaQueryWrapper<HmsUpstreamProvider>()
                            .eq(HmsUpstreamProvider::getProtocol, protocol)
                            .eq(HmsUpstreamProvider::getEnabled, true)
                            .orderByAsc(HmsUpstreamProvider::getId)
                            .last("LIMIT 1"));
            if (provider != null && provider.getBaseUrl() != null && !provider.getBaseUrl().isBlank()) {
                String apiKey = secretCrypto.decrypt(provider.getApiKeyCipher());
                return new UpstreamTarget(stripTrailingSlash(provider.getBaseUrl()), apiKey);
            }
        }
        if ("ANTHROPIC".equals(protocol)) {
            return new UpstreamTarget(
                    stripTrailingSlash(properties.getProxy().getAnthropicBaseUrl()),
                    properties.getProxy().getAnthropicApiKey() == null ? "" : properties.getProxy().getAnthropicApiKey()
            );
        }
        return new UpstreamTarget(
                stripTrailingSlash(properties.getProxy().getOpenaiBaseUrl()),
                properties.getProxy().getOpenaiApiKey() == null ? "" : properties.getProxy().getOpenaiApiKey()
        );
    }

    private ResponseEntity<StreamingResponseBody> jsonStreamResponse(int statusCode, String jsonBody) {
        byte[] bytes = (jsonBody == null ? "" : jsonBody).getBytes(StandardCharsets.UTF_8);
        return ResponseEntity.status(statusCode)
                .contentType(MediaType.APPLICATION_JSON)
                .body(out -> {
                    out.write(bytes);
                    out.flush();
                });
    }

    private ResponseEntity<StreamingResponseBody> proxyError(HttpStatus status, String code, String message) {
        byte[] bytes = objectMapper.writeValueAsString(errorBodyMap(code, message)).getBytes(StandardCharsets.UTF_8);
        ResponseEntity.BodyBuilder builder = ResponseEntity.status(status)
                .contentType(MediaType.APPLICATION_JSON);
        // 预算硬熔断或越权记忆拒绝返回 x-should-retry: false，通知上游 SDK 立即中止无意义退避重试。
        if (status == HttpStatus.TOO_MANY_REQUESTS || status == HttpStatus.FORBIDDEN) {
            builder.header("x-should-retry", "false");
        }
        return builder.body(out -> {
            out.write(bytes);
            out.flush();
        });
    }

    private static Map<String, Object> errorBodyMap(String code, String message) {
        return Map.of(
                "error", Map.of(
                        "message", message,
                        "type", code.toLowerCase(),
                        "code", code
                )
        );
    }

    private static String extractBearerToken(String authorizationHeader) {
        if (authorizationHeader == null || authorizationHeader.isBlank()) {
            return "";
        }
        String trimmed = authorizationHeader.trim();
        if (trimmed.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return trimmed.substring(7).trim();
        }
        return trimmed;
    }

    private static String resolveUserId(String headerUserId, JsonNode requestJson) {
        if (headerUserId != null && !headerUserId.isBlank()) {
            return headerUserId.trim();
        }
        String jsonUser = requestJson.path("user").asString("");
        return jsonUser.isBlank() ? null : jsonUser;
    }

    private static String stripTrailingSlash(String url) {
        return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }

    private record UpstreamTarget(String baseUrl, String apiKey) {
    }

    private record TokenUsage(int promptTokens, int completionTokens) {
    }

    private record StreamChunkUsage(int promptTokens, int completionTokens, int deltaChars) {
    }
}
