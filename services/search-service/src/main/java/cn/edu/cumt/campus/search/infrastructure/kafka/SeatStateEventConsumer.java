package cn.edu.cumt.campus.search.infrastructure.kafka;

import cn.edu.cumt.campus.search.application.TideHistoryAggregationService;
import cn.edu.cumt.campus.search.domain.model.TideFrameSample;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import java.util.Optional;

/**
 * C 消费 B IF-B-01（campus.seat.state.published.v1），消费组 campus-c-seat_state_published-v1。
 * 按冻结 contracts/topics.csv 仅消费本模块事件，不访问 B 历史查询接口。
 */
@Component
@ConditionalOnProperty(prefix = "campus.search.tide.history", name = "mode",
        havingValue = "kafka", matchIfMissing = true)
public class SeatStateEventConsumer {

    private static final Logger log = LoggerFactory.getLogger(SeatStateEventConsumer.class);
    public static final String TOPIC = "campus.seat.state.published.v1";
    public static final String GROUP_ID = "campus-c-seat_state_published-v1";

    private final SeatStatePublishedParser parser;
    private final TideHistoryAggregationService aggregationService;

    public SeatStateEventConsumer(SeatStatePublishedParser parser,
                                  TideHistoryAggregationService aggregationService) {
        this.parser = parser;
        this.aggregationService = aggregationService;
    }

    @KafkaListener(topics = TOPIC, groupId = GROUP_ID)
    public void onMessage(ConsumerRecord<String, String> record) {
        if (record == null) {
            return;
        }
        Optional<TideFrameSample> parsed = parser.parse(record.value());
        if (parsed.isEmpty()) {
            log.warn("C-10 忽略非法 IF-B-01 事件: partition={}, offset={}, key={}",
                    record.partition(), record.offset(), record.key());
            return;
        }
        boolean applied = aggregationService.accept(parsed.get());
        if (!applied && log.isDebugEnabled()) {
            log.debug("C-10 帧未计入历史统计（重复/时段外/A 不可用）: eventId={}, roomId={}",
                    parsed.get().eventId(), parsed.get().roomId());
        }
    }
}