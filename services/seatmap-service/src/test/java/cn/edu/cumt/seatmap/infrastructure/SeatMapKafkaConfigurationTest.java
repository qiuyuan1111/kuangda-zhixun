package cn.edu.cumt.seatmap.infrastructure;

import cn.edu.cumt.seatmap.domain.InvalidProjectionEventException;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.TopicPartition;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.listener.MessageListenerContainer;

import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SeatMapKafkaConfigurationTest {
    private static final String[] TOPICS = {
            "campus.seat.state.published.v1",
            "campus.monitor.invalid.v1",
            "campus.layout.changed.v1",
            "campus.restriction.changed.v1"
    };

    @Test
    void deadLetterDestinationAppendsModuleAndKeepsPartition() {
        var record = new ConsumerRecord<>("campus.seat.state.published.v1", 3, 9L, "key", "{}");
        var destination = SeatMapKafkaConfiguration.deadLetterDestination("d");
        assertThat(destination.apply(record, new IllegalStateException("exhausted")))
                .isEqualTo(new TopicPartition("campus.seat.state.published.v1.dlt.d", 3));
        for (String topic : TOPICS) {
            var next = new ConsumerRecord<>(topic, 1, 2L, "key", "{}");
            assertThat(destination.apply(next, new IllegalStateException("exhausted")).topic())
                    .isEqualTo(topic + ".dlt.d");
        }
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"D", "d/e", "module_too_long_name", "d d", "."})
    void rejectsInvalidModuleNames(String module) {
        assertThatThrownBy(() -> SeatMapKafkaConfiguration.deadLetterDestination(module))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void errorHandlerUsesFiniteRetryAndDeadLetterRecoverer() {
        @SuppressWarnings("unchecked")
        KafkaTemplate<Object, Object> template = mock(KafkaTemplate.class);
        var configuration = new SeatMapKafkaConfiguration();
        DefaultErrorHandler handler = configuration.seatMapKafkaErrorHandler(template, "d");
        assertThat(handler).isNotNull();
        assertThat(SeatMapKafkaConfiguration.MAX_RETRIES).isEqualTo(2L);
        assertThat(SeatMapKafkaConfiguration.RETRY_INTERVAL_MILLIS).isEqualTo(500L);
    }

    @Test
    @SuppressWarnings({"unchecked", "rawtypes"})
    void rejectedReplayFrameIsNotRetriedAndRecoveredToDlt() {
        KafkaTemplate<Object, Object> template = mock(KafkaTemplate.class);
        when(template.send(any(ProducerRecord.class))).thenReturn(CompletableFuture.completedFuture(null));
        DefaultErrorHandler handler = new SeatMapKafkaConfiguration().seatMapKafkaErrorHandler(template, "d");
        var record = new ConsumerRecord<>("campus.seat.state.published.v1", 2, 17L, "room-key", "{}");
        handler.handleOne(new InvalidProjectionEventException("实时投影不接受 REPLAY 来源"), record,
                mock(Consumer.class), mock(MessageListenerContainer.class));
        ArgumentCaptor<ProducerRecord> sent = ArgumentCaptor.forClass(ProducerRecord.class);
        verify(template).send(sent.capture());
        assertThat(sent.getValue().topic()).isEqualTo("campus.seat.state.published.v1.dlt.d");
    }
}
