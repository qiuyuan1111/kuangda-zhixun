package cn.edu.cumt.seatmap.application;

import cn.edu.cumt.seatmap.application.DetailPage.Room;
import cn.edu.cumt.seatmap.application.SeatMapQuery.Denial;
import cn.edu.cumt.seatmap.domain.PublishedLayout;
import cn.edu.cumt.seatmap.domain.RoomEligibility;
import cn.edu.cumt.seatmap.domain.RoomSlot;
import cn.edu.cumt.seatmap.domain.SeatObservation;
import cn.edu.cumt.seatmap.domain.SeatObservation.State;
import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonInclude;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.TransactionException;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** C 的单室查询。只注入已有投影的读取能力，不持有页面、反馈、回放或投影写入端口。 */
public final class AgentSeatTools {
    @FunctionalInterface
    public interface ExistingProjection {
        Map<String, SeatObservation> readExisting(PublishedLayout layout);
    }

    public enum Tool { CONTEXT, AVAILABILITY, SEAT_MAP }
    public enum Freshness { FRESH, EXPIRED, UNKNOWN }
    public enum Reason {
        OK, PARTIAL, NO_OBSERVATION, MONITOR_EXPIRED, MONITOR_INVALID, STATE_UNKNOWN, RESTRICTION_UNKNOWN
    }
    public enum Source { LIVE, SIMULATED }

    public record Access(String role, boolean roomAllowed) {}

    public sealed interface Result permits Failure, Context, Availability, SeatMap {}
    public record Failure(Denial denial) implements Result {}

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record Context(String roomId, @JsonFormat(shape = JsonFormat.Shape.STRING) LocalDate date,
                          String slot, String noticeSlot, Room room, long layoutVersion, Source source,
                          @JsonFormat(shape = JsonFormat.Shape.STRING) OffsetDateTime latestCaptureTime,
                          Freshness stale, Reason reason) implements Result {}

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record Availability(Context context, int totalSeats, Map<State, Integer> counts,
                               int restrictedCount, int restrictionUnknownCount, Integer recommendableFree,
                               Boolean meetsMinFree) implements Result {
        public Availability {
            counts = Map.copyOf(counts);
        }
    }

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record Point(BigDecimal x, BigDecimal y, State displayState, Boolean restricted) {}

    public record SeatMap(Availability summary, List<Point> seats) implements Result {
        public SeatMap {
            seats = List.copyOf(seats);
        }
    }

    private final SeatMapQuery.EligibilityPort eligibility;
    private final DetailSnapshotReader.Catalog catalog;
    private final ExistingProjection projection;
    private final Clock clock;

    public AgentSeatTools(SeatMapQuery.EligibilityPort eligibility, DetailSnapshotReader.Catalog catalog,
                          ExistingProjection projection, Clock clock) {
        this.eligibility = eligibility;
        this.catalog = catalog;
        this.projection = projection;
        this.clock = clock;
    }

    public Result query(Access caller, Tool tool, RoomSlot requested, Integer minFree, UUID traceId) {
        if (caller == null) {
            return new Failure(Denial.UNAUTHENTICATED);
        }
        if (!"SERVICE_C".equals(caller.role()) || !caller.roomAllowed()) {
            return new Failure(Denial.FORBIDDEN);
        }
        try {
            var granted = eligibility.lookup(requested, traceId);
            if (granted.isEmpty() || !granted.get().permits(requested, clock.instant())) {
                return new Failure(Denial.ROOM_UNAVAILABLE);
            }
            RoomEligibility permit = granted.get();
            var resources = catalog.lookup(permit, traceId);
            if (resources.closed() || !permit.permits(requested, clock.instant())) {
                return new Failure(Denial.ROOM_UNAVAILABLE);
            }
            if (resources.layout().isEmpty()) {
                return new Failure(Denial.LAYOUT_NOT_FOUND);
            }
            var layout = resources.layout().get();
            if (!requested.roomId().equals(layout.roomId()) || layout.publishedAt().isAfter(clock.instant())) {
                return new Failure(Denial.LAYOUT_CONFLICT);
            }
            var states = projection.readExisting(layout);
            Instant now = clock.instant();
            if (!permit.permits(requested, now)) {
                return new Failure(Denial.ROOM_UNAVAILABLE);
            }
            return summarize(tool, permit, resources.room(), layout, states, minFree, now);
        } catch (DataIntegrityViolationException conflict) {
            return new Failure(Denial.LAYOUT_CONFLICT);
        } catch (DataAccessException | TransactionException unavailable) {
            return new Failure(Denial.DEPENDENCY_UNAVAILABLE);
        }
    }

