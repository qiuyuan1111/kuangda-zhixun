package cn.edu.cumt.seatmap.application;

import cn.edu.cumt.seatmap.application.DetailPage.Detail;
import cn.edu.cumt.seatmap.application.DetailPage.DisplayState;
import cn.edu.cumt.seatmap.application.DetailPage.InvalidInfo;
import cn.edu.cumt.seatmap.application.DetailPage.InvalidType;
import cn.edu.cumt.seatmap.application.DetailPage.Room;
import cn.edu.cumt.seatmap.application.DetailPage.Seat;
import cn.edu.cumt.seatmap.application.DetailPage.Source;
import cn.edu.cumt.seatmap.application.SeatMapQuery.Caller;
import cn.edu.cumt.seatmap.application.SeatMapQuery.Denial;
import cn.edu.cumt.seatmap.application.SeatMapQuery.Recommendation;
import cn.edu.cumt.seatmap.application.SeatMapQuery.Result;
import cn.edu.cumt.seatmap.domain.PublishedLayout;
import cn.edu.cumt.seatmap.domain.RoomEligibility;
import cn.edu.cumt.seatmap.domain.SeatObservation;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.TransactionException;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

public final class DetailSnapshotReader implements SeatMapQuery.SnapshotReader {
    public interface Catalog {
        Resources lookup(RoomEligibility eligible, UUID traceId);
    }

    public record Resources(Room room, boolean closed, Optional<PublishedLayout> layout) {}

    public interface Projection {
        Map<String, SeatObservation> read(PublishedLayout published);
    }

    public interface Pages {
        boolean save(String pageId, Caller caller, RoomEligibility slot, long version,
                     Map<String, String> positions, PageSnapshot snapshot, Duration remaining);
    }

    private static final SecureRandom RANDOM = new SecureRandom();
    private final Catalog catalog;
    private final Projection projection;
    private final Pages pages;
    private final Clock clock;

    public DetailSnapshotReader(Catalog catalog, Projection projection, Pages pages, Clock clock) {
        this.catalog = catalog;
        this.projection = projection;
        this.pages = pages;
        this.clock = clock;
    }

    @Override
    public Result read(Caller student, RoomEligibility eligible, Recommendation recommendation, UUID traceId) {
        try {
            Instant now = clock.instant();
            if (!now.isBefore(eligible.validTo().toInstant())) {
                return Denial.ROOM_UNAVAILABLE;
            }
            Resources resources = catalog.lookup(eligible, traceId);
            if (resources.closed()) {
                return Denial.ROOM_UNAVAILABLE;
            }
            var published = resources.layout();
            if (published.isEmpty()) {
                return Denial.LAYOUT_NOT_FOUND;
            }
            PublishedLayout layout = published.get();
            if (!eligible.roomId().equals(layout.roomId()) || layout.publishedAt().isAfter(now)) {
                return Denial.LAYOUT_CONFLICT;
            }
            var states = projection.read(layout);
            now = clock.instant();
            if (!now.isBefore(eligible.validTo().toInstant())) {
                return Denial.ROOM_UNAVAILABLE;
            }
            var positions = new HashMap<String, String>();
            var snapshotSeats = new HashMap<String, PageSnapshot.SeatState>();
            var seats = new ArrayList<Seat>(layout.capacity());
            SeatObservation latest = null;
            InvalidInfo invalid = null;
            for (var position : layout.positions()) {
                String key = randomKey("k_");
                if (positions.putIfAbsent(key, position.posId()) != null) {
                    return Denial.DEPENDENCY_UNAVAILABLE;
                }
                var row = states.get(position.posId());
                DisplayState display = DisplayState.UNCONFIRMED;
                if (row != null) {
                    display = DisplayState.valueOf(row.visibleState(eligible, now).name());
                    if (row.observedIn(eligible, now) && (latest == null || row.lastValid().isAfter(latest.lastValid()))) {
                        latest = row;
                    }
                    invalid = invalidInfo(invalid, row, eligible, now);
                }
                Boolean restricted = row == null ? null : row.restricted();
                seats.add(new Seat(key, position.x(), position.y(), display, restricted));
                snapshotSeats.put(key, new PageSnapshot.SeatState(display, restricted));
            }
            // C 的跨会话绑定尚不能验证，推荐参数不能直接产生高亮。
            Detail detail = new Detail(resources.room(), layout.version(), eligible.periodPair(),
                    latest == null ? null : Source.valueOf(latest.source()),
                    latest == null ? null : utc(latest.lastValid()), invalid, false, seats);
            PageSnapshot snapshot = new PageSnapshot(detail.source(), detail.latestCaptureTime(), invalid,
                    snapshotSeats);
            String pageId = randomKey("pg_");
            Duration remaining = Duration.between(now, eligible.validTo().toInstant());
            if (remaining.toMillis() <= 0) {
                return Denial.ROOM_UNAVAILABLE;
            }
            return pages.save(pageId, student, eligible, layout.version(), positions, snapshot, remaining)
                    ? new DetailPage(pageId, detail) : Denial.DEPENDENCY_UNAVAILABLE;
        } catch (DataIntegrityViolationException conflict) {
            return Denial.LAYOUT_CONFLICT;
        } catch (DataAccessException | TransactionException unavailable) {
            return Denial.DEPENDENCY_UNAVAILABLE;
        }
    }

    private static InvalidInfo invalidInfo(InvalidInfo current, SeatObservation row, RoomEligibility slot, Instant now) {
        if (row.invalidType() != null && !row.signalAt().isBefore(slot.validFrom().toInstant())
                && !row.signalAt().isAfter(now)) {
            if (current == null || current.type() == InvalidType.STALE
                    || row.signalAt().isAfter(current.since().toInstant())) {
                return new InvalidInfo(InvalidType.valueOf(row.invalidType()), utc(row.signalAt()));
            }
        } else if (row.observedIn(slot, now) && row.expired(now) && (current == null
                || (current.type() == InvalidType.STALE && row.expiresAt().isBefore(current.since().toInstant())))) {
            return new InvalidInfo(InvalidType.STALE, utc(row.expiresAt()));
        }
        return current;
    }

    private static OffsetDateTime utc(Instant time) {
        return time.atOffset(ZoneOffset.UTC);
    }

    private static String randomKey(String prefix) {
        byte[] random = new byte[18];
        RANDOM.nextBytes(random);
        return prefix + Base64.getUrlEncoder().withoutPadding().encodeToString(random);
    }
}
