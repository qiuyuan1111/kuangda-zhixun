package cn.edu.cumt.campus.governance.domain;

import java.time.format.DateTimeFormatter;

/**
 * 健康事件对外摘要视图。
 */
public record HealthEventSummary(
        String eventId,
        String sourceModule,
        String healthType,
        String status,
        String occurredAt,
        String detectedAt
) {

    /**
     * 将健康事件转换为对外摘要视图。
     *
     * @param event 健康事件领域记录
     * @return 处理结果或查询结果
     */
    public static HealthEventSummary from(HealthEvent event) {
        return new HealthEventSummary(
                event.eventId(),
                event.sourceModule(),
                event.healthType(),
                event.status(),
                DateTimeFormatter.ISO_INSTANT.format(event.occurredAt()),
                DateTimeFormatter.ISO_INSTANT.format(event.detectedAt()));
    }
}
