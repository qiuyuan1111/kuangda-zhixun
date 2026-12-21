package cn.edu.cumt.campus.governance.domain;

import java.time.format.DateTimeFormatter;

public record HealthEventSummary(
        String eventId,
        String sourceModule,
        String healthType,
        String status,
        String occurredAt,
        String detectedAt
) {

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
