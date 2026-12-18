package cn.edu.cumt.campus.governance.domain;

public record TicketAuditItem(String action, String operatorId, String occurredAt, String conclusion) {
}
