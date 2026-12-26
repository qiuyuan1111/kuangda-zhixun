package cn.edu.cumt.campus.governance.domain;

import java.util.List;

/**
 * 健康事件分页结果。
 */
public record HealthEventPage(
        List<HealthEventSummary> items,
        int page,
        int pageSize,
        long total
) {
}
