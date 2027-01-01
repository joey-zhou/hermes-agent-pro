package io.github.joeyzhou.hermes.channel;

import io.github.joeyzhou.hermes.approval.ApprovalExecutionHook;
import io.github.joeyzhou.hermes.approval.ApprovalService;
import io.github.joeyzhou.hermes.approval.entity.HmsApprovalTicket;
import io.github.joeyzhou.hermes.audit.AuditEventRecord;
import io.github.joeyzhou.hermes.audit.AuditService;
import io.github.joeyzhou.hermes.auth.Role;
import io.github.joeyzhou.hermes.auth.UserContext;
import io.github.joeyzhou.hermes.common.ApiException;
import io.github.joeyzhou.hermes.config.HermesProperties;
import io.github.joeyzhou.hermes.guard.GuardVerdict;
import io.github.joeyzhou.hermes.guard.HighRiskRuleEngine;
import io.github.joeyzhou.hermes.guard.OnnxPromptGuard;
import io.github.joeyzhou.hermes.guard.ReversiblePiiRedactor;
import io.github.joeyzhou.hermes.memory.MemoryRoutingService;
import io.github.joeyzhou.hermes.runtime.HermesRuntimeAdapter;
import io.github.joeyzhou.hermes.runtime.ProfilePoolManager;
import io.github.joeyzhou.hermes.runtime.entity.HmsTenantProfile;
import io.github.joeyzhou.hermes.runtime.mapper.HmsTenantProfileMapper;
import java.io.IOException;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * 成员对话工作区路由：串联 RBAC 隔离 -> 四档护栏（放行/本人确认/主管审批/红线硬拦）-> 可逆 PII 脱敏/还原 -> 隔离 Hermes 实例。
 */
@Service
public class WorkspaceChatService implements ApprovalExecutionHook {

    private final ProfilePoolManager profilePoolManager;
    private final HmsTenantProfileMapper profileMapper;
    private final HermesRuntimeAdapter runtimeAdapter;
    private final OnnxPromptGuard promptGuard;
    private final HighRiskRuleEngine ruleEngine;
    private final ReversiblePiiRedactor piiRedactor;
    private final ApprovalService approvalService;
    private final AuditService auditService;
    private final HermesProperties properties;
    private final ObjectMapper objectMapper;
    private final AsyncTaskExecutor virtualThreadExecutor;
    private final MemoryRoutingService memoryRoutingService;

    @Autowired
    public WorkspaceChatService(
            ProfilePoolManager profilePoolManager,
            HmsTenantProfileMapper profileMapper,
            HermesRuntimeAdapter runtimeAdapter,
            OnnxPromptGuard promptGuard,
            HighRiskRuleEngine ruleEngine,
            ReversiblePiiRedactor piiRedactor,
            ApprovalService approvalService,
            AuditService auditService,
            HermesProperties properties,
            ObjectMapper objectMapper,
            @Qualifier("virtualThreadExecutor") AsyncTaskExecutor virtualThreadExecutor,
            ObjectProvider<MemoryRoutingService> memoryRoutingServiceProvider
    ) {
        this.profilePoolManager = profilePoolManager;
        this.profileMapper = profileMapper;
        this.runtimeAdapter = runtimeAdapter;
        this.promptGuard = promptGuard;
        this.ruleEngine = ruleEngine;
        this.piiRedactor = piiRedactor;
        this.approvalService = approvalService;
        this.auditService = auditService;
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.virtualThreadExecutor = virtualThreadExecutor;
        this.memoryRoutingService = memoryRoutingServiceProvider != null
                ? memoryRoutingServiceProvider.getIfAvailable() : null;
    }

    public WorkspaceChatService(
            ProfilePoolManager profilePoolManager,
            HmsTenantProfileMapper profileMapper,
            HermesRuntimeAdapter runtimeAdapter,
            OnnxPromptGuard promptGuard,
            HighRiskRuleEngine ruleEngine,
            ReversiblePiiRedactor piiRedactor,
            ApprovalService approvalService,
            AuditService auditService,
            HermesProperties properties,
            ObjectMapper objectMapper,
            AsyncTaskExecutor virtualThreadExecutor
    ) {
        this(profilePoolManager, profileMapper, runtimeAdapter, promptGuard, ruleEngine,
                piiRedactor, approvalService, auditService, properties, objectMapper, virtualThreadExecutor, null);
    }

