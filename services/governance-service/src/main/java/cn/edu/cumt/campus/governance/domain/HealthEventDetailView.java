package cn.edu.cumt.campus.governance.domain;

import java.util.List;

/**
 * 健康事件详情视图，含事件摘要与日志轨迹。
 */
public record HealthEventDetailView(
        String eventId,
        String healthType,
        String status,
        List<HealthEventLogItem> logs
) {
}
