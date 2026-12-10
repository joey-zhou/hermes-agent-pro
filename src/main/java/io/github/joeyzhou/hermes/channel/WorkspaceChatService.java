package io.github.joeyzhou.hermes.channel;

import io.github.joeyzhou.hermes.audit.AuditEventRecord;
import io.github.joeyzhou.hermes.audit.AuditService;
import io.github.joeyzhou.hermes.auth.Role;
import io.github.joeyzhou.hermes.auth.UserContext;
import io.github.joeyzhou.hermes.common.ApiException;
import io.github.joeyzhou.hermes.guard.GuardVerdict;
import io.github.joeyzhou.hermes.guard.OnnxPromptGuard;
import io.github.joeyzhou.hermes.runtime.HermesRuntimeAdapter;
import io.github.joeyzhou.hermes.runtime.ProfilePoolManager;
import io.github.joeyzhou.hermes.runtime.entity.HmsTenantProfile;
import java.io.IOException;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * 成员对话工作区路由：按登录身份强制绑定到专属隔离 Hermes Profile，确保零跨租户/跨部门串记忆。
 */
@Service
public class WorkspaceChatService {

    private final ProfilePoolManager profilePoolManager;
    private final HermesRuntimeAdapter runtimeAdapter;
    private final OnnxPromptGuard promptGuard;
    private final AuditService auditService;
    private final AsyncTaskExecutor virtualThreadExecutor;

    public WorkspaceChatService(
            ProfilePoolManager profilePoolManager,
            HermesRuntimeAdapter runtimeAdapter,
            OnnxPromptGuard promptGuard,
            AuditService auditService,
            @Qualifier("virtualThreadExecutor") AsyncTaskExecutor virtualThreadExecutor
    ) {
        this.profilePoolManager = profilePoolManager;
        this.runtimeAdapter = runtimeAdapter;
        this.promptGuard = promptGuard;
        this.auditService = auditService;
        this.virtualThreadExecutor = virtualThreadExecutor;
    }

    public WorkspaceChatResponse chat(UserContext caller, WorkspaceChatRequest req) {
        HmsTenantProfile profile = resolveTargetProfile(caller, req.profileId());
        OnnxPromptGuard.GuardDecision guardDecision = promptGuard.inspect(
                req.message(),
                Map.of("tenantId", profile.getTenantId(), "deptId", profile.getDeptId(), "userId", caller.userId())
        );
        if (guardDecision.verdict() == GuardVerdict.BLOCK) {
            auditService.record(new AuditEventRecord(
                    profile.getTenantId(), profile.getDeptId(), caller.userId(), profile.getId(),
                    "GUARD_BLOCKED", req.model(), 0, 0, 0,
                    BigDecimal.ZERO, BigDecimal.ZERO, "BLOCK", null, 403, guardDecision.latencyMs(),
                    guardDecision.reason(), null
            ));
            throw ApiException.forbidden(guardDecision.reason());
        }

        String sessionId = (req.sessionId() != null && !req.sessionId().isBlank())
                ? req.sessionId().trim()
                : "ws-" + profile.getProfileCode() + "-" + caller.userId();

        HermesRuntimeAdapter.RuntimeChatRequest runtimeReq = new HermesRuntimeAdapter.RuntimeChatRequest(
                req.model(),
                sessionId,
                caller.userId(),
                List.of(new HermesRuntimeAdapter.ChatMessage("user", guardDecision.sanitizedText()))
        );

        String apiToken = profilePoolManager.decryptApiToken(profile);
        HermesRuntimeAdapter.RuntimeChatResult result = runtimeAdapter.chat(profile, apiToken, runtimeReq);

        if (result.budgetExceeded() || result.httpStatus() == 429) {
            auditService.record(new AuditEventRecord(
                    profile.getTenantId(), profile.getDeptId(), caller.userId(), profile.getId(),
                    "WORKSPACE_BUDGET_BLOCKED", result.model(), 0, 0, 0,
                    BigDecimal.ZERO, BigDecimal.ZERO, "BLOCK", null, 429, result.latencyMs(),
                    result.errorMessage(), null
            ));
            throw ApiException.budgetExceeded(result.errorMessage());
        }

        if (result.httpStatus() < 200 || result.httpStatus() >= 300) {
            throw new ApiException(
                    HttpStatus.BAD_GATEWAY,
                    "RUNTIME_UNAVAILABLE",
                    result.errorMessage() != null ? result.errorMessage() : "隔离 Hermes 实例暂不可用"
            );
        }

        auditService.record(new AuditEventRecord(
                profile.getTenantId(), profile.getDeptId(), caller.userId(), profile.getId(),
                "WORKSPACE_CHAT", result.model(),
                result.promptTokens(), result.completionTokens(),
                result.promptTokens() + result.completionTokens(),
                BigDecimal.ZERO, BigDecimal.ZERO,
                guardDecision.verdict().name(), null, 200, result.latencyMs(),
                "工作区对话路由至隔离实例 " + profile.getProfileCode(),
                null
        ));

        return new WorkspaceChatResponse(
                profile.getId(),
                profile.getProfileCode(),
                profile.getDeptId(),
                profile.getDeptName(),
                sessionId,
                result.model(),
                result.reply(),
                result.promptTokens(),
                result.completionTokens(),
                result.latencyMs(),
                guardDecision.verdict().name()
        );
    }