    public WorkspaceChatService(
            ProfilePoolManager profilePoolManager,
            HmsTenantProfileMapper profileMapper,
            HermesRuntimeAdapter runtimeAdapter,
            OnnxPromptGuard promptGuard,
            ReversiblePiiRedactor piiRedactor,
            ApprovalService approvalService,
            AuditService auditService,
            HermesProperties properties,
            ObjectMapper objectMapper,
            AsyncTaskExecutor virtualThreadExecutor
    ) {
        this(profilePoolManager, profileMapper, runtimeAdapter, promptGuard, new HighRiskRuleEngine(),
                piiRedactor, approvalService, auditService, properties, objectMapper, virtualThreadExecutor);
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
        String targetModel = req.model() != null ? req.model() : profile.getDefaultModel();

        // 若主管已为该部门授予同类操作 24h 临时免审且不属于高费用单次审批工具，则降级为本人确认。
        HighRiskRuleEngine.ToolPolicyTemplate highCostPolicy = ruleEngine != null
                ? ruleEngine.findPolicyByDetector(guardDecision.detector()).orElse(null)
                : null;
        GuardVerdict effectiveVerdict = guardDecision.verdict();
        if (effectiveVerdict == GuardVerdict.REQUIRE_APPROVAL
                && (highCostPolicy == null || !highCostPolicy.singleApprovalOnly())
                && approvalService.isDepartmentExempted(profile.getTenantId(), profile.getDeptId(), guardDecision.detector())) {
            effectiveVerdict = GuardVerdict.SELF_CONFIRM;
        }

        if (effectiveVerdict == GuardVerdict.SELF_CONFIRM) {
            String argsJson = buildPendingArgsJson(guardDecision.sanitizedText(), targetModel, sessionId, req.taskContext());
            HmsApprovalTicket ticket = approvalService.createSelfConfirmTicket(
                    profile.getTenantId(),
                    profile.getDeptId(),
                    profile.getId(),
                    caller.userId(),
                    guardDecision.detector(),
                    argsJson,
                    guardDecision.reason()
            );
            return new WorkspaceChatResponse(
                    profile.getId(), profile.getProfileCode(), profile.getDeptId(), profile.getDeptName(),
                    sessionId, targetModel,
                    "请本人确认是否继续执行该操作。",
                    0, 0, guardDecision.latencyMs(),
                    GuardVerdict.SELF_CONFIRM.name(), "SELF_CONFIRM",
                    ticket.getTicketId(), guardDecision.reason(), ticket.getExpiresAt(), 0
            );
        }

        if (effectiveVerdict == GuardVerdict.REQUIRE_APPROVAL) {
            if (highCostPolicy != null && highCostPolicy.maxCallsPerHour() > 0
                    && !approvalService.tryAcquireHighCostQuota(
                    profile.getTenantId(), profile.getDeptId(), guardDecision.detector(), highCostPolicy.maxCallsPerHour())) {
                String quotaMsg = String.format(
                        "部门 %s 高费用工具 %s 已达小时调用上限（%d 次/小时）",
                        profile.getDeptId(), highCostPolicy.toolName(), highCostPolicy.maxCallsPerHour());
                auditService.record(new AuditEventRecord(
                        profile.getTenantId(), profile.getDeptId(), caller.userId(), profile.getId(),
                        "HIGH_COST_QUOTA_EXCEEDED", targetModel, 0, 0, 0,
                        BigDecimal.ZERO, BigDecimal.ZERO, "BLOCK", null, 429, guardDecision.latencyMs(),
                        quotaMsg, null
                ));
                throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "HIGH_COST_QUOTA_EXCEEDED", quotaMsg);
            }
            String argsJson = buildPendingArgsJson(guardDecision.sanitizedText(), targetModel, sessionId, req.taskContext());
            HmsApprovalTicket ticket = approvalService.createTicket(
                    profile.getTenantId(),
                    profile.getDeptId(),
                    profile.getId(),
                    profile.getProfileCode(),
                    profile.getDeptName(),
                    caller.userId(),
                    guardDecision.detector(),
                    argsJson,
                    highCostPolicy != null ? highCostPolicy.riskLevel() : "CRITICAL",
                    guardDecision.reason()
            );
            int timeoutMin = Math.max(1, properties.getGuard().getApprovalTimeoutMinutes());
            return new WorkspaceChatResponse(
                    profile.getId(), profile.getProfileCode(), profile.getDeptId(), profile.getDeptName(),
                    sessionId, targetModel,
                    "已提交主管审批（" + timeoutMin + " 分钟内未处理将自动取消，可继续其他对话）。",
                    0, 0, guardDecision.latencyMs(),
                    GuardVerdict.REQUIRE_APPROVAL.name(), "PENDING_APPROVAL",
                    ticket.getTicketId(), guardDecision.reason(), ticket.getExpiresAt(), 0
            );
        }

