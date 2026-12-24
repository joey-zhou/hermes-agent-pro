package io.github.joeyzhou.hermes.approval;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import io.github.joeyzhou.hermes.approval.entity.HmsApprovalTicket;
import io.github.joeyzhou.hermes.approval.mapper.HmsApprovalTicketMapper;
import io.github.joeyzhou.hermes.audit.AuditEventRecord;
import io.github.joeyzhou.hermes.audit.AuditService;
import io.github.joeyzhou.hermes.auth.AuthContextService;
import io.github.joeyzhou.hermes.auth.Role;
import io.github.joeyzhou.hermes.auth.UserContext;
import io.github.joeyzhou.hermes.common.ApiException;
import io.github.joeyzhou.hermes.config.HermesProperties;
import io.github.joeyzhou.hermes.guard.HighRiskRuleEngine;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * 分级确认与主管审批状态机：
 * - 局部敏感动作走本人一键确认（SELF_CONFIRM），不打扰上级；
 * - 不可逆组织级高危进主管审批（PENDING），附任务上下文、短超时自动过期、支持随时撤回与 24h 同类免审。
 */
@Service
public class ApprovalService {

    private static final Logger log = LoggerFactory.getLogger(ApprovalService.class);

    private final HmsApprovalTicketMapper ticketMapper;
    private final AuthContextService authContextService;
    private final AuditService auditService;
    private final HermesProperties properties;
    private final HighRiskRuleEngine ruleEngine;
    private final ObjectProvider<ApprovalExecutionHook> executionHookProvider;
    private final ObjectProvider<ImApprovalCardSender> cardSenderProvider;
    private final Map<String, Instant> deptExemptions = new ConcurrentHashMap<>();
    private final Map<String, Deque<Instant>> highCostQuotaWindows = new ConcurrentHashMap<>();

    @Autowired
    public ApprovalService(
            HmsApprovalTicketMapper ticketMapper,
            AuthContextService authContextService,
            AuditService auditService,
            HermesProperties properties,
            HighRiskRuleEngine ruleEngine,
            ObjectProvider<ApprovalExecutionHook> executionHookProvider,
            ObjectProvider<ImApprovalCardSender> cardSenderProvider
    ) {
        this.ticketMapper = ticketMapper;
        this.authContextService = authContextService;
        this.auditService = auditService;
        this.properties = properties;
        this.ruleEngine = ruleEngine;
        this.executionHookProvider = executionHookProvider;
        this.cardSenderProvider = cardSenderProvider;
    }

    public ApprovalService(
            HmsApprovalTicketMapper ticketMapper,
            AuthContextService authContextService,
            AuditService auditService,
            HermesProperties properties,
            ObjectProvider<ApprovalExecutionHook> executionHookProvider,
            ObjectProvider<ImApprovalCardSender> cardSenderProvider
    ) {
        this(ticketMapper, authContextService, auditService, properties,
                new HighRiskRuleEngine(), executionHookProvider, cardSenderProvider);
    }

    public List<HmsApprovalTicket> listTickets(UserContext caller, String status) {
        expireStaleTickets(caller.tenantId());
        LambdaQueryWrapper<HmsApprovalTicket> wrapper = new LambdaQueryWrapper<HmsApprovalTicket>()
                .eq(HmsApprovalTicket::getTenantId, caller.tenantId())
                // 本人确认单（cfm_*）仅在对话内处理，不占主管审批队列（apr_*）。
                .likeRight(HmsApprovalTicket::getTicketId, "apr_");
        if (!caller.isOrgAdmin()) {
            wrapper.eq(HmsApprovalTicket::getDeptId, caller.deptId());
        }
        if (status != null && !status.isBlank()) {
            wrapper.eq(HmsApprovalTicket::getStatus, status.trim().toUpperCase());
        }
        wrapper.orderByDesc(HmsApprovalTicket::getCreatedAt).last("LIMIT 100");
        return ticketMapper.selectList(wrapper);
    }

    public long countPending(UserContext caller) {
        expireStaleTickets(caller.tenantId());
        LambdaQueryWrapper<HmsApprovalTicket> wrapper = new LambdaQueryWrapper<HmsApprovalTicket>()
                .eq(HmsApprovalTicket::getTenantId, caller.tenantId())
                .eq(HmsApprovalTicket::getStatus, "PENDING");
        if (!caller.isOrgAdmin()) {
            wrapper.eq(HmsApprovalTicket::getDeptId, caller.deptId());
        }
        return ticketMapper.selectCount(wrapper);
    }

