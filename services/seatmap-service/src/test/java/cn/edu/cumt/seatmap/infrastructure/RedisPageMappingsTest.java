package cn.edu.cumt.seatmap.infrastructure;

import cn.edu.cumt.seatmap.application.FeedbackContextService.PageBinding;
import cn.edu.cumt.seatmap.application.SeatMapQuery.Caller;
import cn.edu.cumt.seatmap.domain.RoomEligibility;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.RedisOperations;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Duration;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class RedisPageMappingsTest {
    private static final Caller STUDENT = new Caller("STUDENT", "stu-001", "session-a", true);
    private static final RoomEligibility ELIGIBLE = new RoomEligibility("B2-B203",
            LocalDate.parse("2026-12-16"), "S3", "S3-S4", "AVAILABLE", null, "NTC-1", "RULE-1",
            OffsetDateTime.parse("2026-12-16T08:00:00+08:00"),
            OffsetDateTime.parse("2026-12-16T12:00:00+08:00"));

    @Test
    @SuppressWarnings("unchecked")
    void savesWholePageAndBindsCurrentStudentSeatWithoutChangingWireFormat() {
        RedisOperations<String, String> redis = mock(RedisOperations.class);
        ValueOperations<String, String> values = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        AtomicReference<String> stored = new AtomicReference<>();
        when(values.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenAnswer(invocation -> {
            stored.set(invocation.getArgument(1, String.class));
            return true;
        });
        when(values.get(anyString())).thenAnswer(invocation -> stored.get());
        var pages = new RedisPageMappings(redis, Duration.ofMinutes(10));

        assertThat(pages.save("page-1", STUDENT, ELIGIBLE, 1L,
                Map.of("k_seat_a", "internal-a", "k_seat_b", "internal-b"), Duration.ofMinutes(5))).isTrue();
        assertThat(stored.get()).contains("\"positions\"").contains("\"internal-a\"");

        Optional<PageBinding> bound = pages.bind(STUDENT, "B2-B203", "page-1", "k_seat_a", 1L);
        assertThat(bound).contains(new PageBinding(LocalDate.parse("2026-12-16"), "S3", "NTC-1", "RULE-1",
                1L, "internal-a"));
        assertThat(pages.bind(STUDENT, "B2-B203", "page-1", "k_seat_unknown", 1L)).isEmpty();
        assertThat(pages.bind(STUDENT, "B2-B203", "page-1", "k_seat_a", 2L)).isEmpty();
        assertThat(pages.bind(STUDENT, "B2-B204", "page-1", "k_seat_a", 1L)).isEmpty();
        assertThat(pages.bind(new Caller("STUDENT", "other", "session-a", true), "B2-B203", "page-1",
                "k_seat_a", 1L)).isEmpty();
        assertThat(pages.bind(new Caller("STUDENT", "stu-001", "other", true), "B2-B203", "page-1",
                "k_seat_a", 1L)).isEmpty();
        assertThat(pages.bind(new Caller("STUDENT", "stu-001", "session-a", false), "B2-B203", "page-1",
                "k_seat_a", 1L)).isEmpty();
        assertThat(pages.bind(new Caller("MONITOR_ADMIN", "stu-001", "session-a", true), "B2-B203", "page-1",
                "k_seat_a", 1L)).isEmpty();
        assertThat(pages.resolve(STUDENT, ELIGIBLE, 1L, "page-1", "k_seat_a")).contains("internal-a");
    }
}
