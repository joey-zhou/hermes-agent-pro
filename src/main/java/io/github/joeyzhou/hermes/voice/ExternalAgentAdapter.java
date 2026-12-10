package io.github.joeyzhou.hermes.voice;

/**
 * 兼容外部智能体网关（如 OpenClaw Gateway）的轻量适配器 SPI，复用同一套预算与安全治理层。
 */
public interface ExternalAgentAdapter {

    String adapterName();

    boolean isConfigured();

    ExternalAgentReply sendMessage(String sessionId, String userId, String prompt);

    record ExternalAgentReply(int httpStatus, String reply, long latencyMs) {
    }
}
