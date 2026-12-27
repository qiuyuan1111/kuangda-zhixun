package cn.edu.cumt.campus.governance.domain.port;

import java.time.Instant;

/**
 * 消息消费去重（inbox）端口。
 */
public interface InboxRepository {

    /**
     * 记录已处理事件幂等键，首次处理返回 true，重复返回 false。
     *
     * @param consumerGroup 入参 {@code consumerGroup}
     * @param sourceModule 来源模块编码（A/B/E）
     * @param eventId 健康事件标识
     * @param eventType 事件类型
     * @param aggregateKey 事件聚合键
     * @param aggregateVersion 事件聚合版本
     * @param occurredAt 事件发生时间（UTC）
     * @param processedAt 入参 {@code processedAt}
     * @return 处理结果或查询结果
     */
    boolean markProcessed(
            String consumerGroup,
            String sourceModule,
            String eventId,
            String eventType,
            String aggregateKey,
            long aggregateVersion,
            Instant occurredAt,
            Instant processedAt
    );
}