    private static Result summarize(Tool tool, RoomEligibility permit, Room room, PublishedLayout layout,
                                    Map<String, SeatObservation> rows, Integer minFree, Instant now) {
        var counts = new EnumMap<State, Integer>(State.class);
        for (var state : State.values()) {
            counts.put(state, 0);
        }
        var seats = new ArrayList<Point>();
        int locked = 0;
        int pending = 0;
        int confirmed = 0;
        int free = 0;
        boolean expired = false;
        boolean invalid = false;
        SeatObservation latest = null;
        for (var position : layout.positions()) {
            SeatObservation row = rows.get(position.posId());
            State state = State.UNCONFIRMED;
            Boolean restricted = row == null ? null : row.restricted();
            if (row != null && row.observedIn(permit, now)) {
                if (!"LIVE".equals(row.source()) && !"SIMULATED".equals(row.source())) {
                    return new Failure(Denial.DEPENDENCY_UNAVAILABLE);
                }
                if (latest == null || row.lastValid().isAfter(latest.lastValid())) {
                    latest = row;
                }
                state = row.visibleState(permit, now);
                expired |= row.expired(now);
                invalid |= !row.valid() || row.invalidType() != null
                        || (row.signalAt() != null && !row.lastValid().isAfter(row.signalAt()));
            }
            counts.merge(state, 1, Integer::sum);
            if (restricted == null) {
                pending++;
            } else {
                if (restricted) {
                    locked++;
                }
                if (state != State.UNCONFIRMED) {
                    confirmed++;
                }
                if (state == State.FREE && !restricted) {
                    free++;
                }
            }
            if (tool == Tool.SEAT_MAP) {
                seats.add(new Point(position.x(), position.y(), state, restricted));
            }
        }

        int total = layout.capacity();
        Reason reason;
        if (latest == null) {
            reason = Reason.NO_OBSERVATION;
        } else if (counts.get(State.UNCONFIRMED) == total) {
            reason = invalid ? Reason.MONITOR_INVALID : expired ? Reason.MONITOR_EXPIRED : Reason.STATE_UNKNOWN;
        } else if (confirmed == 0) {
            reason = Reason.RESTRICTION_UNKNOWN;
        } else {
            reason = confirmed == total ? Reason.OK : Reason.PARTIAL;
        }
        Freshness stale = switch (reason) {
            case OK, PARTIAL -> Freshness.FRESH;
            case MONITOR_EXPIRED, MONITOR_INVALID -> Freshness.EXPIRED;
            default -> Freshness.UNKNOWN;
        };
        var context = new Context(permit.roomId(), permit.date(), permit.slot(), permit.periodPair(), room,
                layout.version(), latest == null ? null : Source.valueOf(latest.source()),
                latest == null ? null : latest.lastValid().atOffset(ZoneOffset.UTC), stale, reason);
        if (tool == Tool.CONTEXT) {
            return context;
        }
        // 有确定空座就能证明达到下限。观测不全时不能凭较小的下界断言人数不足。
        Boolean enough = null;
        if (minFree != null && confirmed != 0 && (free >= minFree || confirmed == total)) {
            enough = free >= minFree;
        }
        var summary = new Availability(context, total, counts, locked, pending, confirmed == 0 ? null : free, enough);
        return tool == Tool.SEAT_MAP ? new SeatMap(summary, seats) : summary;
    }
}
