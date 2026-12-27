package cn.edu.cumt.campus.governance.domain;

/**
 * 工单审计明细视图。
 */
public record TicketAuditItem(String action, String operatorId, String occurredAt, String conclusion) {
}
