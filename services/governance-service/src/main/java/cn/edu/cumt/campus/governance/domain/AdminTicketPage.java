package cn.edu.cumt.campus.governance.domain;

import java.util.List;

public record AdminTicketPage(
        List<AdminTicketSummary> items,
        int page,
        int pageSize,
        long total
) {
}
