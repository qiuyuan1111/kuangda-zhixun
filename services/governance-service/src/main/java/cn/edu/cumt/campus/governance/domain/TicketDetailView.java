package cn.edu.cumt.campus.governance.domain;

import java.util.List;

/**
 * 工单详情视图（摘要、审计与证据）。
 */
public record TicketDetailView(
        AdminTicketSummary ticket,
        List<TicketAuditItem> audit,
        List<TicketEvidenceItem> evidence
) {
}
