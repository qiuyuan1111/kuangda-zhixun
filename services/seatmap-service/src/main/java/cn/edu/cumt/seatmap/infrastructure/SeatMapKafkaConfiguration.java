package cn.edu.cumt.seatmap.infrastructure;

import cn.edu.cumt.seatmap.domain.EventConflictException;
import cn.edu.cumt.seatmap.domain.InvalidProjectionEventException;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.TopicPartition;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.FixedBackOff;

import java.util.function.BiFunction;

/** 有限重试后将拒绝或耗尽重试的事件投递到 topics.csv 约定的 .dlt.<module> 主题。 */
@Configuration(proxyBeanMethods = false)
public class SeatMapKafkaConfiguration {
    static final long RETRY_INTERVAL_MILLIS = 500L;
    static final long MAX_RETRIES = 2L;
    static final String DLT_MODULE_PATTERN = "[a-z0-9-]{1,16}";

    @Bean
    @ConditionalOnProperty(name = "seatmap.kafka.error-handler-enabled", havingValue = "true", matchIfMissing = true)
    DefaultErrorHandler seatMapKafkaErrorHandler(KafkaTemplate<?, ?> kafkaTemplate,
                                                 @Value("${seatmap.kafka.dlt-module:d}") String module) {
        var recoverer = new DeadLetterPublishingRecoverer(kafkaTemplate, deadLetterDestination(module));
        var handler = new DefaultErrorHandler(recoverer, new FixedBackOff(RETRY_INTERVAL_MILLIS, MAX_RETRIES));
        handler.addNotRetryableExceptions(InvalidProjectionEventException.class, EventConflictException.class);
        return handler;
    }

    static BiFunction<ConsumerRecord<?, ?>, Exception, TopicPartition> deadLetterDestination(String module) {
        if (module == null || !module.matches(DLT_MODULE_PATTERN)) {
            throw new IllegalArgumentException("DLT 模块名无效");
        }
        return (record, failure) -> new TopicPartition(record.topic() + ".dlt." + module, record.partition());
    }
}
