package cn.edu.cumt.campus.search.infrastructure.kafka;

import cn.edu.cumt.campus.search.application.TideHistoryAggregationService;
import cn.edu.cumt.campus.search.domain.model.TideFrameSample;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SeatStateEventConsumerTest {

    private static final String VALID_EVENT = """
            {
              "eventId": "550e8400-e29b-41d4-a716-000000000003",
              "eventType": "seat.state.published",
              "schemaVersion": 1,
              "sourceModule": "B",
              "aggregateKey": "B2-B204:CAM1",
              "aggregateVersion": 2,
              "occurredAt": "2026-12-26T10:00:02+08:00",
              "traceId": "a42f92b0-9d71-4bd4-82e4-8d3417340321",
              "payload": {
                "roomId": "B2-B204",
                "layoutVersion": 2,
                "cameraId": "CAM1",
                "sessionId": "11",
                "captureTime": "2026-12-26T10:00:00+08:00",
                "publishTime": "2026-12-26T10:00:01+08:00",
                "source": "LIVE",
                "modelVersion": "cpu-v1",
                "seats": [{"posId": "P1", "state": "AVAILABLE", "valid": true}]
              }
            }
            """;

    @Test
    void validRecordIsParsedAndSentToAggregation() {
        TideHistoryAggregationService aggregation = mock(TideHistoryAggregationService.class);
        when(aggregation.accept(any())).thenReturn(true);
        SeatStateEventConsumer consumer = new SeatStateEventConsumer(
                new SeatStatePublishedParser(new ObjectMapper()), aggregation);

        consumer.onMessage(new ConsumerRecord<>(
                SeatStateEventConsumer.TOPIC, 0, 7L, "B2-B204", VALID_EVENT));

        ArgumentCaptor<TideFrameSample> captor = ArgumentCaptor.forClass(TideFrameSample.class);
        verify(aggregation).accept(captor.capture());
        assertEquals("B2-B204", captor.getValue().roomId());
        assertEquals(1, captor.getValue().recommendableFree());
    }

    @Test
    void invalidEventIsIgnoredWithoutCallingAggregation() {
        TideHistoryAggregationService aggregation = mock(TideHistoryAggregationService.class);
        SeatStateEventConsumer consumer = new SeatStateEventConsumer(
                new SeatStatePublishedParser(new ObjectMapper()), aggregation);

        consumer.onMessage(new ConsumerRecord<>(
                SeatStateEventConsumer.TOPIC, 0, 8L, "bad", "{\"eventType\":\"seat.state.published\"}"));
        consumer.onMessage(null);

        verify(aggregation, never()).accept(any());
    }
}