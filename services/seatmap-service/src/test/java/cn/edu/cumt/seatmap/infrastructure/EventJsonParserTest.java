package cn.edu.cumt.seatmap.infrastructure;

import cn.edu.cumt.seatmap.domain.InvalidProjectionEventException;
import cn.edu.cumt.seatmap.domain.ProjectionEvent;
import cn.edu.cumt.seatmap.domain.ProjectionEvent.InvalidType;
import cn.edu.cumt.seatmap.domain.ProjectionEvent.LayoutChanged;
import cn.edu.cumt.seatmap.domain.ProjectionEvent.MonitorInvalid;
import cn.edu.cumt.seatmap.domain.ProjectionEvent.RestrictionChanged;
import cn.edu.cumt.seatmap.domain.ProjectionEvent.SeatFrame;
import cn.edu.cumt.seatmap.domain.ProjectionEvent.SeatState;
import cn.edu.cumt.seatmap.domain.ProjectionEvent.Source;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class EventJsonParserTest {
    private final EventJsonParser parser = new EventJsonParser();

    private static String example(String name) {
        try {
            return Files.readString(Path.of("../../contracts/asyncapi/examples/" + name + ".json"));
        } catch (IOException failure) {
            throw new IllegalStateException(failure);
        }
    }

    @Test
    void parsesFrozenExamples() {
        var frame = (SeatFrame) parser.parse(example("seat_state_published"));
        assertThat(frame.roomId()).isEqualTo("R001");
        assertThat(frame.layoutVersion()).isEqualTo(2);
        assertThat(frame.source()).isEqualTo(Source.SIMULATED);
        assertThat(frame.seats()).singleElement().satisfies(seat -> {
            assertThat(seat.posId()).isEqualTo("P1");
            assertThat(seat.state()).isEqualTo(SeatState.AVAILABLE);
            assertThat(seat.valid()).isTrue();
        });
        var invalid = (MonitorInvalid) parser.parse(example("monitor_invalid"));
        assertThat(invalid.type()).isEqualTo(InvalidType.STREAM_LOST);
        assertThat(invalid.cameraId()).isEqualTo("CAM1");
        var changed = (LayoutChanged) parser.parse(example("layout_changed"));
        assertThat(changed.roomId()).isEqualTo("R001");
        assertThat(changed.layoutVersion()).isEqualTo(2);
    }

    @Test
    void parsesRestrictionChangedFrozenExample() {
        var restriction = (RestrictionChanged) parser.parse(example("restriction_changed"));
        assertThat(restriction.eventType()).isEqualTo("restriction.changed");
        assertThat(restriction.sourceModule()).isEqualTo("E");
        assertThat(restriction.aggregateKey()).isEqualTo("R001:2:P1");
        assertThat(restriction.aggregateVersion()).isEqualTo(2);
        assertThat(restriction.roomId()).isEqualTo("R001");
        assertThat(restriction.posId()).isEqualTo("P1");
        assertThat(restriction.layoutVersion()).isEqualTo(2);
        assertThat(restriction.restricted()).isTrue();
        assertThat(restriction.reason()).isEqualTo("DAMAGED");
        assertThat(restriction.ticketNo()).isEqualTo("T001");
        assertThat(restriction.snapshotVersion()).isEqualTo(1);
        assertThat(restriction.verifiedAt()).isEqualTo(Instant.parse("2026-12-16T02:00:00Z"));
        assertThat(restriction.repairedAt()).isNull();
    }

    @Test
    void acceptsRestrictionRepairAndOptionalSiblingTimestamp() {
        String repaired = example("restriction_changed")
                .replace("\"restricted\": true", "\"restricted\": false")
                .replace("\"verifiedAt\":", "\"repairedAt\":");
        var repair = (RestrictionChanged) parser.parse(repaired);
        assertThat(repair.restricted()).isFalse();
        assertThat(repair.verifiedAt()).isNull();
        assertThat(repair.repairedAt()).isEqualTo(Instant.parse("2026-12-16T02:00:00Z"));

        String both = example("restriction_changed").replace("\"ticketNo\": \"T001\",",
                "\"repairedAt\": \"2026-12-16T10:00:01+08:00\", \"ticketNo\": \"T001\",");
        var pair = (RestrictionChanged) parser.parse(both);
        assertThat(pair.verifiedAt()).isNotNull();
        assertThat(pair.repairedAt()).isEqualTo(Instant.parse("2026-12-16T02:00:01Z"));

        String fractional = example("restriction_changed").replace(
                "\"verifiedAt\": \"2026-12-16T10:00:00+08:00\"",
                "\"verifiedAt\": \"2026-12-16T10:00:00.123456+08:00\"");
        assertThat(((RestrictionChanged) parser.parse(fractional)).verifiedAt().getNano())
                .isEqualTo(123_000_000);
    }

    @Test
    void rejectsInvalidRestrictionChangedPayloads() {
        String base = example("restriction_changed").replace("\r\n", "\n");
        assertThatThrownBy(() -> parser.parse(base.replace("\"sourceModule\": \"E\"",
                "\"sourceModule\": \"B\""))).isInstanceOf(InvalidProjectionEventException.class);
        assertThatThrownBy(() -> parser.parse(base.replace("\"ticketNo\": \"T001\",",
                "\"ticketNo\": \"T001\", \"extra\": 1,"))).isInstanceOf(InvalidProjectionEventException.class);
        assertThatThrownBy(() -> parser.parse(base.replace(
                "    \"verifiedAt\": \"2026-12-16T10:00:00+08:00\",\n", "")))
                .isInstanceOf(InvalidProjectionEventException.class);
        assertThatThrownBy(() -> parser.parse(base.replace(
                "    \"ticketNo\": \"T001\",\n", "")))
                .isInstanceOf(InvalidProjectionEventException.class);
        assertThatThrownBy(() -> parser.parse(base.replace(
                "\"verifiedAt\": \"2026-12-16T10:00:00+08:00\"", "\"verifiedAt\": null")))
                .isInstanceOf(InvalidProjectionEventException.class);
        String repaired = base.replace("\"restricted\": true", "\"restricted\": false")
                .replace("\"verifiedAt\":", "\"repairedAt\":");
        assertThatThrownBy(() -> parser.parse(repaired.replace(
                "    \"repairedAt\": \"2026-12-16T10:00:00+08:00\",\n", "")))
                .isInstanceOf(InvalidProjectionEventException.class);
        assertThatThrownBy(() -> parser.parse(base.replace("\"layoutVersion\": 2",
                "\"layoutVersion\": 0"))).isInstanceOf(InvalidProjectionEventException.class);
        assertThatThrownBy(() -> parser.parse(base.replace("\"layoutVersion\": 2",
                "\"layoutVersion\": 4294967296"))).isInstanceOf(InvalidProjectionEventException.class);
        assertThatThrownBy(() -> parser.parse(base.replace("\"snapshotVersion\": 1",
                "\"snapshotVersion\": 0"))).isInstanceOf(InvalidProjectionEventException.class);
        assertThatThrownBy(() -> parser.parse(base.replace("\"restricted\": true",
                "\"restricted\": \"true\""))).isInstanceOf(InvalidProjectionEventException.class);
    }

    @Test
    void rejectsBlankAndOversizedRestrictionIdentifiers() {
        String base = example("restriction_changed").replace("\r\n", "\n");
        assertThatThrownBy(() -> parser.parse(base.replace("\"roomId\": \"R001\"", "\"roomId\": \" \"")))
                .isInstanceOf(InvalidProjectionEventException.class);
        assertThatThrownBy(() -> parser.parse(base.replace("\"posId\": \"P1\"", "\"posId\": \"\\t\"")))
                .isInstanceOf(InvalidProjectionEventException.class);
        assertThatThrownBy(() -> parser.parse(base.replace("\"reason\": \"DAMAGED\"", "\"reason\": \"   \"")))
                .isInstanceOf(InvalidProjectionEventException.class);
        assertThatThrownBy(() -> parser.parse(base.replace("\"ticketNo\": \"T001\"", "\"ticketNo\": \" \"")))
                .isInstanceOf(InvalidProjectionEventException.class);
        assertThatThrownBy(() -> parser.parse(base.replace("\"R001\"", "\"" + "r".repeat(65) + "\"")))
                .isInstanceOf(InvalidProjectionEventException.class);
        assertThatThrownBy(() -> parser.parse(base.replace("\"P1\"", "\"" + "p".repeat(65) + "\"")))
                .isInstanceOf(InvalidProjectionEventException.class);
        assertThatThrownBy(() -> parser.parse(base.replace("\"DAMAGED\"", "\"" + "x".repeat(257) + "\"")))
                .isInstanceOf(InvalidProjectionEventException.class);
        assertThatThrownBy(() -> parser.parse(base.replace("\"T001\"", "\"" + "t".repeat(65) + "\"")))
                .isInstanceOf(InvalidProjectionEventException.class);
        String maxReason = base.replace("\"DAMAGED\"", "\"" + "x".repeat(256) + "\"");
        assertThat(((RestrictionChanged) parser.parse(maxReason)).reason()).hasSize(256);
    }

    @Test
    void acceptsRecoveryAndReplayPayloads() {
        String recovery = example("monitor_invalid").replace("\"occurredAt\": \"2026-12-16T10:00:00+08:00\"",
                "\"occurredAt\": \"2026-12-16T10:00:00+08:00\", \"recoveredAt\": \"2026-12-16T10:00:05+08:00\"");
        var invalid = (MonitorInvalid) parser.parse(recovery);
        assertThat(invalid.recoveredAt()).isNotNull();
        String replay = example("seat_state_published").replace("\"SIMULATED\"", "\"REPLAY\"");
        assertThat(((SeatFrame) parser.parse(replay)).source()).isEqualTo(Source.REPLAY);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"eventId\":\"550e8400-e29b-41d4-a716-000000000003\"}",
            "{\"eventId\":\"not-a-uuid\",\"eventType\":\"layout.changed\",\"schemaVersion\":1,\"sourceModule\":\"A\","
                    + "\"aggregateKey\":\"R\",\"aggregateVersion\":1,\"occurredAt\":\"2026-12-16T10:00:00+08:00\","
                    + "\"traceId\":\"a42f92b0-9d71-4bd4-82e4-8d3417340321\",\"payload\":{\"roomId\":\"R\",\"layoutVersion\":1}}",
            "{\"eventId\":\"550e8400-e29b-41d4-a716-000000000001\",\"eventType\":\"unknown\",\"schemaVersion\":1,"
                    + "\"sourceModule\":\"A\",\"aggregateKey\":\"R\",\"aggregateVersion\":1,"
                    + "\"occurredAt\":\"2026-12-16T10:00:00+08:00\","
                    + "\"traceId\":\"a42f92b0-9d71-4bd4-82e4-8d3417340321\",\"payload\":{}}",
            "{\"eventId\":\"550e8400-e29b-41d4-a716-000000000001\",\"eventType\":\"layout.changed\","
                    + "\"schemaVersion\":2,\"sourceModule\":\"A\",\"aggregateKey\":\"R\",\"aggregateVersion\":1,"
                    + "\"occurredAt\":\"2026-12-16T10:00:00+08:00\","
                    + "\"traceId\":\"a42f92b0-9d71-4bd4-82e4-8d3417340321\",\"payload\":{\"roomId\":\"R\","
                    + "\"layoutVersion\":1}}"
    })
    void rejectsMalformedEnvelope(String json) {
        assertThatThrownBy(() -> parser.parse(json)).isInstanceOf(InvalidProjectionEventException.class);
    }

    @Test
    void rejectsWrongSourceModuleAndExtraFields() {
        String wrongSource = example("layout_changed").replace("\"sourceModule\": \"A\"", "\"sourceModule\": \"B\"");
        assertThatThrownBy(() -> parser.parse(wrongSource))
                .isInstanceOf(InvalidProjectionEventException.class);
        String extraPayload = example("layout_changed").replace("\"layoutVersion\": 2",
                "\"layoutVersion\": 2, \"posId\": \"internal\"");
        assertThatThrownBy(() -> parser.parse(extraPayload))
                .isInstanceOf(InvalidProjectionEventException.class);
        String extraEnvelope = example("layout_changed").replace("\"payload\":",
                "\"debug\": true, \"payload\":");
        assertThatThrownBy(() -> parser.parse(extraEnvelope))
                .isInstanceOf(InvalidProjectionEventException.class);
    }

    @Test
    void rejectsInvalidFrameSemantics() {
        String base = example("seat_state_published");
        String unknownPositions = base.replace("\"P1\"", "\"P2\"");
        assertThat(parser.parse(unknownPositions)).isInstanceOf(SeatFrame.class);
        String invalidState = base.replace("\"valid\": true", "\"valid\": false");
        assertThatThrownBy(() -> parser.parse(invalidState))
                .isInstanceOf(InvalidProjectionEventException.class);
        String publishBeforeCapture = base.replace("\"publishTime\": \"2026-12-16T10:00:01+08:00\"",
                "\"publishTime\": \"2026-12-16T09:59:59+08:00\"");
        assertThatThrownBy(() -> parser.parse(publishBeforeCapture))
                .isInstanceOf(InvalidProjectionEventException.class);
        String localTime = base.replace("\"captureTime\": \"2026-12-16T10:00:00+08:00\"",
                "\"captureTime\": \"2026-12-16T10:00:00\"");
        assertThatThrownBy(() -> parser.parse(localTime))
                .isInstanceOf(InvalidProjectionEventException.class);
        String duplicate = base.replace("\"seats\": [", "\"seats\": [{\"posId\":\"P1\",\"state\":\"UNKNOWN\","
                + "\"valid\":false},");
        assertThatThrownBy(() -> parser.parse(duplicate))
                .isInstanceOf(InvalidProjectionEventException.class);
    }

    @Test
    void rejectsNullRecoveryAndInvalidType() {
        String nullRecovered = example("monitor_invalid").replace("\"occurredAt\": \"2026-12-16T10:00:00+08:00\"",
                "\"occurredAt\": \"2026-12-16T10:00:00+08:00\", \"recoveredAt\": null");
        assertThatThrownBy(() -> parser.parse(nullRecovered))
                .isInstanceOf(InvalidProjectionEventException.class);
        String badType = example("monitor_invalid").replace("\"STREAM_LOST\"", "\"RECOVERED\"");
        assertThatThrownBy(() -> parser.parse(badType))
                .isInstanceOf(InvalidProjectionEventException.class);
    }

    @Test
    void truncatesInstantsToDatabaseMillis() {
        ProjectionEvent event = parser.parse(example("seat_state_published").replace(
                "\"captureTime\": \"2026-12-16T10:00:00+08:00\"",
                "\"captureTime\": \"2026-12-16T10:00:00.123456+08:00\""));
        assertThat(((SeatFrame) event).captureTime().getNano()).isEqualTo(123_000_000);
    }

    @Test
    void rejectsWhitespaceOnlyIdentifiersAlignedWithDatabaseTrimChecks() {
        String spacedAggregateKey = example("seat_state_published").replace("\"aggregateKey\": \"R001:CAM1\"",
                "\"aggregateKey\": \" \"");
        assertThatThrownBy(() -> parser.parse(spacedAggregateKey))
                .isInstanceOf(InvalidProjectionEventException.class);
        String spacedCameraId = example("seat_state_published").replace("\"cameraId\": \"CAM1\"",
                "\"cameraId\": \"   \"");
        assertThatThrownBy(() -> parser.parse(spacedCameraId))
                .isInstanceOf(InvalidProjectionEventException.class);
        String spacedSessionId = example("seat_state_published").replace("\"sessionId\": \"1\"",
                "\"sessionId\": \"\\t\"");
        assertThatThrownBy(() -> parser.parse(spacedSessionId))
                .isInstanceOf(InvalidProjectionEventException.class);
        String spacedRoomId = example("seat_state_published").replace("\"roomId\": \"R001\"",
                "\"roomId\": \" \"");
        assertThatThrownBy(() -> parser.parse(spacedRoomId))
                .isInstanceOf(InvalidProjectionEventException.class);
        String spacedPosId = example("seat_state_published").replace("\"posId\": \"P1\"",
                "\"posId\": \" \"");
        assertThatThrownBy(() -> parser.parse(spacedPosId))
                .isInstanceOf(InvalidProjectionEventException.class);
    }

    @Test
    void rejectsMonitorInvalidTimelineInversions() {
        String lastValidAfterSignal = example("monitor_invalid").replace("\"lastValidCaptureTime\": null",
                "\"lastValidCaptureTime\": \"2026-12-16T10:00:01+08:00\"");
        assertThatThrownBy(() -> parser.parse(lastValidAfterSignal))
                .isInstanceOf(InvalidProjectionEventException.class);
        String lastValidAtSignal = example("monitor_invalid").replace("\"lastValidCaptureTime\": null",
                "\"lastValidCaptureTime\": \"2026-12-16T10:00:00+08:00\"");
        assertThat(((MonitorInvalid) parser.parse(lastValidAtSignal)).lastValidCaptureTime()).isNotNull();
        String recoveredBeforeSignal = example("monitor_invalid").replace(
                "\"occurredAt\": \"2026-12-16T10:00:00+08:00\"",
                "\"occurredAt\": \"2026-12-16T10:00:00+08:00\", \"recoveredAt\": \"2026-12-16T09:59:59+08:00\"");
        assertThatThrownBy(() -> parser.parse(recoveredBeforeSignal))
                .isInstanceOf(InvalidProjectionEventException.class);
    }
}
