package cn.edu.cumt.campus.governance.domain;

import java.util.List;

public record HealthEventPage(
        List<HealthEventSummary> items,
        int page,
        int pageSize,
        long total
) {
}
