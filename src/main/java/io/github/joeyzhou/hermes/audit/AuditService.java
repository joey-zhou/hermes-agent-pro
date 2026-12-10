package io.github.joeyzhou.hermes.audit;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import io.github.joeyzhou.hermes.audit.entity.HmsAuditEvent;
import io.github.joeyzhou.hermes.audit.mapper.HmsAuditEventMapper;
import io.github.joeyzhou.hermes.auth.UserContext;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * 不可篡改审计服务：只追加写入、按调用者租户与部门边界严格过滤查询。
 */
@Service
public class AuditService {

    private static final int MAX_QUERY_LIMIT = 200;

    private final HmsAuditEventMapper auditEventMapper;

    public AuditService(HmsAuditEventMapper auditEventMapper) {
        this.auditEventMapper = auditEventMapper;
    }

    public HmsAuditEvent record(AuditEventRecord record) {
        HmsAuditEvent event = new HmsAuditEvent();
        event.setEventId("evt_" + UUID.randomUUID().toString().replace("-", "").substring(0, 20));
        event.setTenantId(record.tenantId());
        event.setDeptId(record.deptId());
        event.setUserId(record.userId());
        event.setProfileId(record.profileId());
        event.setEventType(record.eventType());
        event.setModel(record.model());
        event.setPromptTokens(record.promptTokens());
        event.setCompletionTokens(record.completionTokens());
        event.setTotalTokens(record.totalTokens());
        event.setCostUsd(record.costUsd() == null ? BigDecimal.ZERO : record.costUsd());
        event.setCostCny(record.costCny() == null ? BigDecimal.ZERO : record.costCny());
        event.setGuardVerdict(record.guardVerdict() == null ? "ALLOW" : record.guardVerdict());
        event.setApprovalTicketId(record.approvalTicketId());
        event.setHttpStatus(record.httpStatus());
        event.setLatencyMs(record.latencyMs());
        event.setSummary(truncate(record.summary(), 500));
        event.setDetailJson(record.detailJson());
        event.setCreatedAt(LocalDateTime.now());
        auditEventMapper.insert(event);
        return event;
    }

    public List<HmsAuditEvent> queryEvents(
            UserContext caller,
            String deptId,
            String eventType,
            Long profileId,
            int limit
    ) {
        int safeLimit = Math.max(1, Math.min(limit, MAX_QUERY_LIMIT));
        LambdaQueryWrapper<HmsAuditEvent> wrapper = new LambdaQueryWrapper<HmsAuditEvent>()
                .eq(HmsAuditEvent::getTenantId, caller.tenantId());
        if (caller.isOrgAdmin()) {
            if (deptId != null && !deptId.isBlank()) {
                wrapper.eq(HmsAuditEvent::getDeptId, deptId.trim());
            }
        } else {
            // 非管理员强制锁定自身部门，防止越权窥探其他部门审计记录。
            wrapper.eq(HmsAuditEvent::getDeptId, caller.deptId());
        }
        if (eventType != null && !eventType.isBlank()) {
            wrapper.eq(HmsAuditEvent::getEventType, eventType.trim());
        }
        if (profileId != null) {
            wrapper.eq(HmsAuditEvent::getProfileId, profileId);
        }
        wrapper.orderByDesc(HmsAuditEvent::getId)
                .last("LIMIT " + safeLimit);
        return auditEventMapper.selectList(wrapper);
    }

    private static String truncate(String value, int maxLen) {
        if (value == null || value.length() <= maxLen) {
            return value;
        }
        return value.substring(0, maxLen);
    }
}
