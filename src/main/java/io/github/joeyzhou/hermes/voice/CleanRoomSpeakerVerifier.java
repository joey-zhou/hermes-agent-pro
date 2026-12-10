package io.github.joeyzhou.hermes.voice;

import io.github.joeyzhou.hermes.config.HermesProperties;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * Clean-Room Apache-2.0 声纹余弦相似度校验实现，缺失特征向量或分值不足时严格 Fail-Closed。
 */
@Component
@ConditionalOnProperty(prefix = "hermes.voice", name = "enabled", havingValue = "true")
public class CleanRoomSpeakerVerifier implements SpeakerVerificationGate {

    private static final String CLEAN_ROOM_LICENSE = "Apache-2.0";

    private final HermesProperties properties;

    public CleanRoomSpeakerVerifier(HermesProperties properties) {
        this.properties = properties;
    }

    @Override
    public VerificationResult verify(String userId, float[] probeEmbedding, float[] enrolledEmbedding) {
        double threshold = properties.getVoice().getSpeakerThreshold();
        if (probeEmbedding == null || enrolledEmbedding == null
                || probeEmbedding.length == 0
                || probeEmbedding.length != enrolledEmbedding.length) {
            return new VerificationResult(false, 0.0, threshold, CLEAN_ROOM_LICENSE, "缺少有效声纹特征");
        }
        double dot = 0.0;
        double normA = 0.0;
        double normB = 0.0;
        for (int i = 0; i < probeEmbedding.length; i++) {
            dot += (double) probeEmbedding[i] * enrolledEmbedding[i];
            normA += (double) probeEmbedding[i] * probeEmbedding[i];
            normB += (double) enrolledEmbedding[i] * enrolledEmbedding[i];
        }
        if (normA <= 0.0 || normB <= 0.0) {
            return new VerificationResult(false, 0.0, threshold, CLEAN_ROOM_LICENSE, "声纹能量为零");
        }
        double cosine = dot / (Math.sqrt(normA) * Math.sqrt(normB));
        boolean pass = cosine >= threshold;
        return new VerificationResult(
                pass,
                cosine,
                threshold,
                CLEAN_ROOM_LICENSE,
                pass ? "声纹校验通过" : String.format("声纹相似度不足 (%.3f < %.2f)", cosine, threshold)
        );
    }
}
