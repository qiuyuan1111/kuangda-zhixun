package cn.edu.cumt.seatmap.application;

import cn.edu.cumt.seatmap.application.DetailPage.DisplayState;
import cn.edu.cumt.seatmap.application.DetailPage.InvalidInfo;
import cn.edu.cumt.seatmap.application.DetailPage.InvalidType;
import cn.edu.cumt.seatmap.application.DetailPage.Source;
import cn.edu.cumt.seatmap.application.PageSnapshot.SeatState;
import cn.edu.cumt.seatmap.application.SeatMapQuery.Caller;
import cn.edu.cumt.seatmap.domain.RoomEligibility;
import cn.edu.cumt.seatmap.domain.RoomSlot;
import cn.edu.cumt.seatmap.domain.SeatObservation;
import org.springframework.dao.DataAccessException;
import org.springframework.transaction.TransactionException;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/** IF-D-02 建连预检与单连接状态机。建连后只产出冻结的五类事件，不信任客户端版本。 */
public final class SeatStreamService {
    private static final String CLOSED_MESSAGE = "教室当前不可用";

    public enum Denial {
        UNAUTHENTICATED(40101), FORBIDDEN(40301), ROOM_UNAVAILABLE(40302),
        LAYOUT_NOT_FOUND(40401), PAGE_CONFLICT(40901), LAYOUT_CONFLICT(40901), DEPENDENCY_UNAVAILABLE(50301);

        public final int code;

        Denial(int code) {
            this.code = code;
        }
    }

    public record StreamPage(LocalDate date, String slot, String noticeVersion, String ruleVersion,
                             long layoutVersion, Map<String, String> positions, PageSnapshot snapshot) {
        public StreamPage {
            if (date == null || blank(slot) || blank(noticeVersion) || blank(ruleVersion)
                    || layoutVersion < 1 || layoutVersion > 0xffff_ffffL
                    || positions == null || positions.isEmpty() || snapshot == null) {
                throw new IllegalArgumentException("页面映射无效");
            }
            var copy = new LinkedHashMap<String, String>();
            var positionIds = new HashSet<String>();
            for (var entry : positions.entrySet()) {
                if (blank(entry.getKey()) || blank(entry.getValue()) || !positionIds.add(entry.getValue())) {
                    throw new IllegalArgumentException("页面位置映射无效");
                }
                copy.put(entry.getKey(), entry.getValue());
            }
            if (!copy.keySet().equals(snapshot.seats().keySet())) {
                throw new IllegalArgumentException("页面快照与位置映射不一致");
            }
            positions = Map.copyOf(copy);
        }
    }

    public sealed interface Lookup permits Found, Missing, Foreign {}

    public record Found(StreamPage page) implements Lookup {
        public Found {
            if (page == null) {
                throw new IllegalArgumentException("缺少页面映射");
            }
        }
    }

    public record Missing() implements Lookup {}

    public record Foreign() implements Lookup {}

    public interface Pages {
        Lookup findStream(Caller caller, String roomId, String pageId);
    }

    public sealed interface Current permits LayoutMissing, LayoutChanged, LayoutState {}

    public record LayoutMissing() implements Current {}

    public record LayoutChanged(long layoutVersion) implements Current {
        public LayoutChanged {
            version(layoutVersion);
        }
    }

    public record LayoutState(long layoutVersion, Map<String, SeatObservation> observations) implements Current {
        public LayoutState {
            version(layoutVersion);
            if (observations == null) {
                throw new IllegalArgumentException("布局状态缺少座位投影");
            }
            var copy = new LinkedHashMap<String, SeatObservation>();
            for (var entry : observations.entrySet()) {
                if (blank(entry.getKey()) || entry.getValue() == null) {
                    throw new IllegalArgumentException("布局投影项无效");
                }
                copy.put(entry.getKey(), entry.getValue());
            }
            observations = Map.copyOf(copy);
        }
    }

    public interface Projection {
        Current read(String roomId, long pageVersion);
    }

    public interface Audit {
        void record(UUID traceId, Caller caller, String roomId, Denial denial, Instant occurredAt);

