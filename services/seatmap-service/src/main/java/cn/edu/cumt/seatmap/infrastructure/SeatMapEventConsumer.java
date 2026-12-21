package cn.edu.cumt.seatmap.infrastructure;

import cn.edu.cumt.seatmap.application.ProjectionSyncService;
import cn.edu.cumt.seatmap.application.ProjectionSyncService.Outcome;
import cn.edu.cumt.seatmap.domain.EventConflictException;
import cn.edu.cumt.seatmap.domain.InvalidProjectionEventException;
import cn.edu.cumt.seatmap.domain.ProjectionEvent;
import cn.edu.cumt.seatmap.domain.RetryableProjectionException;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;

/** 订阅 D 的四类事件；仅记录事件元数据，不输出载荷、posId 或消费者凭据。 */
public final class SeatMapEventConsumer {
    private static final Logger LOG = LoggerFactory.getLogger(SeatMapEventConsumer.class);
    private final EventJsonParser parser;
    private final ProjectionSyncService sync;

    public SeatMapEventConsumer(EventJsonParser parser, ProjectionSyncService sync) {
        this.parser = parser;
        this.sync = sync;
    }

    @KafkaListener(id = "seatmap-d-seat-state",
            topics = "${seatmap.kafka.seat-state.topic:campus.seat.state.published.v1}",
            groupId = "${seatmap.kafka.seat-state.group:campus-d-seat_state_published-v1}")
    public void onSeatState(ConsumerRecord<String, String> record) {
        consume(record);
    }

    @KafkaListener(id = "seatmap-d-monitor-invalid",
            topics = "${seatmap.kafka.monitor-invalid.topic:campus.monitor.invalid.v1}",
            groupId = "${seatmap.kafka.monitor-invalid.group:campus-d-monitor_invalid-v1}")
    public void onMonitorInvalid(ConsumerRecord<String, String> record) {
        consume(record);
    }

    @KafkaListener(id = "seatmap-d-layout-changed",
            topics = "${seatmap.kafka.layout-changed.topic:campus.layout.changed.v1}",
            groupId = "${seatmap.kafka.layout-changed.group:campus-d-layout_changed-v1}")
    public void onLayoutChanged(ConsumerRecord<String, String> record) {
        consume(record);
    }

    @KafkaListener(id = "seatmap-d-restriction-changed",
            topics = "${seatmap.kafka.restriction-changed.topic:campus.restriction.changed.v1}",
            groupId = "${seatmap.kafka.restriction-changed.group:campus-d-restriction_changed-v1}")
    public void onRestrictionChanged(ConsumerRecord<String, String> record) {
        consume(record);
    }

    private void consume(ConsumerRecord<String, String> record) {
        try {
            ProjectionEvent event = parser.parse(record.value());
            Outcome outcome = sync.handle(event);
            if (requiresRetry(event, outcome)) {
                throw new RetryableProjectionException("投影依赖暂未就绪: " + outcome);
            }
            if (outcome == Outcome.UNSUPPORTED_SOURCE) {
                throw new InvalidProjectionEventException("实时投影不接受 REPLAY 来源");
            }
            LOG.atInfo().addKeyValue("service", "seatmap-service")
                    .addKeyValue("environment", System.getenv().getOrDefault("APP_ENV", "unknown"))
                    .addKeyValue("event", "EVENT_CONSUMED")
                    .addKeyValue("topic", record.topic())
                    .addKeyValue("partition", record.partition())
                    .addKeyValue("offset", record.offset())
                    .addKeyValue("outcome", outcome)
                    .log("投影事件处理完成");
        } catch (InvalidProjectionEventException | EventConflictException rejected) {
            LOG.atError().addKeyValue("service", "seatmap-service")
                    .addKeyValue("environment", System.getenv().getOrDefault("APP_ENV", "unknown"))
                    .addKeyValue("event", "EVENT_REJECTED")
                    .addKeyValue("topic", record.topic())
                    .addKeyValue("partition", record.partition())
                    .addKeyValue("offset", record.offset())
                    .addKeyValue("exception", rejected.getClass().getSimpleName())
                    .log("投影事件被拒绝，移交 DLT");
            throw rejected;
        } catch (RetryableProjectionException unavailable) {
            LOG.atWarn().addKeyValue("service", "seatmap-service")
                    .addKeyValue("environment", System.getenv().getOrDefault("APP_ENV", "unknown"))
                    .addKeyValue("event", "EVENT_RETRY")
                    .addKeyValue("topic", record.topic())
                    .addKeyValue("partition", record.partition())
                    .addKeyValue("offset", record.offset())
                    .addKeyValue("outcome", unavailable.getMessage())
                    .log("投影事件暂不可应用，有限重试");
            throw unavailable;
        } catch (RuntimeException unavailable) {
            LOG.atError().addKeyValue("service", "seatmap-service")
                    .addKeyValue("environment", System.getenv().getOrDefault("APP_ENV", "unknown"))
                    .addKeyValue("event", "EVENT_SYNC_FAILED")
                    .addKeyValue("topic", record.topic())
                    .addKeyValue("partition", record.partition())
                    .addKeyValue("offset", record.offset())
                    .addKeyValue("exception", unavailable.getClass().getSimpleName())
                    .log("投影事件处理失败");
            throw unavailable;
        }
    }

    private static boolean requiresRetry(ProjectionEvent event, Outcome outcome) {
        if (outcome == Outcome.DEPENDENCY_UNAVAILABLE || outcome == Outcome.LAYOUT_MISSING
                || outcome == Outcome.LAYOUT_NOT_READY) {
            return true;
        }
        return outcome == Outcome.VERSION_MISMATCH
                && (event instanceof ProjectionEvent.LayoutChanged
                || event instanceof ProjectionEvent.RestrictionChanged);
    }
}
