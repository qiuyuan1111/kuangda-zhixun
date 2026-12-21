package cn.edu.cumt.seatmap.infrastructure;

import cn.edu.cumt.seatmap.application.DetailPage.DisplayState;
import cn.edu.cumt.seatmap.application.FeedbackContextService.PageBinding;
import cn.edu.cumt.seatmap.application.DetailPage.Source;
import cn.edu.cumt.seatmap.application.PageSnapshot;
import cn.edu.cumt.seatmap.application.PageSnapshot.SeatState;
import cn.edu.cumt.seatmap.application.SeatMapQuery.Caller;
import cn.edu.cumt.seatmap.application.SeatStreamService;
import cn.edu.cumt.seatmap.domain.RoomEligibility;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.redis.core.RedisOperations;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RedisPageMappingsTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Caller STUDENT = new Caller("STUDENT", "student", "session-one", true);
    private static final RoomEligibility ELIGIBLE = new RoomEligibility("R1", LocalDate.parse("2026-12-16"), "S3",
            "3-4", "AVAILABLE", null, "N1", "RULE", OffsetDateTime.parse("2026-12-16T02:00:00Z"),
            OffsetDateTime.parse("2026-12-16T04:00:00Z"));
    private static final Instant CAPTURE = Instant.parse("2026-12-16T02:10:00Z");
    private static final String KEY = "seatmap:page:pg-1";

    @SuppressWarnings("unchecked")
    private RedisOperations<String, String> redis = mock(RedisOperations.class);
    @SuppressWarnings("unchecked")
    private ValueOperations<String, String> values = mock(ValueOperations.class);
    private RedisPageMappings pages;

    @BeforeEach
    void setUp() {
        when(redis.opsForValue()).thenReturn(values);
        pages = new RedisPageMappings(redis, Duration.ofMinutes(10));
    }

    private static PageSnapshot snapshot() {
        return new PageSnapshot(Source.LIVE, CAPTURE.atOffset(ZoneOffset.UTC), null,
                Map.of("k_a", new SeatState(DisplayState.FREE, false)));
    }

    private String savedPayload() {
        when(values.setIfAbsent(eq(KEY), anyString(), org.mockito.ArgumentMatchers.any(Duration.class)))
                .thenReturn(Boolean.TRUE);
        assertThat(pages.save("pg-1", STUDENT, ELIGIBLE, 2, Map.of("k_a", "pos-a"), snapshot(),
                Duration.ofMinutes(2))).isTrue();
        var payload = ArgumentCaptor.forClass(String.class);
        verify(values).setIfAbsent(eq(KEY), payload.capture(),
                org.mockito.ArgumentMatchers.any(Duration.class));
        return payload.getValue();
    }

    @Test
    void saveWritesWholePageOnceWithSnapshotAndBoundedTtl() throws Exception {
        when(values.setIfAbsent(eq(KEY), anyString(), org.mockito.ArgumentMatchers.any(Duration.class)))
                .thenReturn(Boolean.TRUE, Boolean.FALSE, null);
        assertThat(pages.save("pg-1", STUDENT, ELIGIBLE, 2, Map.of("k_a", "pos-a"), snapshot(),
                Duration.ofMinutes(2))).isTrue();
        assertThat(pages.save("pg-1", STUDENT, ELIGIBLE, 2, Map.of("k_a", "pos-a"), snapshot(),
                Duration.ofHours(1))).isFalse();
        assertThat(pages.save("pg-1", STUDENT, ELIGIBLE, 2, Map.of("k_a", "pos-a"), snapshot(),
                Duration.ofHours(1))).isFalse();

        var payloads = ArgumentCaptor.forClass(String.class);
        var durations = ArgumentCaptor.forClass(Duration.class);
        verify(values, times(3)).setIfAbsent(eq(KEY), payloads.capture(), durations.capture());
        assertThat(durations.getAllValues()).containsExactly(
                Duration.ofMinutes(2), Duration.ofMinutes(10), Duration.ofMinutes(10));
        JsonNode json = JSON.readTree(payloads.getAllValues().getFirst());
        assertThat(json.path("scope").path("operator").textValue()).isEqualTo("student");
        assertThat(json.path("scope").path("session").textValue()).isEqualTo("session-one");
        assertThat(json.path("scope").path("roomId").textValue()).isEqualTo("R1");
        assertThat(json.path("scope").path("date").textValue()).isEqualTo("2026-12-16");
        assertThat(json.path("scope").path("slot").textValue()).isEqualTo("S3");
        assertThat(json.path("scope").path("notice").textValue()).isEqualTo("N1");
        assertThat(json.path("scope").path("rule").textValue()).isEqualTo("RULE");
        assertThat(json.path("scope").path("version").longValue()).isEqualTo(2L);
        assertThat(json.path("positions").path("k_a").textValue()).isEqualTo("pos-a");
        JsonNode snapshot = json.path("snapshot");
        assertThat(snapshot.path("source").textValue()).isEqualTo("LIVE");
        assertThat(snapshot.path("latestCaptureTime").textValue()).isEqualTo("2026-12-16T02:10:00Z");
        assertThat(snapshot.path("invalid").isNull()).isTrue();
        assertThat(snapshot.path("seats").path("k_a").path("displayState").textValue()).isEqualTo("FREE");
        assertThat(snapshot.path("seats").path("k_a").path("restricted").booleanValue()).isFalse();

        assertThatThrownBy(() -> pages.save("pg-1", STUDENT, ELIGIBLE, 2, Map.of("k_a", "pos-a"), null,
                Duration.ofMinutes(1))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new RedisPageMappings(redis, Duration.ZERO))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void findStreamReturnsOwnerMappingAndRejectsForeignMissingOrMalformedPages() {
        String payload = savedPayload();
        when(values.get(KEY)).thenReturn(payload);
        var found = pages.findStream(STUDENT, "R1", "pg-1");
        assertThat(found).isInstanceOf(SeatStreamService.Found.class);
        SeatStreamService.StreamPage page = ((SeatStreamService.Found) found).page();
        assertThat(page.date()).isEqualTo(LocalDate.parse("2026-12-16"));
        assertThat(page.slot()).isEqualTo("S3");
        assertThat(page.noticeVersion()).isEqualTo("N1");
        assertThat(page.ruleVersion()).isEqualTo("RULE");
        assertThat(page.layoutVersion()).isEqualTo(2L);
        assertThat(page.positions()).containsExactly(Map.entry("k_a", "pos-a"));
        assertThat(page.snapshot().source()).isEqualTo(Source.LIVE);
        assertThat(page.snapshot().latestCaptureTime().toInstant()).isEqualTo(CAPTURE);
        assertThat(page.snapshot().invalid()).isNull();
        assertThat(page.snapshot().seats().get("k_a").displayState()).isEqualTo(DisplayState.FREE);
        assertThat(page.snapshot().seats().get("k_a").restricted()).isFalse();

        assertThat(pages.findStream(new Caller("STUDENT", "other", "session-one", true), "R1", "pg-1"))
                .isEqualTo(new SeatStreamService.Foreign());
        assertThat(pages.findStream(new Caller("STUDENT", "student", "other-session", true), "R1", "pg-1"))
                .isEqualTo(new SeatStreamService.Foreign());
        assertThat(pages.findStream(STUDENT, "R2", "pg-1")).isEqualTo(new SeatStreamService.Foreign());

        assertThat(pages.findStream(null, "R1", "pg-1")).isEqualTo(new SeatStreamService.Missing());
        assertThat(pages.findStream(new Caller("STUDENT", null, "session-one", true), "R1", "pg-1"))
                .isEqualTo(new SeatStreamService.Missing());
        assertThat(pages.findStream(new Caller("STUDENT", "student", null, true), "R1", "pg-1"))
                .isEqualTo(new SeatStreamService.Missing());
        assertThat(pages.findStream(STUDENT, " ", "pg-1")).isEqualTo(new SeatStreamService.Missing());
        assertThat(pages.findStream(STUDENT, "R1", "")).isEqualTo(new SeatStreamService.Missing());

        when(values.get("seatmap:page:pg-missing")).thenReturn(null);
        assertThat(pages.findStream(STUDENT, "R1", "pg-missing")).isEqualTo(new SeatStreamService.Missing());

        when(values.get("seatmap:page:pg-bad")).thenReturn("not-json");
        assertThat(pages.findStream(STUDENT, "R1", "pg-bad")).isEqualTo(new SeatStreamService.Missing());

        when(values.get("seatmap:page:pg-legacy")).thenReturn("""
                {"scope":{"operator":"student","session":"session-one","roomId":"R1","date":"2026-12-16","slot":"S3","notice":"N1","rule":"RULE","version":2},"positions":{"k_a":"pos-a"}}
                """);
        assertThat(pages.findStream(STUDENT, "R1", "pg-legacy")).isEqualTo(new SeatStreamService.Missing());

        when(values.get("seatmap:page:pg-bad-date")).thenReturn("""
                {"scope":{"operator":"student","session":"session-one","roomId":"R1","date":"bad","slot":"S3","notice":"N1","rule":"RULE","version":2},"positions":{"k_a":"pos-a"},"snapshot":{"source":null,"latestCaptureTime":null,"invalid":null,"seats":{"k_a":{"displayState":"FREE","restricted":false}}}}
                """);
        assertThat(pages.findStream(STUDENT, "R1", "pg-bad-date")).isEqualTo(new SeatStreamService.Missing());

        when(values.get("seatmap:page:pg-empty-seats")).thenReturn("""
                {"scope":{"operator":"student","session":"session-one","roomId":"R1","date":"2026-12-16","slot":"S3","notice":"N1","rule":"RULE","version":2},"positions":{"k_a":"pos-a"},"snapshot":{"source":null,"latestCaptureTime":null,"invalid":null,"seats":{}}}
                """);
        assertThat(pages.findStream(STUDENT, "R1", "pg-empty-seats")).isEqualTo(new SeatStreamService.Missing());

        when(values.get("seatmap:page:pg-duplicate")).thenReturn("{\"scope\":null,\"scope\":null}");
        assertThat(pages.findStream(STUDENT, "R1", "pg-duplicate")).isEqualTo(new SeatStreamService.Missing());
    }

    @Test
    void resolveRequiresCurrentScopeAndRoleAndKeepsInternalPositionPrivate() {
        String payload = savedPayload();
        when(values.get(KEY)).thenReturn(payload);
        assertThat(pages.resolve(STUDENT, ELIGIBLE, 2, "pg-1", "k_a")).contains("pos-a");
        assertThat(pages.resolve(STUDENT, ELIGIBLE, 2, "pg-1", "k_missing")).isEmpty();
        assertThat(pages.resolve(STUDENT, ELIGIBLE, 3, "pg-1", "k_a")).isEmpty();
        assertThat(pages.resolve(new Caller("ADMIN", "student", "session-one", true), ELIGIBLE, 2, "pg-1", "k_a"))
                .isEmpty();
        assertThat(pages.resolve(new Caller("STUDENT", "student", "session-one", false), ELIGIBLE, 2, "pg-1", "k_a"))
                .isEmpty();
        assertThat(pages.resolve(new Caller("STUDENT", "other", "session-one", true), ELIGIBLE, 2, "pg-1", "k_a"))
                .isEmpty();
        var changedNotice = new RoomEligibility("R1", LocalDate.parse("2026-12-16"), "S3", "3-4", "AVAILABLE",
                null, "N2", "RULE", OffsetDateTime.parse("2026-12-16T02:00:00Z"),
                OffsetDateTime.parse("2026-12-16T04:00:00Z"));
        assertThat(pages.resolve(STUDENT, changedNotice, 2, "pg-1", "k_a")).isEmpty();
        assertThat(pages.resolve(STUDENT, ELIGIBLE, 2, "pg-unknown", "k_a")).isEmpty();
        when(values.get("seatmap:page:pg-bad")).thenReturn("{");
        assertThat(pages.resolve(STUDENT, ELIGIBLE, 2, "pg-bad", "k_a")).isEmpty();
    }
    @Test
    void bindsCurrentStudentSeatFromSavedSnapshotPage() {
        String payload = savedPayload();
        when(values.get(KEY)).thenReturn(payload);
        Optional<PageBinding> bound = pages.bind(STUDENT, "R1", "pg-1", "k_a", 2L);
        assertThat(bound).contains(new PageBinding(LocalDate.parse("2026-12-16"), "S3", "N1", "RULE",
                2L, "pos-a"));
        assertThat(pages.bind(STUDENT, "R1", "pg-1", "k_missing", 2L)).isEmpty();
        assertThat(pages.bind(STUDENT, "R1", "pg-1", "k_a", 1L)).isEmpty();
        assertThat(pages.bind(STUDENT, "R2", "pg-1", "k_a", 2L)).isEmpty();
        assertThat(pages.bind(new Caller("STUDENT", "other", "session-one", true), "R1", "pg-1",
                "k_a", 2L)).isEmpty();
        assertThat(pages.bind(new Caller("STUDENT", "student", "other-session", true), "R1", "pg-1",
                "k_a", 2L)).isEmpty();
        assertThat(pages.bind(new Caller("STUDENT", "student", "session-one", false), "R1", "pg-1",
                "k_a", 2L)).isEmpty();
        assertThat(pages.bind(new Caller("MONITOR_ADMIN", "student", "session-one", true), "R1", "pg-1",
                "k_a", 2L)).isEmpty();
        assertThat(pages.resolve(STUDENT, ELIGIBLE, 2L, "pg-1", "k_a")).contains("pos-a");
    }

}
