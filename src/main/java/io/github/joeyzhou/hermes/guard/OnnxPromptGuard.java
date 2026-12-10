package io.github.joeyzhou.hermes.guard;

import java.util.Map;

/**
 * 本地零显存 ONNX 安全护栏 SPI，默认对接 Apache-2.0 公开权重仓库 joey-zhou/shield-onnx-bi。
 */
public interface OnnxPromptGuard {

    GuardDecision inspect(String inputText, Map<String, Object> metadata);

    ShieldModelStatus modelStatus();

    record GuardDecision(
            GuardVerdict verdict,
            double riskScore,
            String reason,
            String detector,
            long latencyMs,
            String sanitizedText
    ) {
    }

    record ShieldModelStatus(
            String repoId,
            String huggingfaceUrl,
            String license,
            String mountDir,
            String modelFile,
            String tokenizerFile,
            boolean modelPresent,
            boolean tokenizerPresent,
            boolean enabled,
            GuardMode mode,
            boolean readyForInference,
            double blockThreshold,
            double approvalThreshold
    ) {
    }
}