        void closed(UUID traceId, Caller caller, String roomId, long layoutVersion, String reason, Instant occurredAt);
    }

    public sealed interface OpenResult permits Denied, Opened {}

    public record Denied(Denial denial) implements OpenResult {
        public Denied {
            if (denial == null) {
                throw new IllegalArgumentException("缺少拒绝原因");
            }
        }
    }

    public record Opened(Session session) implements OpenResult {
        public Opened {
            if (session == null) {
                throw new IllegalArgumentException("缺少订阅会话");
            }
        }
    }

    private record Cause(InvalidType type, Instant since) {}

    private record SeatView(DisplayState displayState, Boolean restricted) {}

    private final SeatMapQuery.EligibilityPort eligibility;
    private final Pages pages;
    private final Projection projection;
    private final Audit audit;
    private final Clock clock;
    private final Duration recheck;
    private final java.util.function.ToLongFunction<RoomSlot> revision;

    public SeatStreamService(SeatMapQuery.EligibilityPort eligibility, Pages pages, Projection projection,
                             Audit audit, Clock clock, Duration recheck) {
        this(eligibility, pages, projection, audit, clock, recheck, ignored -> 0L);
    }

    public SeatStreamService(SeatMapQuery.EligibilityPort eligibility, Pages pages, Projection projection,
                             Audit audit, Clock clock, Duration recheck,
                             java.util.function.ToLongFunction<RoomSlot> revision) {
        this.revision = Objects.requireNonNull(revision);
        this.eligibility = Objects.requireNonNull(eligibility);
        this.pages = Objects.requireNonNull(pages);
        this.projection = Objects.requireNonNull(projection);
        this.audit = Objects.requireNonNull(audit);
        this.clock = Objects.requireNonNull(clock);
        if (recheck == null || recheck.toMillis() <= 0) {
            throw new IllegalArgumentException("授权复核间隔必须大于零");
        }
        this.recheck = recheck;
    }

    public OpenResult open(Caller caller, String roomId, String pageId, UUID traceId) {
        if (blank(roomId) || blank(pageId) || traceId == null) {
            throw new IllegalArgumentException("订阅参数无效");
        }
        Instant now = clock.instant();
        if (caller == null || blank(caller.role()) || blank(caller.operatorRef()) || blank(caller.sessionRef())) {
            return deny(traceId, null, roomId, Denial.UNAUTHENTICATED, now);
        }
        if (!"STUDENT".equals(caller.role()) || !caller.roomAllowed()) {
            return deny(traceId, caller, roomId, Denial.FORBIDDEN, now);
        }
        Lookup lookup;
        try {
            lookup = pages.findStream(caller, roomId, pageId);
        } catch (DataAccessException | TransactionException unavailable) {
            return deny(traceId, caller, roomId, Denial.DEPENDENCY_UNAVAILABLE, now);
        }
        if (lookup instanceof Foreign) {
            return deny(traceId, caller, roomId, Denial.FORBIDDEN, now);
        }
        if (!(lookup instanceof Found found)) {
            return deny(traceId, caller, roomId,
                    lookup instanceof Missing ? Denial.PAGE_CONFLICT : Denial.DEPENDENCY_UNAVAILABLE, now);
        }
        StreamPage page = found.page();
        var requested = new RoomSlot(roomId, page.date(), page.slot());
        // 复核前读取序号，HTTP 请求在途时出现的通知会在下一次轮询被看到。
        long checked = revision.applyAsLong(requested);
        RoomEligibility allowed;
        try {
            var decision = eligibility.lookup(requested, traceId);
            if (decision.isEmpty() || !decision.get().permits(requested, now)) {
                return deny(traceId, caller, roomId, Denial.ROOM_UNAVAILABLE, now);
            }
            allowed = decision.get();
        } catch (DataAccessException | TransactionException unavailable) {
            return deny(traceId, caller, roomId, Denial.DEPENDENCY_UNAVAILABLE, now);
        }
        if (!allowed.noticeVersion().equals(page.noticeVersion()) || !allowed.ruleVersion().equals(page.ruleVersion())) {
            return deny(traceId, caller, roomId, Denial.PAGE_CONFLICT, now);
        }
        Current current;
        try {
            current = projection.read(roomId, page.layoutVersion());
        } catch (DataAccessException | TransactionException unavailable) {
            return deny(traceId, caller, roomId, Denial.DEPENDENCY_UNAVAILABLE, now);
        }
        if (current instanceof LayoutMissing) {
            return deny(traceId, caller, roomId, Denial.LAYOUT_NOT_FOUND, now);
        }
        if (!(current instanceof LayoutState state)) {
            return deny(traceId, caller, roomId, Denial.LAYOUT_CONFLICT, now);
        }
        if (state.layoutVersion() != page.layoutVersion()) {
            return deny(traceId, caller, roomId, Denial.LAYOUT_CONFLICT, now);
        }
        if (!covers(page, state)) {
            return deny(traceId, caller, roomId, Denial.PAGE_CONFLICT, now);
        }
        return new Opened(new Session(caller, roomId, pageId, traceId, page, allowed, clock.instant(), checked));
    }

