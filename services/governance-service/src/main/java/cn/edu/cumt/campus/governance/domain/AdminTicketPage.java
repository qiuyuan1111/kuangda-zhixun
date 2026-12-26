package cn.edu.cumt.campus.governance.domain;

import java.util.List;

/**
 * 管理员工单分页结果。
 */
public record AdminTicketPage(
        List<AdminTicketSummary> items,
        int page,
        int pageSize,
        long total
) {
}