    public boolean isDepartmentExempted(String tenantId, String deptId, String toolName) {
        if (isSingleApprovalOnly(toolName)) {
            return false;
        }
        String key = exemptionKey(tenantId, deptId, toolName);
        Instant until = deptExemptions.get(key);
        if (until == null) {
            return false;
        }
        if (Instant.now().isAfter(until)) {
            deptExemptions.remove(key);
            return false;
        }
        return true;
    }

    /**
     * 高费用工具滑动 1 小时调用配额预占，避免连续审批请求击穿部门预算上限。
     */
    public boolean tryAcquireHighCostQuota(String tenantId, String deptId, String toolName, int maxCallsPerHour) {
        if (maxCallsPerHour <= 0) {
            return true;
        }
        String key = exemptionKey(tenantId, deptId, toolName);
        Instant now = Instant.now();
        Instant cutoff = now.minus(1, ChronoUnit.HOURS);
        boolean[] allowed = new boolean[1];
        highCostQuotaWindows.compute(key, (k, existing) -> {
            Deque<Instant> window = existing != null ? existing : new ArrayDeque<>();
            while (!window.isEmpty() && window.peekFirst().isBefore(cutoff)) {
                window.pollFirst();
            }
            if (window.size() < maxCallsPerHour) {
                window.addLast(now);
                allowed[0] = true;
            }
            return window;
        });
        return allowed[0];
    }

    private boolean isSingleApprovalOnly(String toolName) {
        return ruleEngine != null
                && ruleEngine.findPolicyByDetector(toolName)
                .map(HighRiskRuleEngine.ToolPolicyTemplate::singleApprovalOnly)
                .orElse(false);
    }

