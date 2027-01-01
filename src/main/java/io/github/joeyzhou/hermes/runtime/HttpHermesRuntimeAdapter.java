package io.github.joeyzhou.hermes.runtime;

import io.github.joeyzhou.hermes.config.HermesProperties;
import io.github.joeyzhou.hermes.runtime.entity.HmsTenantProfile;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Component
public class HttpHermesRuntimeAdapter implements HermesRuntimeAdapter {

    private static final Logger log = LoggerFactory.getLogger(HttpHermesRuntimeAdapter.class);
    private static final String PROTOCOL_VERSION = "hermes-v1.1.2";

    private final HermesProperties properties;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;

    public HttpHermesRuntimeAdapter(HermesProperties properties, ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(properties.getRuntime().getConnectTimeoutMs()))
                .executor(Executors.newVirtualThreadPerTaskExecutor())
                .build();
    }

    @Override
    public String protocolVersion() {
        return PROTOCOL_VERSION;
    }

    @Override
    public RuntimeHealth healthCheck(HmsTenantProfile profile, String apiToken) {
        String baseUrl = normalizeBaseUrl(profile.getEndpointUrl());
        for (String path : List.of("/health", "/v1/models")) {
            try {
                HttpRequest request = withAuth(HttpRequest.newBuilder(URI.create(baseUrl + path)), apiToken)
                        .timeout(Duration.ofMillis(properties.getRuntime().getConnectTimeoutMs()))
                        .GET()
                        .build();
                HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
                if (response.statusCode() >= 200 && response.statusCode() < 300) {
                    return new RuntimeHealth(true, response.statusCode(), PROTOCOL_VERSION, "reachable via " + path);
                }
            } catch (Exception ex) {
                log.debug("Health probe failed for profile={} path={}: {}", profile.getProfileCode(), path, ex.getMessage());
            }
        }
        return new RuntimeHealth(false, 503, PROTOCOL_VERSION, "runtime endpoint unreachable");
    }

    @Override
    public RuntimeChatResult chat(HmsTenantProfile profile, String apiToken, RuntimeChatRequest request) {
        long startNs = System.nanoTime();
        String url = normalizeBaseUrl(profile.getEndpointUrl()) + "/v1/chat/completions";
        try {
            String body = objectMapper.writeValueAsString(buildChatPayload(profile, request, false));
            HttpRequest.Builder builder = withAuth(HttpRequest.newBuilder(URI.create(url)), apiToken)
                    .timeout(Duration.ofMillis(properties.getRuntime().getReadTimeoutMs()))
                    .header("Content-Type", "application/json")
                    .header("X-Hermes-Tenant", profile.getTenantId())
                    .header("X-Hermes-Department", profile.getDeptId())
                    .header("X-Hermes-Profile", profile.getProfileCode());
            // 上游 Hermes v1.1.2 api_server 通过 X-Hermes-Session-Id / X-Hermes-Session-Key 维护会话与长期记忆边界。
            builder.header("X-Hermes-Session-Key",
                    profile.getTenantId() + ":" + profile.getDeptId() + ":" + profile.getProfileCode());
            if (request.sessionId() != null && !request.sessionId().isBlank()) {
                builder.header("X-Hermes-Session-Id", request.sessionId());
            }
            applyRoutingHeaders(builder, request.routingHeaders());
            HttpRequest httpRequest = builder
                    .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> response = httpClient.send(httpRequest, HttpResponse.BodyHandlers.ofString());
            long latencyMs = (System.nanoTime() - startNs) / 1_000_000L;
            if (response.statusCode() == 429) {
                String rawMsg = extractErrorMessage(response.body(), "部门预算已触顶（HTTP 429 Budget Exceeded）");
                return new RuntimeChatResult(
                        429, "", resolveModel(profile, request), 0, 0, latencyMs,
                        true, extractBudgetSummary(rawMsg)
                );
            }
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                String errMsg = extractErrorMessage(response.body(), "Hermes 运行时返回 HTTP " + response.statusCode());
                if (isWrappedBudgetExceeded(errMsg)) {
                    return new RuntimeChatResult(
                            429, "", resolveModel(profile, request), 0, 0, latencyMs,
                            true, extractBudgetSummary(errMsg)
                    );
                }
                return new RuntimeChatResult(
                        response.statusCode(), "", resolveModel(profile, request), 0, 0, latencyMs,
                        false, errMsg
                );
            }
            JsonNode root = objectMapper.readTree(response.body());
            String content = root.path("choices").path(0).path("message").path("content").asString("");
            if (isWrappedBudgetExceeded(content)) {
                return new RuntimeChatResult(
                        429, "", resolveModel(profile, request), 0, 0, latencyMs, true, extractBudgetSummary(content)
                );
            }
            String model = root.path("model").asString(resolveModel(profile, request));
            int promptTokens = root.path("usage").path("prompt_tokens").asInt(0);
            int completionTokens = root.path("usage").path("completion_tokens").asInt(0);
            return new RuntimeChatResult(
                    response.statusCode(), content, model, promptTokens, completionTokens, latencyMs, false, null
            );
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            long latencyMs = (System.nanoTime() - startNs) / 1_000_000L;
            return new RuntimeChatResult(503, "", resolveModel(profile, request), 0, 0, latencyMs, false, "请求被中断");
        } catch (Exception ex) {
            long latencyMs = (System.nanoTime() - startNs) / 1_000_000L;
            log.warn("Failed calling Hermes runtime profile={}", profile.getProfileCode(), ex);
            return new RuntimeChatResult(
                    502, "", resolveModel(profile, request), 0, 0, latencyMs, false,
                    "无法连接 Hermes 运行时实例: " + ex.getMessage()
            );
        }
    }

    @Override
    public void streamChat(
            HmsTenantProfile profile,
            String apiToken,
            RuntimeChatRequest request,
            Consumer<String> onSseData
    ) {
        String url = normalizeBaseUrl(profile.getEndpointUrl()) + "/v1/chat/completions";
        int maxRetries = Math.max(0, properties.getRuntime().getSseMaxRetries());
        long backoffMs = Math.max(0L, properties.getRuntime().getSseRetryBackoffMs());
        String lastEventId = null;
        String payloadJson;
        try {
            payloadJson = objectMapper.writeValueAsString(buildChatPayload(profile, request, true));
        } catch (Exception ex) {
            throw new IllegalStateException("Hermes SSE request serialization failed: " + ex.getMessage(), ex);
        }

        for (int attempt = 0; attempt <= maxRetries; attempt++) {
            try {
                HttpRequest.Builder builder = withAuth(HttpRequest.newBuilder(URI.create(url)), apiToken)
                        .timeout(Duration.ofMillis(properties.getRuntime().getReadTimeoutMs()))
                        .header("Content-Type", "application/json")
                        .header("Accept", "text/event-stream")
                        .header("X-Hermes-Tenant", profile.getTenantId())
                        .header("X-Hermes-Department", profile.getDeptId())
                        .header("X-Hermes-Profile", profile.getProfileCode());
                builder.header("X-Hermes-Session-Key",
                        profile.getTenantId() + ":" + profile.getDeptId() + ":" + profile.getProfileCode());
                if (request.sessionId() != null && !request.sessionId().isBlank()) {
                    builder.header("X-Hermes-Session-Id", request.sessionId());
                }
                applyRoutingHeaders(builder, request.routingHeaders());
                if (lastEventId != null && !lastEventId.isBlank()) {
                    // 断线重连携带 Last-Event-ID，避免上游重放已消费的 SSE 事件。
                    builder.header("Last-Event-ID", lastEventId);
                }
                HttpRequest httpRequest = builder
                        .POST(HttpRequest.BodyPublishers.ofString(payloadJson, StandardCharsets.UTF_8))
                        .build();
                HttpResponse<InputStream> response = httpClient.send(
                        httpRequest, HttpResponse.BodyHandlers.ofInputStream());
                int status = response.statusCode();
                if (status < 200 || status >= 300) {
                    String errorText;
                    try (InputStream errStream = response.body()) {
                        errorText = new String(errStream.readAllBytes(), StandardCharsets.UTF_8);
                    }
                    if (isRetryableGatewayStatus(status) && attempt < maxRetries) {
                        log.warn("Transient SSE HTTP {} for profile={}, retry {}/{}",
                                status, profile.getProfileCode(), attempt + 1, maxRetries);
                        sleepBeforeRetry(backoffMs, attempt);
                        continue;
                    }
                    String code = status == 429 ? "BUDGET_EXCEEDED" : "RUNTIME_ERROR";
                    Map<String, Object> errPayload = Map.of(
                            "error", Map.of(
                                    "code", code,
                                    "status", status,
                                    "message", extractErrorMessage(errorText, "HTTP " + status)
                            )
                    );
                    onSseData.accept(objectMapper.writeValueAsString(errPayload));
                    return;
                }
                try (BufferedReader reader = new BufferedReader(
                        new InputStreamReader(response.body(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        if (line.startsWith("id:")) {
                            String id = line.substring(3).trim();
                            if (!id.isEmpty()) {
                                lastEventId = id;
                            }
                        } else if (line.startsWith("data:")) {
                            String payload = line.substring(5).trim();
                            if (!payload.isEmpty()) {
                                onSseData.accept(payload);
                                if ("[DONE]".equals(payload)) {
                                    return;
                                }
                            }
                        }
                    }
                    return;
                }
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Hermes SSE stream interrupted", ex);
            } catch (IOException ex) {
                if (attempt >= maxRetries) {
                    throw new IllegalStateException(
                            "Hermes SSE stream failed after " + maxRetries + " retries: " + ex.getMessage(), ex);
                }
                log.warn("SSE stream dropped for profile={} (lastEventId={}), retry {}/{}: {}",
                        profile.getProfileCode(), lastEventId, attempt + 1, maxRetries, ex.getMessage());
                try {
                    sleepBeforeRetry(backoffMs, attempt);
                } catch (InterruptedException iex) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("Hermes SSE stream interrupted during backoff", iex);
                }
            }
        }
    }

    private static boolean isRetryableGatewayStatus(int status) {
        return status == 502 || status == 503 || status == 504;
    }

    private static void sleepBeforeRetry(long baseBackoffMs, int attempt) throws InterruptedException {
        if (baseBackoffMs <= 0L) {
            return;
        }
        Thread.sleep(baseBackoffMs * (attempt + 1L));
    }

    @Override
    public JsonNode invokeJsonRpc(
            HmsTenantProfile profile,
            String apiToken,
            String method,
            Map<String, Object> params
    ) {
        String url = normalizeBaseUrl(profile.getEndpointUrl()) + "/rpc";
        Map<String, Object> rpcBody = new LinkedHashMap<>();
        rpcBody.put("jsonrpc", "2.0");
        rpcBody.put("id", UUID.randomUUID().toString());
        rpcBody.put("method", method);
        rpcBody.put("params", params == null ? Map.of() : params);
        try {
            HttpRequest httpRequest = withAuth(HttpRequest.newBuilder(URI.create(url)), apiToken)
                    .timeout(Duration.ofMillis(properties.getRuntime().getReadTimeoutMs()))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(
                            objectMapper.writeValueAsString(rpcBody), StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> response = httpClient.send(httpRequest, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw new IllegalStateException("Hermes JSON-RPC returned HTTP " + response.statusCode());
            }
            return objectMapper.readTree(response.body());
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Hermes JSON-RPC interrupted", ex);
        } catch (IOException ex) {
            throw new IllegalStateException("Hermes JSON-RPC failed: " + ex.getMessage(), ex);
        }
    }

    private Map<String, Object> buildChatPayload(
            HmsTenantProfile profile,
            RuntimeChatRequest request,
            boolean stream
    ) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("model", resolveModel(profile, request));
        payload.put("stream", stream);
        if (request.userId() != null && !request.userId().isBlank()) {
            payload.put("user", request.userId());
        }
        if (request.sessionId() != null && !request.sessionId().isBlank()) {
            payload.put("session_id", request.sessionId());
        }
        payload.put("messages", request.messages());
        return payload;
    }

    private String resolveModel(HmsTenantProfile profile, RuntimeChatRequest request) {
        if (request.model() != null && !request.model().isBlank()) {
            return request.model();
        }
        return profile.getDefaultModel() != null ? profile.getDefaultModel() : "gpt-4o-mini";
    }

    private static void applyRoutingHeaders(HttpRequest.Builder builder, Map<String, String> routingHeaders) {
        if (routingHeaders == null || routingHeaders.isEmpty()) {
            return;
        }
        for (Map.Entry<String, String> entry : routingHeaders.entrySet()) {
            if (entry.getKey() != null && !entry.getKey().isBlank()
                    && entry.getValue() != null && !entry.getValue().isBlank()) {
                builder.header(entry.getKey(), entry.getValue());
            }
        }
    }

    private HttpRequest.Builder withAuth(HttpRequest.Builder builder, String apiToken) {
        if (apiToken != null && !apiToken.isBlank()) {
            builder.header("Authorization", "Bearer " + apiToken);
        }
        return builder;
    }

    private String normalizeBaseUrl(String endpointUrl) {
        return endpointUrl.endsWith("/") ? endpointUrl.substring(0, endpointUrl.length() - 1) : endpointUrl;
    }

    private static String extractBudgetSummary(String text) {
        if (text == null || text.isBlank()) {
            return "部门预算已触顶（HTTP 429 Budget Exceeded）";
        }
        int marker = text.indexOf("部门 ");
        if (marker >= 0) {
            return text.substring(marker).trim();
        }
        int http429 = text.indexOf("HTTP 429:");
        if (http429 >= 0) {
            return text.substring(http429 + 9).trim();
        }
        return text.trim();
    }

    private static boolean isWrappedBudgetExceeded(String text) {
        if (text == null || text.isBlank()) {
            return false;
        }
        return text.contains("BUDGET_EXCEEDED")
                || text.contains("已达日预算上限")
                || text.contains("已达月预算上限");
    }

    private String extractErrorMessage(String rawBody, String fallback) {
        if (rawBody == null || rawBody.isBlank()) {
            return fallback;
        }
        try {
            JsonNode node = objectMapper.readTree(rawBody);
            String msg = node.path("error").path("message").asString("");
            if (!msg.isBlank()) {
                return msg;
            }
            String topMsg = node.path("message").asString("");
            if (!topMsg.isBlank()) {
                return topMsg;
            }
        } catch (Exception ignored) {
            // 非 JSON 错误体直接截断回传。
        }
        return rawBody.length() > 300 ? rawBody.substring(0, 300) : rawBody;
    }
}
