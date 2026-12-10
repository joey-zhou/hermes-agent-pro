package io.github.joeyzhou.hermes.audit;

import java.math.BigDecimal;

public record AuditEventRecord(
        String tenantId,
        String deptId,
        String userId,
        Long profileId,
        String eventType,
        String model,
        int promptTokens,
        int completionTokens,
        int totalTokens,
        BigDecimal costUsd,
        BigDecimal costCny,
        String guardVerdict,
        String approvalTicketId,
        int httpStatus,
        long latencyMs,
        String summary,
        String detailJson
) {

    public static AuditEventRecord simple(
            String tenantId,
            String deptId,
            String userId,
            Long profileId,
            String eventType,
            int httpStatus,
            String summary
    ) {
        return new AuditEventRecord(
                tenantId,
                deptId,
                userId,
                profileId,
                eventType,
                null,
                0,
                0,
                0,
                BigDecimal.ZERO,
                BigDecimal.ZERO,
                "ALLOW",
                null,
                httpStatus,
                0L,
                summary,
                null
        );
    }
}