    public SseEmitter streamChat(UserContext caller, WorkspaceChatRequest req) {
        HmsTenantProfile profile = resolveTargetProfile(caller, req.profileId());
        OnnxPromptGuard.GuardDecision guardDecision = promptGuard.inspect(
                req.message(),
                Map.of("tenantId", profile.getTenantId(), "deptId", profile.getDeptId(), "userId", caller.userId())
        );
        if (guardDecision.verdict() == GuardVerdict.BLOCK) {
            throw ApiException.forbidden(guardDecision.reason());
        }

        String sessionId = (req.sessionId() != null && !req.sessionId().isBlank())
                ? req.sessionId().trim()
                : "ws-" + profile.getProfileCode() + "-" + UUID.randomUUID().toString().substring(0, 8);
        String apiToken = profilePoolManager.decryptApiToken(profile);
        SseEmitter emitter = new SseEmitter(120_000L);

        virtualThreadExecutor.execute(() -> {
            try {
                HermesRuntimeAdapter.RuntimeChatRequest runtimeReq = new HermesRuntimeAdapter.RuntimeChatRequest(
                        req.model(),
                        sessionId,
                        caller.userId(),
                        List.of(new HermesRuntimeAdapter.ChatMessage("user", guardDecision.sanitizedText()))
                );
                runtimeAdapter.streamChat(profile, apiToken, runtimeReq, chunk -> {
                    try {
                        emitter.send(SseEmitter.event().data(chunk));
                    } catch (IOException ex) {
                        throw new IllegalStateException("Client disconnected during SSE", ex);
                    }
                });
                emitter.complete();
            } catch (Exception ex) {
                emitter.completeWithError(ex);
            }
        });
        return emitter;
    }

    HmsTenantProfile resolveTargetProfile(UserContext caller, Long requestedProfileId) {
        if (caller.role() == Role.MEMBER) {
            // 普通成员无论请求体是否携带其他 profileId，先强校验防越权，再锁定个人专属 Profile。
            if (requestedProfileId != null && caller.profileId() != null
                    && !requestedProfileId.equals(caller.profileId())) {
                throw ApiException.forbidden("普通成员禁止切换到其他部门或他人的隔离 Profile");
            }
            return profilePoolManager.resolveCallerDefaultProfile(caller);
        }
        if (requestedProfileId != null) {
            return profilePoolManager.getAuthorizedProfile(caller, requestedProfileId);
        }
        return profilePoolManager.resolveCallerDefaultProfile(caller);
    }

    public record WorkspaceChatRequest(
            Long profileId,
            String sessionId,
            String model,
            String message
    ) {
    }

    public record WorkspaceChatResponse(
            Long profileId,
            String profileCode,
            String deptId,
            String deptName,
            String sessionId,
            String model,
            String reply,
            int promptTokens,
            int completionTokens,
            long latencyMs,
            String guardVerdict
    ) {
    }
}
