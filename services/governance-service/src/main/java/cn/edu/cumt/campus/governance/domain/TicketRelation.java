package cn.edu.cumt.campus.governance.domain;

import java.time.Instant;

public record TicketRelation(
        long relationId,
        String ticketNo,
        String relatedTicketNo,
        String relationType,
        String relationStatus,
        String reason,
        String operatorId,
        Instant createdAt,
        Instant confirmedAt
) {

    public String otherTicketNo(String queriedTicketNo) {
        return ticketNo.equals(queriedTicketNo) ? relatedTicketNo : ticketNo;
    }
}
