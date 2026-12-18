package cn.edu.cumt.campus.governance.domain;

import java.time.Instant;

public record TicketAudit(
        String ticketNo,
        String operatorId,
        String action,
        String afterStatus,
        String afterSnapshotJson,
        String conclusion,
        Instant occurredAt,
        String traceId
) {
}
