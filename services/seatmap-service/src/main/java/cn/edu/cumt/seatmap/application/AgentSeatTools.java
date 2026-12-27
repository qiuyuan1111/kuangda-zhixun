package cn.edu.cumt.seatmap.application;

import cn.edu.cumt.seatmap.application.SeatMapQuery.Denial;
import cn.edu.cumt.seatmap.domain.ProjectionNotReadyException;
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
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** C 的单室只读查询。只注入已有投影的读取能力，不持有页面、反馈、回放或投影写入端口。 */
public final class AgentSeatTools {
    @FunctionalInterface
    public interface ExistingProjection {
        Map<String, SeatObservation> readExisting(PublishedLayout layout);
    }

    public record RoomInfo(String buildingId, String buildingName, Integer floor, String roomNo) {}

    public record Resources(RoomInfo room, boolean closed, Optional<PublishedLayout> layout) {}

    /** 由 A 台账补充的地点信息，不能用于放行或替代开放资格。 */
    public interface Catalog {
        Resources lookupForAgent(RoomEligibility eligible, UUID traceId);
    }

    public enum Tool { CONTEXT, AVAILABILITY, SEAT_MAP }
    public enum DataStatus { OK, PARTIAL, STALE, MISSING }
    public enum ReasonCode {
        OK, PARTIAL, NO_OBSERVATION, MONITOR_EXPIRED, MONITOR_INVALID, STATE_UNKNOWN, RESTRICTION_UNKNOWN
    }
    public enum FailureReason {
        INVALID_PARAMETER, UNAUTHENTICATED, FORBIDDEN, ROOM_CLOSED, ELIGIBILITY_UNKNOWN, LAYOUT_MISSING,
        LAYOUT_VERSION_MISMATCH, PROJECTION_NOT_READY, LAYOUT_CONFLICT, RATE_LIMITED, INTERNAL_ERROR,
        DEPENDENCY_UNAVAILABLE
    }
    public enum MinFreeResult { MET, NOT_MET, UNKNOWN }
    public enum Source { LIVE, SIMULATED }

    public record Access(String role, boolean roomAllowed) {}

    public sealed interface Result permits Failure, Context, Availability, SeatMap {}

    public record Failure(Denial denial, FailureReason reason, Long currentLayoutVersion) implements Result {
        public Failure {
            Objects.requireNonNull(denial, "denial");
            Objects.requireNonNull(reason, "reason");
        }

        public Failure(Denial denial, FailureReason reason) {
            this(denial, reason, null);
        }
    }

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record Context(String roomId, @JsonFormat(shape = JsonFormat.Shape.STRING) LocalDate date,
                          String slot, String noticeSlot, String noticeVersion, String ruleVersion,
                          String buildingId, String buildingName, Integer floor, String roomNo,
                          long layoutVersion, Source source,
                          @JsonFormat(shape = JsonFormat.Shape.STRING) OffsetDateTime observedAt,
                          DataStatus dataStatus, ReasonCode reasonCode) implements Result {}

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record Availability(Context context, int totalSeats, Map<State, Integer> counts,
                               int restrictedCount, int restrictionUnknownCount, Integer recommendableFree,
                               Integer minFree, MinFreeResult minFreeResult) implements Result {
        public Availability {
            counts = Collections.unmodifiableMap(new EnumMap<>(counts));
            Objects.requireNonNull(minFreeResult, "minFreeResult");
        }
    }

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record Point(int row, int col, BigDecimal x, BigDecimal y, State displayState,
                        Boolean restricted) {}

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record SeatMap(Availability summary, int gridRows, int gridCols, String sortOrder,
                          List<Point> seats) implements Result {
        public SeatMap {
            seats = List.copyOf(seats);
        }
    }

    private final SeatMapQuery.EligibilityPort eligibility;
    private final Catalog catalog;
    private final ExistingProjection projection;
    private final Clock clock;

    public AgentSeatTools(SeatMapQuery.EligibilityPort eligibility, Catalog catalog,
                          ExistingProjection projection, Clock clock) {
        this.eligibility = eligibility;
        this.catalog = catalog;
        this.projection = projection;
        this.clock = clock;
    }