        MemoryRoutingService.MemoryRouteDecision routeDecision = resolveMemoryRoute(
                profile, caller.userId(), req.sensitivityLevel(), req.targetMemoryZone());
        return dispatchToRuntime(profile, caller.userId(), sessionId, req.model(), guardDecision, routeDecision);
    }

    @Override
    public String resumeApprovedTicket(HmsApprovalTicket ticket) {
        HmsTenantProfile profile = profileMapper != null ? profileMapper.selectById(ticket.getProfileId()) : null;
        if (profile == null) {
            throw ApiException.notFound("目标隔离实例不存在: " + ticket.getProfileId());
        }
        JsonNode args = objectMapper.readTree(ticket.getArgsJson());
        String message = args.path("message").asString("");
        String model = args.path("model").asString(profile.getDefaultModel());
        String sessionId = args.path("sessionId").asString("apr-" + ticket.getTicketId());

        OnnxPromptGuard.GuardDecision approvedDecision = new OnnxPromptGuard.GuardDecision(
                GuardVerdict.ALLOW, 0.0, "已确认放行", "approval:" + ticket.getTicketId(), 0L, message
        );
        MemoryRoutingService.MemoryRouteDecision routeDecision = resolveMemoryRoute(
                profile, ticket.getRequesterUserId(), null, null);
        WorkspaceChatResponse response = dispatchToRuntime(
                profile, ticket.getRequesterUserId(), sessionId, model, approvedDecision, routeDecision);
        return response.reply();
    }

    public SseEmitter streamChat(UserContext caller, WorkspaceChatRequest req) {
        HmsTenantProfile profile = resolveTargetProfile(caller, req.profileId());
        OnnxPromptGuard.GuardDecision guardDecision = promptGuard.inspect(
                req.message(),
                Map.of("tenantId", profile.getTenantId(), "deptId", profile.getDeptId(), "userId", caller.userId())
        );
        if (guardDecision.verdict() != GuardVerdict.ALLOW && guardDecision.verdict() != GuardVerdict.AUDIT_FLAGGED) {
            throw ApiException.forbidden(guardDecision.reason());
        }

        MemoryRoutingService.MemoryRouteDecision routeDecision = resolveMemoryRoute(
                profile, caller.userId(), req.sensitivityLevel(), req.targetMemoryZone());
        Map<String, String> routeHeaders = routeDecision != null ? routeDecision.toHeaders() : Map.of();

        String sessionId = (req.sessionId() != null && !req.sessionId().isBlank())
                ? req.sessionId().trim()
                : "ws-" + profile.getProfileCode() + "-" + UUID.randomUUID().toString().substring(0, 8);
        String apiToken = profilePoolManager.decryptApiToken(profile);
        String outboundText = properties.getGuard().isPiiRedactionEnabled()
                ? piiRedactor.redact(guardDecision.sanitizedText()).maskedText()
                : guardDecision.sanitizedText();
        SseEmitter emitter = new SseEmitter(120_000L);

        virtualThreadExecutor.execute(() -> {
            try {
                HermesRuntimeAdapter.RuntimeChatRequest runtimeReq = new HermesRuntimeAdapter.RuntimeChatRequest(
                        req.model(),
                        sessionId,
                        caller.userId(),
                        List.of(new HermesRuntimeAdapter.ChatMessage("user", outboundText)),
                        routeHeaders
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

    private String buildPendingArgsJson(String message, String model, String sessionId, String taskContext) {
        Map<String, Object> pendingArgs = new LinkedHashMap<>();
        pendingArgs.put("message", message);
        pendingArgs.put("model", model);
        pendingArgs.put("sessionId", sessionId);
        if (taskContext != null && !taskContext.isBlank()) {
            String trimmed = taskContext.trim();
            pendingArgs.put("taskContext", trimmed.length() > 400 ? trimmed.substring(0, 400) : trimmed);
        }
        return objectMapper.writeValueAsString(pendingArgs);
    }

    private MemoryRoutingService.MemoryRouteDecision resolveMemoryRoute(
            HmsTenantProfile profile,
            String userId,
            String requestedSensitivity,
            String requestedZone
    ) {
        if (memoryRoutingService == null) {
            return null;
        }
        return memoryRoutingService.resolveForProfile(profile, userId, requestedSensitivity, requestedZone);
    }

    private WorkspaceChatResponse dispatchToRuntime(
            HmsTenantProfile profile,
            String userId,
            String sessionId,
            String model,
            OnnxPromptGuard.GuardDecision guardDecision,
            MemoryRoutingService.MemoryRouteDecision routeDecision
    ) {
        ReversiblePiiRedactor.RedactionSession piiSession = properties.getGuard().isPiiRedactionEnabled()
                ? piiRedactor.redact(guardDecision.sanitizedText())
                : new ReversiblePiiRedactor.RedactionSession(guardDecision.sanitizedText(), Map.of(), 0);

        Map<String, String> routeHeaders = routeDecision != null ? routeDecision.toHeaders() : Map.of();
        HermesRuntimeAdapter.RuntimeChatRequest runtimeReq = new HermesRuntimeAdapter.RuntimeChatRequest(
                model,
                sessionId,
                userId,
                List.of(new HermesRuntimeAdapter.ChatMessage("user", piiSession.maskedText())),
                routeHeaders
        );

        String apiToken = profilePoolManager.decryptApiToken(profile);
        HermesRuntimeAdapter.RuntimeChatResult result = runtimeAdapter.chat(profile, apiToken, runtimeReq);

        if (result.budgetExceeded() || result.httpStatus() == 429) {
            auditService.record(new AuditEventRecord(
                    profile.getTenantId(), profile.getDeptId(), userId, profile.getId(),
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
                    result.errorMessage() != null ? result.errorMessage() : "隔离实例暂不可用"
            );
        }

        String restoredReply = piiSession.restore(result.reply());

        String routeSuffix = routeDecision != null
                ? " [memory=" + routeDecision.providerType() + ":" + routeDecision.namespace() + "]"
                : "";
        auditService.record(new AuditEventRecord(
                profile.getTenantId(), profile.getDeptId(), userId, profile.getId(),
                "WORKSPACE_CHAT", result.model(),
                result.promptTokens(), result.completionTokens(),
                result.promptTokens() + result.completionTokens(),
                BigDecimal.ZERO, BigDecimal.ZERO,
                guardDecision.verdict().name(), null, 200, result.latencyMs(),
                "对话路由至 " + profile.getProfileCode() + routeSuffix
                        + (piiSession.redactedCount() > 0 ? " (PII 脱敏 " + piiSession.redactedCount() + " 处)" : ""),
                null
        ));

        return new WorkspaceChatResponse(
                profile.getId(),
                profile.getProfileCode(),
                profile.getDeptId(),
                profile.getDeptName(),
                sessionId,
                result.model(),
                restoredReply,
                result.promptTokens(),
                result.completionTokens(),
                result.latencyMs(),
                guardDecision.verdict().name(),
                "COMPLETED",
                null,
                null,
                null,
                piiSession.redactedCount()
        );
    }

    HmsTenantProfile resolveTargetProfile(UserContext caller, Long requestedProfileId) {
        if (caller.role() == Role.MEMBER) {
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
            String message,
            String taskContext,
            String sensitivityLevel,
            String targetMemoryZone
    ) {
        public WorkspaceChatRequest(Long profileId, String sessionId, String model, String message) {
            this(profileId, sessionId, model, message, null, null, null);
        }

        public WorkspaceChatRequest(
                Long profileId,
                String sessionId,
                String model,
                String message,
                String taskContext
        ) {
            this(profileId, sessionId, model, message, taskContext, null, null);
        }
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
            String guardVerdict,
            String status,
            String approvalTicketId,
            String riskReason,
            LocalDateTime expiresAt,
            int piiRedactedCount
    ) {
    }
}
