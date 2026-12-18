package cn.edu.cumt.campus.governance.domain;

import java.util.List;

public record TicketDetailView(
        AdminTicketSummary ticket,
        List<TicketAuditItem> audit,
        List<TicketEvidenceItem> evidence
) {
}