    public Result query(Access caller, Tool tool, RoomSlot requested, Integer minFree,
                        Long expectedLayoutVersion, UUID traceId) {
        if (caller == null) {
            return new Failure(Denial.UNAUTHENTICATED, FailureReason.UNAUTHENTICATED);
        }
        if (!"SERVICE_C".equals(caller.role()) || !caller.roomAllowed()) {
            return new Failure(Denial.FORBIDDEN, FailureReason.FORBIDDEN);
        }
        PublishedLayout layout = null;
        try {
            var granted = eligibility.lookup(requested, traceId);
            if (granted.isEmpty()) {
                return new Failure(Denial.ROOM_UNAVAILABLE, FailureReason.ELIGIBILITY_UNKNOWN);
            }
            RoomEligibility permit = granted.get();
            if (!permit.permits(requested, clock.instant())) {
                return new Failure(Denial.ROOM_UNAVAILABLE, eligibilityFailure(permit));
            }
            var resources = catalog.lookupForAgent(permit, traceId);
            if (resources.closed()) {
                return new Failure(Denial.ROOM_UNAVAILABLE, FailureReason.ROOM_CLOSED);
            }
            if (!permit.permits(requested, clock.instant())) {
                return new Failure(Denial.ROOM_UNAVAILABLE, FailureReason.ELIGIBILITY_UNKNOWN);
            }
            if (resources.layout().isEmpty()) {
                return new Failure(Denial.LAYOUT_NOT_FOUND, FailureReason.LAYOUT_MISSING);
            }
            layout = resources.layout().get();
            if (!requested.roomId().equals(layout.roomId()) || layout.publishedAt().isAfter(clock.instant())) {
                return new Failure(Denial.LAYOUT_CONFLICT, FailureReason.LAYOUT_CONFLICT, layout.version());
            }
            if (expectedLayoutVersion != null && expectedLayoutVersion != layout.version()) {
                return new Failure(Denial.LAYOUT_CONFLICT, FailureReason.LAYOUT_VERSION_MISMATCH,
                        layout.version());
            }
            Map<String, SeatObservation> states;
            try {
                states = projection.readExisting(layout);
            } catch (ProjectionNotReadyException notReady) {
                return new Failure(Denial.LAYOUT_CONFLICT, FailureReason.PROJECTION_NOT_READY,
                        layout.version());
            } catch (DataIntegrityViolationException conflict) {
                return new Failure(Denial.LAYOUT_CONFLICT, FailureReason.LAYOUT_CONFLICT,
                        layout.version());
            }
            Instant now = clock.instant();
            if (!permit.permits(requested, now)) {
                return new Failure(Denial.ROOM_UNAVAILABLE, FailureReason.ELIGIBILITY_UNKNOWN);
            }
            return summarize(tool, permit, resources.room(), layout, states, minFree, now);
        } catch (DataIntegrityViolationException conflict) {
            return new Failure(Denial.LAYOUT_CONFLICT, FailureReason.LAYOUT_CONFLICT,
                    layout == null ? null : layout.version());
        } catch (DataAccessException | TransactionException unavailable) {
            return new Failure(Denial.DEPENDENCY_UNAVAILABLE, FailureReason.DEPENDENCY_UNAVAILABLE);
        }
    }

    private static FailureReason eligibilityFailure(RoomEligibility permit) {
        return "CLOSED".equals(permit.reason()) || "DISABLED".equals(permit.reason())
                ? FailureReason.ROOM_CLOSED : FailureReason.ELIGIBILITY_UNKNOWN;
    }

    private static Result summarize(Tool tool, RoomEligibility permit, RoomInfo room, PublishedLayout layout,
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
                    return new Failure(Denial.DEPENDENCY_UNAVAILABLE, FailureReason.DEPENDENCY_UNAVAILABLE);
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
                seats.add(new Point(position.row(), position.col(), position.x(), position.y(), state,
                        restricted));
            }
        }

        int total = layout.capacity();
        ReasonCode reason;
        DataStatus status;
        if (latest == null) {
            reason = ReasonCode.NO_OBSERVATION;
            status = DataStatus.MISSING;
        } else if (counts.get(State.UNCONFIRMED) == total) {
            if (invalid) {
                reason = ReasonCode.MONITOR_INVALID;
                status = DataStatus.STALE;
            } else if (expired) {
                reason = ReasonCode.MONITOR_EXPIRED;
                status = DataStatus.STALE;
            } else {
                reason = ReasonCode.STATE_UNKNOWN;
                status = DataStatus.MISSING;
            }
        } else if (confirmed == 0) {
            reason = ReasonCode.RESTRICTION_UNKNOWN;
            status = DataStatus.PARTIAL;
        } else if (confirmed == total) {
            reason = ReasonCode.OK;
            status = DataStatus.OK;
        } else {
            reason = ReasonCode.PARTIAL;
            status = DataStatus.PARTIAL;
        }
        var context = new Context(permit.roomId(), permit.date(), permit.slot(), permit.periodPair(),
                permit.noticeVersion(), permit.ruleVersion(), room.buildingId(), room.buildingName(),
                room.floor(), room.roomNo(), layout.version(),
                latest == null ? null : Source.valueOf(latest.source()),
                latest == null ? null : latest.lastValid().atOffset(ZoneOffset.UTC), status, reason);
        if (tool == Tool.CONTEXT) {
            return context;
        }
        MinFreeResult minResult = MinFreeResult.UNKNOWN;
        if (minFree != null && confirmed != 0) {
            if (free >= minFree) {
                minResult = MinFreeResult.MET;
            } else if (confirmed == total) {
                minResult = MinFreeResult.NOT_MET;
            }
        }
        var summary = new Availability(context, total, counts, locked, pending,
                confirmed == 0 ? null : free, minFree, minResult);
        if (tool != Tool.SEAT_MAP) {
            return summary;
        }
        seats.sort(Comparator.comparingInt(Point::row).thenComparingInt(Point::col));
        return new SeatMap(summary, layout.gridRows(), layout.gridCols(), "ROW_MAJOR", seats);
    }
}
