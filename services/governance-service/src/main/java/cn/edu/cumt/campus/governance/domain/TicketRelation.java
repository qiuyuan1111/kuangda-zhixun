package cn.edu.cumt.campus.governance.domain;

import java.time.Instant;

/**
 * 同座位反馈关联记录。
 */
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

    /**
     * 返回关联中的另一方工单号（排除当前查询工单）。
     *
     * @param queriedTicketNo 入参 {@code queriedTicketNo}
     * @return 处理结果或查询结果
     */
    public String otherTicketNo(String queriedTicketNo) {
        return ticketNo.equals(queriedTicketNo) ? relatedTicketNo : ticketNo;
    }
}
