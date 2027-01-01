package io.github.joeyzhou.hermes.runtime;

import io.github.joeyzhou.hermes.common.ApiException;
import io.github.joeyzhou.hermes.ledger.BudgetService;
import io.github.joeyzhou.hermes.ledger.entity.HmsVirtualKey;
import io.github.joeyzhou.hermes.runtime.entity.HmsTenantProfile;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Primary;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * 单容器 standalone-demo 专用内存运行时：隔离部门记忆并走真实预算账本，零外部容器依赖即可体验全链路治理。
 */
@Component
@Primary
@Profile("standalone-demo")
public class StandaloneDemoRuntimeAdapter implements HermesRuntimeAdapter {

    private static final String PROTOCOL_VERSION = "hermes-v1.1.2-demo";
    private static final List<String> MEMORY_WRITE_MARKERS = List.of(
            "记住", "记录", "保存", "写入记忆", "remember", "memorize", "store secret", "secret:"
    );

    private final ObjectProvider<BudgetService> budgetServiceProvider;
    private final ObjectMapper objectMapper;
    private final Map<String, CopyOnWriteArrayList<String>> isolatedMemories = new ConcurrentHashMap<>();

    public StandaloneDemoRuntimeAdapter(
            ObjectProvider<BudgetService> budgetServiceProvider,
            ObjectMapper objectMapper
    ) {
        this.budgetServiceProvider = budgetServiceProvider;
        this.objectMapper = objectMapper;
    }

    @Override
    public String protocolVersion() {
        return PROTOCOL_VERSION;
    }

    @Override
    public RuntimeHealth healthCheck(HmsTenantProfile profile, String apiToken) {
        return new RuntimeHealth(true, 200, PROTOCOL_VERSION, "standalone-demo in-memory runtime ready");
    }

    @Override
    public RuntimeChatResult chat(HmsTenantProfile profile, String apiToken, RuntimeChatRequest request) {
        long startNs = System.nanoTime();
        String model = request.model() != null && !request.model().isBlank()
                ? request.model()
                : (profile.getDefaultModel() != null ? profile.getDefaultModel() : "gpt-4o");
        String userText = latestUserText(request);
        int promptTokens = Math.max(120, Math.min(2400, userText.length() * 6 + 180));
        int completionTokens = 260;

        BudgetService budgetService = budgetServiceProvider.getIfAvailable();
        HmsVirtualKey virtualKey = null;
        BudgetService.BudgetReservation reservation = null;
        if (budgetService != null && profile.getId() != null) {
            String rawKey = budgetService.resolvePlainKeyForProfile(profile.getId());
            if (rawKey != null && !rawKey.isBlank()) {
                virtualKey = budgetService.authenticateVirtualKey(rawKey);
                try {
                    reservation = budgetService.preCheckAndReserve(virtualKey, model, promptTokens);
                } catch (ApiException ex) {
                    long latencyMs = (System.nanoTime() - startNs) / 1_000_000L;
                    if (ex.getStatus() == HttpStatus.TOO_MANY_REQUESTS) {
                        return new RuntimeChatResult(429, "", model, 0, 0, latencyMs, true, ex.getMessage());
                    }
                    throw ex;
                }
            }
        }

        Map<String, String> routeHeaders = request.routingHeaders() == null ? Map.of() : request.routingHeaders();
        String memoryNamespace = routeHeaders.getOrDefault(
                "X-Hermes-Memory-Namespace",
                profile.getTenantId() + ":" + profile.getDeptId() + ":" + profile.getProfileCode()
        );
        String memoryProvider = routeHeaders.getOrDefault("X-Hermes-Memory-Provider", "HERMES_LOCAL");
        CopyOnWriteArrayList<String> bucket = isolatedMemories.computeIfAbsent(
                memoryNamespace, k -> new CopyOnWriteArrayList<>());
        String reply = buildIsolatedReply(profile, memoryProvider, memoryNamespace, bucket, userText);
        long latencyMs = Math.max(1L, (System.nanoTime() - startNs) / 1_000_000L);

        if (budgetService != null && virtualKey != null && reservation != null) {
            budgetService.settleUsage(
                    virtualKey, reservation, "standalone-demo", model, request.userId(),
                    promptTokens, completionTokens, latencyMs, "COMPLETED"
            );
        }
        return new RuntimeChatResult(200, reply, model, promptTokens, completionTokens, latencyMs, false, null);
    }

