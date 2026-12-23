package cn.edu.cumt.campus.resource.domain.port;

import java.time.Instant;
import java.time.LocalDate;

/**
 * 领域事件发布端口，用于同事务写入事务性发件箱（Outbox）。
 */
public interface EventPublisher {

    /** 发布教室/楼栋/公告/规则开放资格变更事件（IF-A-05）。 */
    void publishRoomEligibilityChanged(String scopeType, String buildingId, String roomId,
                                       String campus, String venueCategory, LocalDate date,
                                       String periodPair, String ruleVersion,
                                       long aggregateVersion, String reason, Instant effectiveAt,
                                       String traceId);

    /** 发布采集/核验健康告警事件（IF-A-06）。 */
    void publishHealthNotice(String healthType, String campus, String buildingId,
                             String venueCategory, LocalDate date, String periodPair,
                             String scopeReason, String taskId, String noticeId,
                             Instant occurredAt, Instant recoveredAt, String traceId);

    /** 发布座位布局版本变更事件（IF-A-04）。 */
    void publishLayoutChanged(String roomId, int layoutVersion, Instant occurredAt, String traceId);
}