    private OpenResult deny(UUID traceId, Caller caller, String roomId, Denial denial, Instant now) {
        audit.record(traceId, caller, roomId, denial, now);
        return new Denied(denial);
    }

    private static boolean covers(StreamPage page, LayoutState state) {
        return page.positions().size() == state.observations().size()
                && page.positions().values().stream().allMatch(state.observations()::containsKey);
    }

    public final class Session {
        private final Caller caller;
        private final String roomId;
        private final String pageId;
        private final UUID traceId;
        private final StreamPage page;
        private final Map<String, String> seatsByKey;
        private final Map<String, SeatView> lastStates = new HashMap<>();
        private final Map<String, Cause> lastCauses = new HashMap<>();
        private volatile RoomEligibility eligible;
        private Instant nextAuth;
        private long checkedRevision;
        private final RoomSlot roomSlot;
        private Source lastSource;
        private Instant lastLatest;
        private volatile boolean finished;

        private Session(Caller caller, String roomId, String pageId, UUID traceId, StreamPage page,
                        RoomEligibility eligible, Instant openedAt, long checked) {
            this.checkedRevision = checked;
            this.roomSlot = new RoomSlot(roomId, page.date(), page.slot());
            this.caller = caller;
            this.roomId = roomId;
            this.pageId = pageId;
            this.traceId = traceId;
            this.page = page;
            var keys = new ArrayList<>(page.positions().keySet());
            Collections.sort(keys);
            var sorted = new LinkedHashMap<String, String>();
            for (String key : keys) {
                sorted.put(key, page.positions().get(key));
            }
            this.seatsByKey = Collections.unmodifiableMap(sorted);
            for (var entry : page.snapshot().seats().entrySet()) {
                SeatState seat = entry.getValue();
                lastStates.put(entry.getKey(), new SeatView(seat.displayState(), seat.restricted()));
            }
            InvalidInfo seeded = page.snapshot().invalid();
            if (seeded != null) {
                var cause = new Cause(seeded.type(), seeded.since().toInstant());
                for (var entry : lastStates.entrySet()) {
                    if (entry.getValue().displayState() == DisplayState.UNCONFIRMED) {
                        lastCauses.put(entry.getKey(), cause);
                    }
                }
            }
            this.lastSource = page.snapshot().source();
            this.lastLatest = page.snapshot().latestCaptureTime() == null
                    ? null : page.snapshot().latestCaptureTime().toInstant();
            this.eligible = eligible;
            this.nextAuth = openedAt.plus(recheck);
        }

        public Instant validTo() {
            return eligible.validTo().toInstant();
        }

        public boolean finished() {
            return finished;
        }

        /** 连接结束或慢客户端被断开时调用，确保后续轮询不再读取任何依赖。 */
        public void stop() {
            finished = true;
        }

