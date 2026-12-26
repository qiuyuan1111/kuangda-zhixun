package cn.edu.cumt.campus.governance.domain;

/**
 * 工单流转结果（工单号、状态与版本）。
 */
public record TicketTransitionResult(String ticketNo, String status, long version) {
}
