package cn.edu.cumt.campus.governance.infrastructure.outbox;

/**
 * 发件箱事件发送端口。
 */
public interface OutboxEventSender {

    /**
     * 将事件同步发送到指定 Kafka topic 并等待确认。
     *
     * @param topic Kafka topic
     * @param key 消息键
     * @param payload 事件载荷 JSON
     */
    void send(String topic, String key, String payload);
}