        /** 定时轮询入口。返回本次需要按序发送的事件；结束后仍可安全调用。 */
        public synchronized List<StreamEvent> poll(Instant now) {
            if (finished || now == null) {
                return List.of();
            }
            if (!now.isBefore(eligible.validTo().toInstant())) {
                return close(now, "SLOT_ENDED");
            }
            long observed = revision.applyAsLong(roomSlot);
            if (observed != checkedRevision || !now.isBefore(nextAuth)) {
                List<StreamEvent> refused = recheck(now);
                if (refused != null) {
                    return refused;
                }
                checkedRevision = observed;
            }
            Current current;
            try {
                current = projection.read(roomId, page.layoutVersion());
            } catch (DataAccessException | TransactionException unavailable) {
                finished = true;
                return List.of();
            }
            if (current instanceof LayoutMissing) {
                finished = true;
                return List.of();
            }
            if (current instanceof LayoutChanged changed) {
                finished = true;
                return List.of(new StreamEvent.Layout(changed.layoutVersion()));
            }
            if (!(current instanceof LayoutState state) || state.layoutVersion() != page.layoutVersion()
                    || !covers(page, state)) {
                finished = true;
                return List.of();
            }
            return diff(state.observations(), now);
        }

        /** 返回 null 表示复核通过可继续；否则返回应发送并已结束的事件列表。 */
        private List<StreamEvent> recheck(Instant now) {
            Lookup lookup;
            try {
                lookup = pages.findStream(caller, roomId, pageId);
            } catch (DataAccessException | TransactionException unavailable) {
                finished = true;
                return List.of();
            }
            if (!(lookup instanceof Found found) || !sameBinding(found.page())) {
                return close(now, "PAGE_REVOKED");
            }
            var requested = new RoomSlot(roomId, page.date(), page.slot());
            try {
                var decision = eligibility.lookup(requested, traceId);
                if (decision.isEmpty() || !decision.get().permits(requested, now)) {
                    return close(now, "ROOM_UNAVAILABLE");
                }
                var allowed = decision.get();
                if (!allowed.noticeVersion().equals(page.noticeVersion())
                        || !allowed.ruleVersion().equals(page.ruleVersion())) {
                    return close(now, "PAGE_STALE");
                }
                eligible = allowed;
                nextAuth = now.plus(recheck);
                return null;
            } catch (DataAccessException | TransactionException unavailable) {
                finished = true;
                return List.of();
            }
        }

        private boolean sameBinding(StreamPage current) {
            return page.date().equals(current.date()) && page.slot().equals(current.slot())
                    && page.noticeVersion().equals(current.noticeVersion())
                    && page.ruleVersion().equals(current.ruleVersion())
                    && page.layoutVersion() == current.layoutVersion();
        }

        private List<StreamEvent> close(Instant now, String reason) {
            finished = true;
            audit.closed(traceId, caller, roomId, page.layoutVersion(), reason, now);
            return List.of(new StreamEvent.Closed(StreamEvent.Closed.UNAVAILABLE_CODE, CLOSED_MESSAGE));
        }

