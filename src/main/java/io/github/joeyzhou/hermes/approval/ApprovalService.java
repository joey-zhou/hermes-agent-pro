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
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;

@Service
public class ApprovalService {

    private final HmsApprovalTicketMapper ticketMapper;
    private final AuthContextService authContextService;
    private final AuditService auditService;

    public ApprovalService(
            HmsApprovalTicketMapper ticketMapper,
            AuthContextService authContextService,
            AuditService auditService
    ) {
        this.ticketMapper = ticketMapper;
        this.authContextService = authContextService;
        this.auditService = auditService;
    }

    public List<HmsApprovalTicket> listTickets(UserContext caller, String status) {
        LambdaQueryWrapper<HmsApprovalTicket> wrapper = new LambdaQueryWrapper<HmsApprovalTicket>()
                .eq(HmsApprovalTicket::getTenantId, caller.tenantId());
        if (!caller.isOrgAdmin()) {
            wrapper.eq(HmsApprovalTicket::getDeptId, caller.deptId());
        }
        if (status != null && !status.isBlank()) {
            wrapper.eq(HmsApprovalTicket::getStatus, status.trim().toUpperCase());
        }
        wrapper.orderByDesc(HmsApprovalTicket::getCreatedAt).last("LIMIT 100");
        return ticketMapper.selectList(wrapper);
    }

    public HmsApprovalTicket createTicket(
            String tenantId,
            String deptId,
            Long profileId,
            String requesterUserId,
            String toolName,
            String argsJson,
            String riskLevel,
            String riskReason
    ) {
        HmsApprovalTicket ticket = new HmsApprovalTicket();
        ticket.setTicketId("apr_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16));
        ticket.setTenantId(tenantId);
        ticket.setDeptId(deptId);
        ticket.setProfileId(profileId);
        ticket.setRequesterUserId(requesterUserId);
        ticket.setToolName(toolName);
        ticket.setArgsJson(argsJson == null ? "{}" : argsJson);
        ticket.setRiskLevel(riskLevel == null ? "HIGH" : riskLevel);
        ticket.setRiskReason(riskReason);
        ticket.setStatus("PENDING");
        ticket.setCreatedAt(LocalDateTime.now());
        ticket.setExpiresAt(LocalDateTime.now().plusMinutes(30));
        ticketMapper.insert(ticket);

        auditService.record(new AuditEventRecord(
                tenantId, deptId, requesterUserId, profileId,
                "APPROVAL_CREATED", null, 0, 0, 0,
                BigDecimal.ZERO, BigDecimal.ZERO, "REQUIRE_APPROVAL", ticket.getTicketId(), 202, 0L,
                "高危工具 " + toolName + " 已挂起等待审批", null
        ));
        return ticket;
    }

    public HmsApprovalTicket reviewTicket(UserContext caller, String ticketId, boolean approved, String comment) {
        authContextService.assertRole(caller, Role.ORG_ADMIN);
        HmsApprovalTicket ticket = ticketMapper.selectById(ticketId);
        if (ticket == null) {
            throw ApiException.notFound("审批单不存在: " + ticketId);
        }
        authContextService.assertTenantAccess(caller, ticket.getTenantId());
        if (!"PENDING".equals(ticket.getStatus())) {
            throw ApiException.badRequest("TICKET_ALREADY_REVIEWED", "该审批单已处理: " + ticket.getStatus());
        }
        ticket.setStatus(approved ? "APPROVED" : "REJECTED");
        ticket.setReviewerId(caller.userId());
        ticket.setReviewComment(comment);
        ticket.setReviewedAt(LocalDateTime.now());
        ticketMapper.updateById(ticket);

        auditService.record(new AuditEventRecord(
                ticket.getTenantId(), ticket.getDeptId(), caller.userId(), ticket.getProfileId(),
                "APPROVAL_REVIEWED", null, 0, 0, 0,
                BigDecimal.ZERO, BigDecimal.ZERO, approved ? "ALLOW" : "BLOCK", ticket.getTicketId(), 200, 0L,
                "审批单 " + ticketId + " 已" + (approved ? "批准放行" : "驳回中止"), null
        ));
        return ticket;
    }
}
