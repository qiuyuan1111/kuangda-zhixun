package cn.edu.cumt.campus.resource.domain.port;

import java.time.Instant;
import java.time.LocalDate;

public interface EventPublisher {

    void publishRoomEligibilityChanged(String scopeType, String buildingId, String roomId,
                                       String campus, String venueCategory, LocalDate date,
                                       String periodPair, String ruleVersion,
                                       long aggregateVersion, String reason, Instant effectiveAt,
                                       String traceId);

    void publishHealthNotice(String healthType, String campus, String buildingId,
                             String venueCategory, LocalDate date, String periodPair,
                             String scopeReason, String taskId, String noticeId,
                             Instant occurredAt, Instant recoveredAt, String traceId);

    void publishLayoutChanged(String roomId, int layoutVersion, Instant occurredAt, String traceId);
}