        private List<StreamEvent> diff(Map<String, SeatObservation> observations, Instant now) {
            long version = page.layoutVersion();
            var invalidGroups = new LinkedHashMap<Cause, List<String>>();
            var changedSeats = new ArrayList<StreamEvent.SeatState>();
            var restrictionChanges = new ArrayList<StreamEvent.Restriction>();
            SeatObservation latest = null;
            for (var entry : seatsByKey.entrySet()) {
                String seatKey = entry.getKey();
                SeatObservation row = observations.get(entry.getValue());
                DisplayState visible = DisplayState.UNCONFIRMED;
                Boolean restricted = null;
                Cause cause = null;
                if (row != null) {
                    visible = DisplayState.valueOf(row.visibleState(eligible, now).name());
                    restricted = row.restricted();
                    if (visible == DisplayState.UNCONFIRMED) {
                        cause = causeOf(row, now);
                    }
                    if (row.observedIn(eligible, now) && liveSource(row.source())
                            && (latest == null || row.lastValid().isAfter(latest.lastValid()))) {
                        latest = row;
                    }
                }
                SeatView previous = lastStates.getOrDefault(seatKey,
                        new SeatView(DisplayState.UNCONFIRMED, null));
                if (previous.displayState() != visible) {
                    if (visible == DisplayState.UNCONFIRMED && cause != null) {
                        invalidGroups.computeIfAbsent(cause, ignored -> new ArrayList<>()).add(seatKey);
                    } else {
                        changedSeats.add(new StreamEvent.SeatState(seatKey, visible));
                    }
                } else if (visible == DisplayState.UNCONFIRMED && cause != null
                        && !cause.equals(lastCauses.get(seatKey))) {
                    invalidGroups.computeIfAbsent(cause, ignored -> new ArrayList<>()).add(seatKey);
                }
                if (cause == null) {
                    lastCauses.remove(seatKey);
                } else {
                    lastCauses.put(seatKey, cause);
                }
                if (!Objects.equals(previous.restricted(), restricted)) {
                    restrictionChanges.add(new StreamEvent.Restriction(version, seatKey, restricted));
                }
                lastStates.put(seatKey, new SeatView(visible, restricted));
            }
            Source newSource = latest == null ? null : Source.valueOf(latest.source());
            Instant newLatest = latest == null ? null : latest.lastValid();
            boolean newer = newSource != null && newLatest != null && (lastLatest == null
                    || newLatest.isAfter(lastLatest)
                    || (newLatest.equals(lastLatest) && newSource != lastSource));
            Source effectiveSource = newer ? newSource : lastSource;
            Instant effectiveLatest = newer ? newLatest : lastLatest;
            if (newer) {
                lastSource = newSource;
                lastLatest = newLatest;
            }
            var events = new ArrayList<StreamEvent>();
            if (!invalidGroups.isEmpty()) {
                var causes = new ArrayList<>(invalidGroups.keySet());
                causes.sort(Comparator.comparing((Cause cause) -> cause.type().ordinal())
                        .thenComparing(Cause::since));
                for (Cause cause : causes) {
                    var keys = new ArrayList<>(invalidGroups.get(cause));
                    Collections.sort(keys);
                    events.add(new StreamEvent.Invalid(version,
                            new InvalidInfo(cause.type(), utc(cause.since())), keys));
                }
            }
            if ((!changedSeats.isEmpty() || newer) && effectiveSource != null && effectiveLatest != null) {
                changedSeats.sort(Comparator.comparing(StreamEvent.SeatState::seatKey));
                events.add(new StreamEvent.State(version, effectiveSource, utc(effectiveLatest), changedSeats));
            }
            if (!restrictionChanges.isEmpty()) {
                restrictionChanges.sort(Comparator.comparing(StreamEvent.Restriction::seatKey));
                events.addAll(restrictionChanges);
            }
            return events;
        }

        private Cause causeOf(SeatObservation row, Instant now) {
            if (row.invalidType() != null && row.signalAt() != null) {
                Instant since = row.signalAt();
                if (eligible.includesObservation(since, now)) {
                    InvalidType type = invalidType(row.invalidType());
                    if (type != null) {
                        return new Cause(type, since);
                    }
                }
            }
            if (row.observedIn(eligible, now) && row.expired(now)) {
                return new Cause(InvalidType.STALE, row.expiresAt());
            }
            return null;
        }
    }

    private static boolean liveSource(String source) {
        return "SIMULATED".equals(source) || "LIVE".equals(source);
    }

    private static InvalidType invalidType(String value) {
        return switch (value) {
            case "PAUSED" -> InvalidType.PAUSED;
            case "STREAM_LOST" -> InvalidType.STREAM_LOST;
            case "INFERENCE_FAILED" -> InvalidType.INFERENCE_FAILED;
            case "STALE" -> InvalidType.STALE;
            default -> null;
        };
    }

    private static OffsetDateTime utc(Instant time) {
        return time.atOffset(ZoneOffset.UTC);
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    private static void version(long layoutVersion) {
        if (layoutVersion < 1 || layoutVersion > 0xffff_ffffL) {
            throw new IllegalArgumentException("布局版本无效");
        }
    }
}