    public HmsApprovalTicket createSelfConfirmTicket(
            String tenantId,
            String deptId,
            Long profileId,
            String requesterUserId,
            String toolName,
            String argsJson,
            String riskReason
    ) {
        int timeoutMin = Math.max(1, properties.getGuard().getApprovalTimeoutMinutes());
        HmsApprovalTicket ticket = new HmsApprovalTicket();
        ticket.setTicketId("cfm_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16));
        ticket.setTenantId(tenantId);
        ticket.setDeptId(deptId);
        ticket.setProfileId(profileId);
        ticket.setRequesterUserId(requesterUserId);
        ticket.setToolName(toolName);
        ticket.setArgsJson(argsJson == null ? "{}" : argsJson);
        ticket.setRiskLevel("MEDIUM");
        ticket.setRiskReason(riskReason);
        ticket.setStatus("SELF_CONFIRM");
        ticket.setCreatedAt(LocalDateTime.now());
        ticket.setExpiresAt(LocalDateTime.now().plusMinutes(timeoutMin));
        ticketMapper.insert(ticket);

        auditService.record(new AuditEventRecord(
                tenantId, deptId, requesterUserId, profileId,
                "SELF_CONFIRM_REQUIRED", null, 0, 0, 0,
                BigDecimal.ZERO, BigDecimal.ZERO, "SELF_CONFIRM", ticket.getTicketId(), 202, 0L,
                "局部敏感操作等待本人确认: " + toolName, null
        ));
        return ticket;
    }

    public HmsApprovalTicket createTicket(
            String tenantId,
            String deptId,
            Long profileId,
            String profileCode,
            String deptName,
            String requesterUserId,
            String toolName,
            String argsJson,
            String riskLevel,
            String riskReason
    ) {
        int timeoutMin = Math.max(1, properties.getGuard().getApprovalTimeoutMinutes());
        HmsApprovalTicket ticket = new HmsApprovalTicket();
        ticket.setTicketId("apr_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16));
        ticket.setTenantId(tenantId);
        ticket.setDeptId(deptId);
        ticket.setProfileId(profileId);
        ticket.setRequesterUserId(requesterUserId);
        ticket.setToolName(toolName);
        ticket.setArgsJson(argsJson == null ? "{}" : argsJson);
        ticket.setRiskLevel(riskLevel == null ? "CRITICAL" : riskLevel);
        ticket.setRiskReason(riskReason);
        ticket.setStatus("PENDING");
        ticket.setCreatedAt(LocalDateTime.now());
        ticket.setExpiresAt(LocalDateTime.now().plusMinutes(timeoutMin));
        ticketMapper.insert(ticket);

        auditService.record(new AuditEventRecord(
                tenantId, deptId, requesterUserId, profileId,
                "APPROVAL_CREATED", null, 0, 0, 0,
                BigDecimal.ZERO, BigDecimal.ZERO, "REQUIRE_APPROVAL", ticket.getTicketId(), 202, 0L,
                "不可逆高危操作提交主管审批（" + timeoutMin + " 分钟内有效）: " + toolName, null
        ));

        ImApprovalCardSender sender = cardSenderProvider != null ? cardSenderProvider.getIfAvailable() : null;
        if (sender != null) {
            sender.notifyApprovalRequested(ticket, profileCode, deptName);
        }
        return ticket;
    }

    /**
     * 局部敏感操作由发起人本人确认执行或取消，不打扰主管。
     */
    public ReviewOutcome confirmSelfTicket(UserContext caller, String ticketId, boolean confirmed) {
        HmsApprovalTicket ticket = ticketMapper.selectById(ticketId);
        if (ticket == null) {
            throw ApiException.notFound("确认单不存在: " + ticketId);
        }
        authContextService.assertTenantAccess(caller, ticket.getTenantId());
        if (!caller.isOrgAdmin() && !caller.userId().equals(ticket.getRequesterUserId())) {
            throw ApiException.forbidden("仅发起人本人可确认该操作");
        }
        if (!"SELF_CONFIRM".equals(ticket.getStatus())) {
            throw ApiException.badRequest("TICKET_ALREADY_HANDLED", "确认单已处理: " + ticket.getStatus());
        }
        if (isExpired(ticket)) {
            ticket.setStatus("EXPIRED");
            ticketMapper.updateById(ticket);
            throw ApiException.badRequest("TICKET_EXPIRED", "确认已超时，请重新发送");
        }

        ticket.setStatus(confirmed ? "APPROVED" : "CANCELLED");
        ticket.setReviewerId(caller.userId());
        ticket.setReviewComment(confirmed ? "发起人本人确认执行" : "发起人已取消");
        ticket.setReviewedAt(LocalDateTime.now());
        ticketMapper.updateById(ticket);

        String resumedReply = confirmed ? resumeSafely(ticket) : null;
        auditService.record(new AuditEventRecord(
                ticket.getTenantId(), ticket.getDeptId(), caller.userId(), ticket.getProfileId(),
                confirmed ? "SELF_CONFIRMED" : "SELF_CANCELLED", null, 0, 0, 0,
                BigDecimal.ZERO, BigDecimal.ZERO, confirmed ? "ALLOW" : "BLOCK", ticket.getTicketId(), 200, 0L,
                "本人" + (confirmed ? "确认执行 " : "取消 ") + ticket.getToolName(), null
        ));
        return new ReviewOutcome(ticket, resumedReply, false);
    }

    /**
     * 发起人随时撤回尚未审批的工单，避免主管未及时响应时无效等待。
     */
    public HmsApprovalTicket cancelTicket(UserContext caller, String ticketId) {
        HmsApprovalTicket ticket = ticketMapper.selectById(ticketId);
        if (ticket == null) {
            throw ApiException.notFound("审批单不存在: " + ticketId);
        }
        authContextService.assertTenantAccess(caller, ticket.getTenantId());
        if (!caller.isOrgAdmin() && !caller.userId().equals(ticket.getRequesterUserId())) {
            throw ApiException.forbidden("仅发起人或管理员可撤回该申请");
        }
        if (!"PENDING".equals(ticket.getStatus()) && !"SELF_CONFIRM".equals(ticket.getStatus())) {
            throw ApiException.badRequest("TICKET_CANNOT_CANCEL", "当前状态不可撤回: " + ticket.getStatus());
        }
        ticket.setStatus("CANCELLED");
        ticket.setReviewerId(caller.userId());
        ticket.setReviewComment("发起人已撤回");
        ticket.setReviewedAt(LocalDateTime.now());
        ticketMapper.updateById(ticket);

        auditService.record(new AuditEventRecord(
                ticket.getTenantId(), ticket.getDeptId(), caller.userId(), ticket.getProfileId(),
                "APPROVAL_CANCELLED", null, 0, 0, 0,
                BigDecimal.ZERO, BigDecimal.ZERO, "BLOCK", ticket.getTicketId(), 200, 0L,
                "审批单 " + ticketId + " 已被发起人撤回", null
        ));
        return ticket;
    }

    public ReviewOutcome reviewTicket(
            UserContext caller,
            String ticketId,
            boolean approved,
            String comment,
            boolean grantExemption24h
    ) {
        authContextService.assertRole(caller, Role.ORG_ADMIN);
        HmsApprovalTicket ticket = ticketMapper.selectById(ticketId);
        if (ticket == null) {
            throw ApiException.notFound("审批单不存在: " + ticketId);
        }
        authContextService.assertTenantAccess(caller, ticket.getTenantId());
        return completeReview(ticket, caller.userId(), approved, comment, "WEB", grantExemption24h);
    }

    public ReviewOutcome reviewByImAction(
            String channel,
            String reviewerId,
            String ticketId,
            boolean approved,
            String comment
    ) {
        HmsApprovalTicket ticket = ticketMapper.selectById(ticketId);
        if (ticket == null) {
            throw ApiException.notFound("审批单不存在: " + ticketId);
        }
        return completeReview(ticket, reviewerId, approved, comment, channel.toUpperCase(), false);
    }

    private ReviewOutcome completeReview(
            HmsApprovalTicket ticket,
            String reviewerId,
            boolean approved,
            String comment,
            String source,
            boolean grantExemption24h
    ) {
        if (!"PENDING".equals(ticket.getStatus())) {
            throw ApiException.badRequest("TICKET_ALREADY_REVIEWED", "审批单已处理: " + ticket.getStatus());
        }
        if (isExpired(ticket)) {
            ticket.setStatus("EXPIRED");
            ticketMapper.updateById(ticket);
            throw ApiException.badRequest("TICKET_EXPIRED", "审批单已超时过期，请重新发起");
        }

        ticket.setStatus(approved ? "APPROVED" : "REJECTED");
        ticket.setReviewerId(reviewerId);
        ticket.setReviewComment(comment != null && !comment.isBlank() ? comment : ("通过 " + source + " 处理"));
        ticket.setReviewedAt(LocalDateTime.now());
        ticketMapper.updateById(ticket);

        boolean exempted = false;
        // 高费用工具强制单次审批，即使主管勾选 24h 免审也不写入部门豁免表。
        if (approved && grantExemption24h && ticket.getToolName() != null && !isSingleApprovalOnly(ticket.getToolName())) {
            deptExemptions.put(
                    exemptionKey(ticket.getTenantId(), ticket.getDeptId(), ticket.getToolName()),
                    Instant.now().plus(24, ChronoUnit.HOURS)
            );
            exempted = true;
        }

        String resumedReply = approved ? resumeSafely(ticket) : null;
        auditService.record(new AuditEventRecord(
                ticket.getTenantId(), ticket.getDeptId(), reviewerId, ticket.getProfileId(),
                approved ? "APPROVAL_APPROVED" : "APPROVAL_REJECTED", null, 0, 0, 0,
                BigDecimal.ZERO, BigDecimal.ZERO, approved ? "ALLOW" : "BLOCK", ticket.getTicketId(), 200, 0L,
                "[" + source + "] " + ticket.getTicketId()
                        + (approved ? (exempted ? " 已批准并授权部门 24h 免审" : " 已批准并执行") : " 已驳回"),
                null
        ));
        return new ReviewOutcome(ticket, resumedReply, exempted);
    }

    private String resumeSafely(HmsApprovalTicket ticket) {
        ApprovalExecutionHook hook = executionHookProvider != null ? executionHookProvider.getIfAvailable() : null;
        if (hook == null) {
            return null;
        }
        try {
            return hook.resumeApprovedTicket(ticket);
        } catch (Exception ex) {
            log.warn("Failed to resume ticket={}", ticket.getTicketId(), ex);
            return "已放行，但执行失败: " + ex.getMessage();
        }
    }

    private void expireStaleTickets(String tenantId) {
        if (ticketMapper == null) {
            return;
        }
        List<HmsApprovalTicket> stale = ticketMapper.selectList(new LambdaQueryWrapper<HmsApprovalTicket>()
                .eq(HmsApprovalTicket::getTenantId, tenantId)
                .in(HmsApprovalTicket::getStatus, List.of("PENDING", "SELF_CONFIRM"))
                .lt(HmsApprovalTicket::getExpiresAt, LocalDateTime.now()));
        for (HmsApprovalTicket t : stale) {
            t.setStatus("EXPIRED");
            t.setReviewComment("超时未处理，已自动取消");
            ticketMapper.updateById(t);
        }
    }

    private static boolean isExpired(HmsApprovalTicket ticket) {
        return ticket.getExpiresAt() != null && ticket.getExpiresAt().isBefore(LocalDateTime.now());
    }

    private static String exemptionKey(String tenantId, String deptId, String toolName) {
        return tenantId + ":" + deptId + ":" + toolName;
    }

    public record ReviewOutcome(HmsApprovalTicket ticket, String resumedReply, boolean exemption24hGranted) {
    }
}
