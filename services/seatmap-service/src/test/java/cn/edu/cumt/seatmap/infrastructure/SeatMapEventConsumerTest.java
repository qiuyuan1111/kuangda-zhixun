package cn.edu.cumt.seatmap.infrastructure;

import cn.edu.cumt.seatmap.application.ProjectionSyncService;
import cn.edu.cumt.seatmap.application.ProjectionSyncService.Outcome;
import cn.edu.cumt.seatmap.domain.EventConflictException;
import cn.edu.cumt.seatmap.domain.InvalidProjectionEventException;
import cn.edu.cumt.seatmap.domain.ProjectionEvent.LayoutChanged;
import cn.edu.cumt.seatmap.domain.ProjectionEvent.RestrictionChanged;
import cn.edu.cumt.seatmap.domain.ProjectionEvent.SeatFrame;
import cn.edu.cumt.seatmap.domain.RetryableProjectionException;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class SeatMapEventConsumerTest {
    private static final String SEAT_TOPIC = "campus.seat.state.published.v1";
    private static final String INVALID_TOPIC = "campus.monitor.invalid.v1";
    private static final String LAYOUT_TOPIC = "campus.layout.changed.v1";
    private static final String RESTRICTION_TOPIC = "campus.restriction.changed.v1";

    private final ProjectionSyncService sync = mock(ProjectionSyncService.class);
    private final SeatMapEventConsumer consumer = new SeatMapEventConsumer(new EventJsonParser(), sync);

    private static String example(String name) {
        try {
            return Files.readString(Path.of("../../contracts/asyncapi/examples/" + name + ".json"));
        } catch (IOException failure) {
            throw new IllegalStateException(failure);
        }
    }

    private static ConsumerRecord<String, String> record(String topic, String value) {
        return new ConsumerRecord<>(topic, 2, 17L, "room-key", value);
    }

    @Test
    void acknowledgedOutcomesAreNotRetried() {
        when(sync.handle(any())).thenReturn(Outcome.APPLIED, Outcome.DUPLICATE, Outcome.LATE,
                Outcome.VERSION_MISMATCH);
        assertThatCode(() -> consumer.onSeatState(record(SEAT_TOPIC, example("seat_state_published"))))
                .doesNotThrowAnyException();
        assertThatCode(() -> consumer.onSeatState(record(SEAT_TOPIC, example("seat_state_published"))))
                .doesNotThrowAnyException();
        assertThatCode(() -> consumer.onSeatState(record(SEAT_TOPIC, example("seat_state_published"))))
                .doesNotThrowAnyException();
        assertThatCode(() -> consumer.onSeatState(record(SEAT_TOPIC, example("seat_state_published"))))
                .doesNotThrowAnyException();
        verify(sync, org.mockito.Mockito.times(4)).handle(any(SeatFrame.class));
    }

    @ParameterizedTest
    @EnumSource(value = Outcome.class, names = {"DEPENDENCY_UNAVAILABLE", "LAYOUT_MISSING", "LAYOUT_NOT_READY"})
    void transientOutcomesAreRethrownForRetry(Outcome outcome) {
        when(sync.handle(any())).thenReturn(outcome);
        assertThatThrownBy(() -> consumer.onSeatState(record(SEAT_TOPIC, example("seat_state_published"))))
                .isInstanceOf(RetryableProjectionException.class);
        assertThatThrownBy(() -> consumer.onMonitorInvalid(record(INVALID_TOPIC, example("monitor_invalid"))))
                .isInstanceOf(RetryableProjectionException.class);
        assertThatThrownBy(() -> consumer.onLayoutChanged(record(LAYOUT_TOPIC, example("layout_changed"))))
                .isInstanceOf(RetryableProjectionException.class);
        assertThatThrownBy(() -> consumer.onRestrictionChanged(
                record(RESTRICTION_TOPIC, example("restriction_changed"))))
                .isInstanceOf(RetryableProjectionException.class);
    }

    @Test
    void layoutVersionMismatchIsRetriedButStaleFramesAreAcknowledged() {
        when(sync.handle(any())).thenReturn(Outcome.VERSION_MISMATCH);
        assertThatThrownBy(() -> consumer.onLayoutChanged(record(LAYOUT_TOPIC, example("layout_changed"))))
                .isInstanceOf(RetryableProjectionException.class);
        assertThatThrownBy(() -> consumer.onRestrictionChanged(
                record(RESTRICTION_TOPIC, example("restriction_changed"))))
                .isInstanceOf(RetryableProjectionException.class);
        assertThatCode(() -> consumer.onSeatState(record(SEAT_TOPIC, example("seat_state_published"))))
                .doesNotThrowAnyException();
        verify(sync).handle(any(LayoutChanged.class));
        verify(sync).handle(any(RestrictionChanged.class));
        verify(sync).handle(any(SeatFrame.class));
    }

    @Test
    void staleLayoutChangedIsAcknowledgedWithoutRetryOrDeadLetter() {
        when(sync.handle(any())).thenReturn(Outcome.STALE);
        assertThatCode(() -> consumer.onLayoutChanged(record(LAYOUT_TOPIC, example("layout_changed"))))
                .doesNotThrowAnyException();
        verify(sync).handle(any(LayoutChanged.class));
    }

    @Test
    void restrictionOutcomesAreAcknowledgedWithoutRetry() {
        when(sync.handle(any())).thenReturn(Outcome.APPLIED, Outcome.DUPLICATE, Outcome.LATE, Outcome.STALE);
        for (int i = 0; i < 4; i++) {
            assertThatCode(() -> consumer.onRestrictionChanged(
                    record(RESTRICTION_TOPIC, example("restriction_changed"))))
                    .doesNotThrowAnyException();
        }
        verify(sync, org.mockito.Mockito.times(4)).handle(any(RestrictionChanged.class));
    }

    @Test
    void malformedRestrictionPayloadNeverReachesSync() {
        assertThatThrownBy(() -> consumer.onRestrictionChanged(record(RESTRICTION_TOPIC, "{}")))
                .isInstanceOf(InvalidProjectionEventException.class);
        verifyNoInteractions(sync);
    }

    @Test
    void replayFramesAreRejectedWithoutRetry() {
        String replay = example("seat_state_published").replace("\"SIMULATED\"", "\"REPLAY\"");
        when(sync.handle(any())).thenReturn(Outcome.UNSUPPORTED_SOURCE);
        assertThatThrownBy(() -> consumer.onSeatState(record(SEAT_TOPIC, replay)))
                .isInstanceOf(InvalidProjectionEventException.class)
                .hasMessage("实时投影不接受 REPLAY 来源");
    }

    @Test
    void replayFrameIsRejectedBeforeRealtimeStoreAndCaches() {
        var store = mock(ProjectionSyncService.Store.class);
        var layouts = mock(ProjectionSyncService.LayoutSource.class);
        var caches = mock(ProjectionSyncService.CacheInvalidator.class);
        var realConsumer = new SeatMapEventConsumer(new EventJsonParser(),
                new ProjectionSyncService(layouts, store, caches));
        String replay = example("seat_state_published").replace("\"SIMULATED\"", "\"REPLAY\"");
        assertThatThrownBy(() -> realConsumer.onSeatState(record(SEAT_TOPIC, replay)))
                .isInstanceOf(InvalidProjectionEventException.class)
                .hasMessage("实时投影不接受 REPLAY 来源");
        verifyNoInteractions(store, layouts, caches);
    }

    @Test
    void malformedPayloadNeverReachesSync() {
        assertThatThrownBy(() -> consumer.onSeatState(record(SEAT_TOPIC, "{\"eventId\":\"bad\"}")))
                .isInstanceOf(InvalidProjectionEventException.class);
        verifyNoInteractions(sync);
    }

    @Test
    void conflictsAndUnexpectedFailuresPropagate() {
        var conflict = new EventConflictException("duplicate conflict");
        org.mockito.Mockito.doThrow(conflict).when(sync).handle(any());
        assertThatThrownBy(() -> consumer.onSeatState(record(SEAT_TOPIC, example("seat_state_published"))))
                .isSameAs(conflict);

        var failure = new IllegalStateException("database down");
        org.mockito.Mockito.doThrow(failure).when(sync).handle(any());
        assertThatThrownBy(() -> consumer.onSeatState(record(SEAT_TOPIC, example("seat_state_published"))))
                .isSameAs(failure);
    }
}
