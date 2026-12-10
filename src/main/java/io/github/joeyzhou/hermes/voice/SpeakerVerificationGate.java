package io.github.joeyzhou.hermes.voice;

/**
 * 语音高危指令说话人声纹门禁 SPI（仅使用 Clean-Room Apache-2.0 权重）。
 */
public interface SpeakerVerificationGate {

    VerificationResult verify(String userId, float[] probeEmbedding, float[] enrolledEmbedding);

    record VerificationResult(
            boolean verified,
            double similarity,
            double threshold,
            String license,
            String reason
    ) {
    }
}
