package cn.edu.cumt.campus.governance.domain;

import java.time.Instant;

public record AdminTicket(
        String ticketNo,
        String studentId,
        String roomId,
        long layoutVersion,
        String posId,
        String problemType,
        String description,
        String status,
        Instant observedAt,
        String source,
        String handlerId,
        Boolean affectsUse,
        String conclusion,
        String closeReason,
        Instant verifiedAt,
        Instant closedAt,
        Instant createdAt,
        Instant updatedAt,
        long version,
        String traceId
) {

    public AdminTicket accepted(String newHandlerId, Instant now) {
        return new AdminTicket(ticketNo, studentId, roomId, layoutVersion, posId, problemType, description,
                "PROCESSING", observedAt, source, newHandlerId, affectsUse, conclusion, closeReason,
                verifiedAt, closedAt, createdAt, now, version + 1, traceId);
    }

    public AdminTicket verified(boolean newAffectsUse, String newConclusion, Instant now) {
        return new AdminTicket(ticketNo, studentId, roomId, layoutVersion, posId, problemType, description,
                status, observedAt, source, handlerId, newAffectsUse, newConclusion, closeReason,
                now, closedAt, createdAt, now, version + 1, traceId);
    }

    public AdminTicket repaired(String newConclusion, Instant now) {
        return new AdminTicket(ticketNo, studentId, roomId, layoutVersion, posId, problemType, description,
                "REPAIRED", observedAt, source, handlerId, affectsUse, newConclusion, closeReason,
                verifiedAt, closedAt, createdAt, now, version + 1, traceId);
    }

    public AdminTicket mappedToStatus(String newStatus, Instant now) {
        return new AdminTicket(ticketNo, studentId, roomId, layoutVersion, posId, problemType, description,
                newStatus, observedAt, source, handlerId, affectsUse, conclusion, closeReason,
                verifiedAt, closedAt, createdAt, now, version + 1, traceId);
    }

    public AdminTicket closed(String newConclusion, String newCloseReason, String newHandlerId, Instant now) {
        return new AdminTicket(ticketNo, studentId, roomId, layoutVersion, posId, problemType, description,
                "CLOSED", observedAt, source, newHandlerId, affectsUse, newConclusion, newCloseReason,
                verifiedAt, now, createdAt, now, version + 1, traceId);
    }
}
