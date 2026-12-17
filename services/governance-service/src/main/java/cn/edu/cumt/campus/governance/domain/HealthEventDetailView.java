package cn.edu.cumt.campus.governance.domain;

import java.util.List;

public record HealthEventDetailView(
        String eventId,
        String healthType,
        String status,
        List<HealthEventLogItem> logs
) {
}
