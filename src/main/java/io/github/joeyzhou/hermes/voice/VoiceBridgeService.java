package io.github.joeyzhou.hermes.voice;

import io.github.joeyzhou.hermes.audit.AuditEventRecord;
import io.github.joeyzhou.hermes.audit.AuditService;
import io.github.joeyzhou.hermes.auth.UserContext;
import io.github.joeyzhou.hermes.channel.WorkspaceChatService;
import io.github.joeyzhou.hermes.common.ApiException;
import io.github.joeyzhou.hermes.guard.HighRiskRuleEngine;
import java.math.BigDecimal;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

/**
 * 语音与 ESP32-S3 硬件节点桥接服务：高危语音指令执行前强制执行「Clean-Room 声纹校验 + 审批二次确认」双门禁。
 */
@Service
@ConditionalOnProperty(prefix = "hermes.voice", name = "enabled", havingValue = "true")
public class VoiceBridgeService {

    private final SpeakerVerificationGate speakerGate;
    private final HighRiskRuleEngine highRiskRuleEngine;
    private final WorkspaceChatService workspaceChatService;
    private final AuditService auditService;
    private final ObjectProvider<ExternalAgentAdapter> externalAgentProvider;
    private final Map<String, float[]> enrolledVoiceprints = new ConcurrentHashMap<>();

    public VoiceBridgeService(
            SpeakerVerificationGate speakerGate,
            HighRiskRuleEngine highRiskRuleEngine,
            WorkspaceChatService workspaceChatService,
            AuditService auditService,
            ObjectProvider<ExternalAgentAdapter> externalAgentProvider
    ) {
        this.speakerGate = speakerGate;
        this.highRiskRuleEngine = highRiskRuleEngine;
        this.workspaceChatService = workspaceChatService;
        this.auditService = auditService;
        this.externalAgentProvider = externalAgentProvider;
    }

    public void enrollVoiceprint(String userId, float[] embedding) {
        if (userId == null || userId.isBlank() || embedding == null || embedding.length == 0) {
            throw ApiException.badRequest("INVALID_VOICEPRINT", "声纹注册参数无效");
        }
        enrolledVoiceprints.put(userId, embedding.clone());
    }

    public VoiceCommandResult handleUtterance(UserContext caller, VoiceUtteranceCommand cmd) {
        HighRiskRuleEngine.RuleEvaluation risk = highRiskRuleEngine.evaluate(cmd.transcript());
        SpeakerVerificationGate.VerificationResult voiceCheck = null;

        if (risk.matched()) {
            float[] enrolled = enrolledVoiceprints.get(caller.userId());
            voiceCheck = speakerGate.verify(caller.userId(), cmd.speakerEmbedding(), enrolled);
            if (!voiceCheck.verified()) {
                auditService.record(new AuditEventRecord(
                        caller.tenantId(), caller.deptId(), caller.userId(), caller.profileId(),
                        "VOICE_SPEAKER_DENIED", null, 0, 0, 0,
                        BigDecimal.ZERO, BigDecimal.ZERO, "BLOCK", null, 403, 0L,
                        "高危语音指令声纹校验未通过: " + voiceCheck.reason(), null
                ));
                throw ApiException.forbidden("高危语音操作声纹校验失败：" + voiceCheck.reason());
            }
        }

        if (cmd.useExternalAgent()) {
            ExternalAgentAdapter ext = externalAgentProvider != null ? externalAgentProvider.getIfAvailable() : null;
            if (ext != null && ext.isConfigured() && !risk.matched()) {
                ExternalAgentAdapter.ExternalAgentReply extReply = ext.sendMessage(
                        cmd.deviceId() != null ? cmd.deviceId() : "voice-" + caller.userId(),
                        caller.userId(),
                        cmd.transcript()
                );
                return new VoiceCommandResult(
                        "COMPLETED", ext.adapterName(), extReply.reply(), null,
                        voiceCheck != null && voiceCheck.verified(), extReply.latencyMs()
                );
            }
        }

        // 高危语音命令在通过声纹校验后仍进入 WorkspaceChatService 触发审批单挂起（双重门禁）。
        WorkspaceChatService.WorkspaceChatResponse resp = workspaceChatService.chat(
                caller,
                new WorkspaceChatService.WorkspaceChatRequest(
                        cmd.profileId(),
                        cmd.deviceId() != null ? "voice-" + cmd.deviceId() : null,
                        null,
                        cmd.transcript()
                )
        );
        return new VoiceCommandResult(
                resp.status(),
                resp.profileCode(),
                resp.reply(),
                resp.approvalTicketId(),
                voiceCheck != null && voiceCheck.verified(),
                resp.latencyMs()
        );
    }

    public record VoiceUtteranceCommand(
            String deviceId,
            String source,
            Long profileId,
            String transcript,
            float[] speakerEmbedding,
            boolean useExternalAgent
    ) {
    }

    public record VoiceCommandResult(
            String status,
            String target,
            String reply,
            String approvalTicketId,
            boolean speakerVerified,
            long latencyMs
    ) {
    }
}
