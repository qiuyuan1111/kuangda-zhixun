package cn.edu.cumt.seatmap.infrastructure;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.kafka.annotation.KafkaListener;

import java.time.Duration;
import java.util.UUID;

/** IF-A-05 仅触发复核，真实资格仍来自 IF-A-02。重复或迟到通知不会直接写入座位状态。 */
public final class EligibilityEventConsumer {
    private final EventJsonParser parser;
    private final ResourceCatalog catalog;
    private final Cache<UUID, Boolean> handled = Caffeine.newBuilder()
            .expireAfterWrite(Duration.ofMinutes(10)).maximumSize(8192).build();

    public EligibilityEventConsumer(EventJsonParser parser, ResourceCatalog catalog) {
        this.parser = parser;
        this.catalog = catalog;
    }

    @KafkaListener(id = "seatmap-d-eligibility-changed",
            topics = "${seatmap.kafka.eligibility-changed.topic:campus.room.eligibility.changed.v1}",
            groupId = "${seatmap.kafka.eligibility-changed.group:campus-d-room_eligibility_changed-v1}")
    public void onEligibilityChanged(ConsumerRecord<String, String> record) {
        var change = parser.eligibilityChange(record.key(), record.value());
        handled.get(change.eventId(), ignored -> {
            catalog.eligibilityChanged(change);
            return Boolean.TRUE;
        });
    }
}
