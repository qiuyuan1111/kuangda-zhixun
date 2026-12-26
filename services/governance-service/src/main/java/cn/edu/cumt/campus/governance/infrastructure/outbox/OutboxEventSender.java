package cn.edu.cumt.campus.governance.infrastructure.outbox;

public interface OutboxEventSender {

    void send(String topic, String key, String payload);
}