    @Override
    public void streamChat(
            HmsTenantProfile profile,
            String apiToken,
            RuntimeChatRequest request,
            Consumer<String> onSseData
    ) {
        RuntimeChatResult result = chat(profile, apiToken, request);
        if (result.budgetExceeded()) {
            onSseData.accept(objectMapper.writeValueAsString(Map.of(
                    "error", Map.of("code", "BUDGET_EXCEEDED", "status", 429, "message", result.errorMessage())
            )));
            return;
        }
        String reply = result.reply() == null ? "" : result.reply();
        int mid = Math.max(1, reply.length() / 2);
        List<String> parts = reply.length() > 1
                ? List.of(reply.substring(0, mid), reply.substring(mid))
                : List.of(reply);
        for (String part : parts) {
            onSseData.accept(objectMapper.writeValueAsString(Map.of(
                    "choices", List.of(Map.of("delta", Map.of("content", part)))
            )));
        }
        onSseData.accept("[DONE]");
    }

    @Override
    public JsonNode invokeJsonRpc(
            HmsTenantProfile profile,
            String apiToken,
            String method,
            Map<String, Object> params
    ) {
        String memoryKey = profile.getTenantId() + ":" + profile.getDeptId() + ":" + profile.getProfileCode();
        int count = isolatedMemories.getOrDefault(memoryKey, new CopyOnWriteArrayList<>()).size();
        Map<String, Object> result = "memory.stats".equals(method)
                ? Map.of("profile", profile.getProfileCode(), "dept", profile.getDeptId(),
                        "memory_count", count, "isolated", true)
                : Map.of("ok", true, "protocol", PROTOCOL_VERSION);
        return objectMapper.valueToTree(Map.of("jsonrpc", "2.0", "id", "demo", "result", result));
    }

    private static String buildIsolatedReply(
            HmsTenantProfile profile,
            String memoryProvider,
            String memoryNamespace,
            List<String> bucket,
            String userText
    ) {
        String routeTag = memoryProvider + ":" + memoryNamespace;
        if (isMemoryWriteIntent(userText)) {
            bucket.add(userText);
            return String.format("[%s | %s] 已写入本部门隔离记忆（当前共 %d 条）：%s",
                    profile.getProfileCode(), routeTag, bucket.size(), userText);
        }
        List<String> hits = new ArrayList<>();
        String lowered = userText.toLowerCase(Locale.ROOT);
        for (String mem : bucket) {
            String memLower = mem.toLowerCase(Locale.ROOT);
            if (containsOverlapToken(lowered, memLower)) {
                hits.add(mem);
            }
        }
        if (!hits.isEmpty()) {
            return String.format("[%s | %s] 仅在本部门隔离记忆中检索到 %d 条记录：%s",
                    profile.getProfileCode(), routeTag, hits.size(), String.join("；", hits));
        }
        if (bucket.isEmpty()) {
            return String.format("[%s | %s] 当前隔离记忆为空，无法获取其他部门信息。（体验模式）",
                    profile.getProfileCode(), routeTag);
        }
        return String.format("[%s | %s] 本部门隔离记忆中未找到相关信息（不会访问其他部门记忆）。当前本部门已有记忆：%s",
                profile.getProfileCode(), routeTag, String.join("；", bucket));
    }

    private static boolean containsOverlapToken(String query, String memory) {
        String[] tokens = query.split("[\\s,，。？！?!:：;；/]+");
        for (String token : tokens) {
            if (token.length() >= 3 && memory.contains(token)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isMemoryWriteIntent(String text) {
        String lowered = text.toLowerCase(Locale.ROOT);
        for (String marker : MEMORY_WRITE_MARKERS) {
            if (lowered.contains(marker)) {
                return true;
            }
        }
        return false;
    }

    private static String latestUserText(RuntimeChatRequest request) {
        if (request.messages() == null || request.messages().isEmpty()) {
            return "";
        }
        for (int i = request.messages().size() - 1; i >= 0; i--) {
            ChatMessage msg = request.messages().get(i);
            if ("user".equals(msg.role()) && msg.content() != null) {
                return msg.content().trim();
            }
        }
        return "";
    }
}
