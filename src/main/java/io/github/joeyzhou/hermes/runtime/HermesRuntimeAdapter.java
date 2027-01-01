package io.github.joeyzhou.hermes.runtime;

import io.github.joeyzhou.hermes.runtime.entity.HmsTenantProfile;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import tools.jackson.databind.JsonNode;

/**
 * 与上游 NousResearch/hermes-agent v1.1.2 实例通信的松耦合协议适配器，不重写上游 Python 推理引擎。
 */
public interface HermesRuntimeAdapter {

    String protocolVersion();

    RuntimeHealth healthCheck(HmsTenantProfile profile, String apiToken);

    RuntimeChatResult chat(HmsTenantProfile profile, String apiToken, RuntimeChatRequest request);

    void streamChat(
            HmsTenantProfile profile,
            String apiToken,
            RuntimeChatRequest request,
            Consumer<String> onSseData
    );

    JsonNode invokeJsonRpc(
            HmsTenantProfile profile,
            String apiToken,
            String method,
            Map<String, Object> params
    );

    record ChatMessage(String role, String content) {
    }

    record RuntimeChatRequest(
            String model,
            String sessionId,
            String userId,
            List<ChatMessage> messages,
            Map<String, String> routingHeaders
    ) {
        public RuntimeChatRequest(
                String model,
                String sessionId,
                String userId,
                List<ChatMessage> messages
        ) {
            this(model, sessionId, userId, messages, Map.of());
        }
    }

    record RuntimeChatResult(
            int httpStatus,
            String reply,
            String model,
            int promptTokens,
            int completionTokens,
            long latencyMs,
            boolean budgetExceeded,
            String errorMessage
    ) {
    }

    record RuntimeHealth(
            boolean healthy,
            int httpStatus,
            String protocolVersion,
            String detail
    ) {
    }
}
