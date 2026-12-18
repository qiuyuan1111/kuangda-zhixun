package cn.edu.cumt.seatmap.application;

import cn.edu.cumt.seatmap.application.DetailPage.DisplayState;
import cn.edu.cumt.seatmap.application.DetailPage.InvalidInfo;
import cn.edu.cumt.seatmap.application.DetailPage.InvalidType;
import cn.edu.cumt.seatmap.application.DetailPage.Source;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.Test;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class StreamEventTest {
    private static final ObjectMapper JSON = JsonMapper.builder()
            .addModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
            .build();

    @Test
    void stateSerializesOnlyFrozenFieldsAndNormalizesTimeToUtc() throws Exception {
        OffsetDateTime beijing = OffsetDateTime.parse("2026-12-16T08:30:30+08:00");
        var event = new StreamEvent.State(2, Source.SIMULATED, beijing,
                List.of(new StreamEvent.SeatState("k_a", DisplayState.OCCUPIED)));
        JsonNode json = JSON.readTree(JSON.writeValueAsString(event));
        assertThat(json.size()).isEqualTo(4);
        assertThat(json.path("layoutVersion").intValue()).isEqualTo(2);
        assertThat(json.path("source").textValue()).isEqualTo("SIMULATED");
        assertThat(json.path("latestCaptureTime").textValue()).isEqualTo("2026-12-16T00:30:30Z");
        assertThat(json.path("seats").size()).isOne();
        assertThat(json.path("seats").get(0).size()).isEqualTo(2);
        assertThat(json.path("seats").get(0).path("seatKey").textValue()).isEqualTo("k_a");
        assertThat(json.path("seats").get(0).path("displayState").textValue()).isEqualTo("OCCUPIED");

        var timeOnly = new StreamEvent.State(2, Source.LIVE, beijing, List.of());
        JsonNode empty = JSON.readTree(JSON.writeValueAsString(timeOnly));
        assertThat(empty.path("seats").isArray()).isTrue();
        assertThat(empty.path("seats")).isEmpty();
    }

    @Test
    void invalidRestrictionClosedAndLayoutUseExactFields() throws Exception {
        var invalid = new StreamEvent.Invalid(2,
                new InvalidInfo(InvalidType.STREAM_LOST, OffsetDateTime.parse("2026-12-16T08:31:00+08:00")),
                List.of("k_b", "k_a"));
        JsonNode invalidJson = JSON.readTree(JSON.writeValueAsString(invalid));
        assertThat(invalidJson.size()).isEqualTo(3);
        assertThat(invalidJson.path("invalid").size()).isEqualTo(2);
        assertThat(invalidJson.path("invalid").path("type").textValue()).isEqualTo("STREAM_LOST");
        assertThat(invalidJson.path("invalid").path("since").textValue()).isEqualTo("2026-12-16T00:31:00Z");
        assertThat(invalidJson.path("seatKeys").size()).isEqualTo(2);

        JsonNode restricted = JSON.readTree(JSON.writeValueAsString(new StreamEvent.Restriction(2, "k_a", true)));
        assertThat(restricted.size()).isEqualTo(3);
        assertThat(restricted.path("restricted").booleanValue()).isTrue();
        JsonNode relaxed = JSON.readTree(JSON.writeValueAsString(new StreamEvent.Restriction(2, "k_a", false)));
        assertThat(relaxed.path("restricted").booleanValue()).isFalse();
        JsonNode pending = JSON.readTree(JSON.writeValueAsString(new StreamEvent.Restriction(2, "k_a", null)));
        assertThat(pending.size()).isEqualTo(2);
        assertThat(pending.has("restricted")).isFalse();

        var closed = new StreamEvent.Closed(StreamEvent.Closed.UNAVAILABLE_CODE, "教室当前不可用");
        JsonNode closedJson = JSON.readTree(JSON.writeValueAsString(closed));
        assertThat(closedJson.size()).isEqualTo(2);
        assertThat(closedJson.path("code").intValue()).isEqualTo(40302);
        assertThat(closedJson.path("message").textValue()).isEqualTo("教室当前不可用");

        JsonNode layoutJson = JSON.readTree(JSON.writeValueAsString(new StreamEvent.Layout(3)));
        assertThat(layoutJson.size()).isOne();
        assertThat(layoutJson.path("layoutVersion").intValue()).isEqualTo(3);
    }

    @Test
    void rejectsInvalidEventPayloads() {
        assertThatThrownBy(() -> new StreamEvent.State(0, Source.LIVE, OffsetDateTime.now(), List.of()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new StreamEvent.State(0x1_0000_0000L, Source.LIVE, OffsetDateTime.now(), List.of()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new StreamEvent.State(2, null, OffsetDateTime.now(), List.of()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new StreamEvent.State(2, Source.LIVE, null, List.of()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new StreamEvent.State(2, Source.LIVE, OffsetDateTime.now(),
                List.of(new StreamEvent.SeatState("k_a", DisplayState.FREE),
                        new StreamEvent.SeatState("k_a", DisplayState.OCCUPIED))))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new StreamEvent.SeatState(" ", DisplayState.FREE))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new StreamEvent.Invalid(2,
                new InvalidInfo(InvalidType.PAUSED, OffsetDateTime.now()), List.of()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new StreamEvent.Invalid(2,
                new InvalidInfo(InvalidType.PAUSED, OffsetDateTime.now()), List.of("k_a", "k_a")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new StreamEvent.Restriction(2, "", false))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new StreamEvent.Closed(40301, "x"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new StreamEvent.Closed(40302, " "))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new StreamEvent.Layout(0))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void pageSnapshotValidatesAndCopiesSeats() {
        var source = new HashMap<String, PageSnapshot.SeatState>();
        source.put("k_a", new PageSnapshot.SeatState(DisplayState.FREE, false));
        var snapshot = new PageSnapshot(Source.SIMULATED,
                OffsetDateTime.parse("2026-12-16T08:30:30+08:00"), null, source);
        source.put("k_b", new PageSnapshot.SeatState(DisplayState.OCCUPIED, true));
        assertThat(snapshot.seats()).containsOnlyKeys("k_a");
        assertThat(snapshot.latestCaptureTime().getOffset()).isEqualTo(ZoneOffset.UTC);
        assertThat(snapshot.latestCaptureTime().toString()).isEqualTo("2026-12-16T00:30:30Z");

        assertThatThrownBy(() -> new PageSnapshot(Source.SIMULATED, null, null,
                Map.of("k_a", new PageSnapshot.SeatState(DisplayState.FREE, null))))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new PageSnapshot(null, OffsetDateTime.now(), null,
                Map.of("k_a", new PageSnapshot.SeatState(DisplayState.FREE, null))))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new PageSnapshot(null, null, null, Map.of()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new PageSnapshot(null, null, null, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new PageSnapshot(null, null, null,
                Map.of(" ", new PageSnapshot.SeatState(DisplayState.FREE, null))))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new PageSnapshot.SeatState(null, true))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(new ArrayList<>(snapshot.seats().keySet())).containsExactly("k_a");
    }
}
