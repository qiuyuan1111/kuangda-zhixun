package cn.edu.cumt.seatmap.domain;

import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;

class RoomEligibilityPreviewTest {
    private static final LocalDate DAY = LocalDate.parse("2026-12-30");
    private static final Instant NOW = Instant.parse("2026-12-30T02:17:33Z");
    private static final RoomSlot S3 = new RoomSlot("B2-B204", DAY, "S3");

    private static RoomEligibility open(String slot, String pair, String start, String end) {
        return new RoomEligibility(S3.roomId(), DAY, slot, pair, "AVAILABLE", null, "notice", "rule",
                OffsetDateTime.parse(start), OffsetDateTime.parse(end));
    }

    @ParameterizedTest
    @CsvSource({
            "S3,3-4,2026-12-29T21:50:00+08:00,2026-12-30T12:00:00+08:00",
            "S5,5-6,2026-12-29T21:50:00+08:00,2026-12-30T15:50:00+08:00",
            "S9,9-10,2026-12-29T22:25:00+08:00,2026-12-30T20:50:00+08:00",
            "S3,3-4,2026-12-28T16:00:00Z,2026-12-30T04:00:00Z"
    })
    void permitsPublishedPreviewUntilExclusiveEnd(String slot, String pair, String start, String end) {
        var info = open(slot, pair, start, end);
        var requested = new RoomSlot(S3.roomId(), DAY, slot);
        assertThat(info.permits(requested, NOW)).isTrue();
        assertThat(info.permits(requested, info.validTo().toInstant().minusNanos(1))).isTrue();
        assertThat(info.permits(requested, info.validTo().toInstant())).isFalse();
        assertThat(info.permits(new RoomSlot("B2-A302", DAY, slot), NOW)).isFalse();
        assertThat(info.permits(new RoomSlot(S3.roomId(), DAY.minusDays(1), slot), NOW)).isFalse();
        assertThat(info.permits(new RoomSlot(S3.roomId(), DAY, "S7"), NOW)).isFalse();
    }

    @ParameterizedTest
    @CsvSource({
            "2026-12-28T23:59:59+08:00,2026-12-30T12:00:00+08:00",
            "2026-12-29T21:50:00+08:00,2026-12-31T00:00:01+08:00",
            "2026-12-29T21:50:00+08:00,2026-12-30T00:00:00+08:00",
            "2026-12-30T00:00:00+10:00,2026-12-30T12:00:00+08:00"
    })
    void rejectsInvalidPreviewWindows(String start, String end) {
        assertThat(open("S3", "3-4", start, end).permits(S3, NOW)).isFalse();
    }

    @Test
    void previewDoesNotCarryOverEvenRecentFreeSeatsOrInvalidSignals() {
        var info = open("S3", "3-4", "2026-12-29T21:50:00+08:00", "2026-12-30T12:00:00+08:00");
        var midnight = Instant.parse("2026-12-29T16:00:00Z");
        var previous = midnight.minusSeconds(1);
        var now = midnight.plusSeconds(1);
        var old = new SeatObservation(SeatObservation.State.FREE, "LIVE", previous, true, null, null, false);
        assertThat(old.expired(now)).isFalse();
        assertThat(old.visibleState(info, now)).isEqualTo(SeatObservation.State.UNCONFIRMED);
        assertThat(info.includesObservation(previous, now)).isFalse();
        assertThat(info.includesObservation(midnight, now)).isTrue();
        assertThat(info.includesObservation(now.plusSeconds(1), now)).isFalse();
        assertThat(info.includesObservation(info.validTo().toInstant(), info.validTo().toInstant())).isFalse();
    }
}
