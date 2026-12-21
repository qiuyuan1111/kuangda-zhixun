package cn.edu.cumt.seatmap.application;

import cn.edu.cumt.seatmap.application.DetailPage.DisplayState;
import cn.edu.cumt.seatmap.application.DetailPage.Source;
import cn.edu.cumt.seatmap.domain.ProjectionEvent.SeatState;
import cn.edu.cumt.seatmap.domain.ProjectionEvent.SeatUpdate;
import cn.edu.cumt.seatmap.domain.SeatSnapshot;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/** 管理员历史回放用例；只读历史布局与 B 精确历史帧，不写实时表或页面映射。 */
public final class SeatMapReplay {
    public record Caller(String role, String operatorRef, boolean roomAllowed) {}

    public enum Denial implements Result {
        UNAUTHENTICATED(40101), FORBIDDEN(40301), NO_FRAME(40401), LAYOUT_CONFLICT(40901),
        DEPENDENCY_UNAVAILABLE(50301);

        public final int code;

        Denial(int code) {
            this.code = code;
        }
    }

    public sealed interface Result permits Denial, ReplayPage {}

    public interface HistorySource {
        Optional<SeatSnapshot> fetch(String roomId, OffsetDateTime at, UUID traceId);
    }

    public interface LayoutLookup {
        Optional<ReplayLayout> find(String roomId, long version, UUID traceId);
    }

    public interface Audit {
        void record(UUID traceId, Caller caller, String roomId, OffsetDateTime at, Denial denial,
                    Long layoutVersion, Instant occurredAt);
    }

    private static final SecureRandom RANDOM = new SecureRandom();
    private final HistorySource history;
    private final LayoutLookup layouts;
    private final Audit audit;
    private final Clock clock;

    public SeatMapReplay(HistorySource history, LayoutLookup layouts, Audit audit, Clock clock) {
        this.history = history;
        this.layouts = layouts;
        this.audit = audit;
        this.clock = clock;
    }

    public Result replay(Caller caller, String roomId, OffsetDateTime at, UUID traceId) {
        if (caller == null || blank(caller.role()) || blank(caller.operatorRef())) {
            return deny(traceId, null, roomId, at, Denial.UNAUTHENTICATED, null);
        }
        if (!Set.of("MONITOR_ADMIN", "GOVERNANCE_ADMIN").contains(caller.role()) || !caller.roomAllowed()) {
            return deny(traceId, caller, roomId, at, Denial.FORBIDDEN, null);
        }
        if (history == null) {
            return deny(traceId, caller, roomId, at, Denial.DEPENDENCY_UNAVAILABLE, null);
        }
        final Optional<SeatSnapshot> frame;
        try {
            frame = history.fetch(roomId, at, traceId);
        } catch (RuntimeException unavailable) {
            return deny(traceId, caller, roomId, at, Denial.DEPENDENCY_UNAVAILABLE, null);
        }
        if (frame.isEmpty()) {
            return deny(traceId, caller, roomId, at, Denial.NO_FRAME, null);
        }
        SeatSnapshot snapshot = frame.get();
        if (!roomId.equals(snapshot.roomId())) {
            return deny(traceId, caller, roomId, at, Denial.LAYOUT_CONFLICT, snapshot.layoutVersion());
        }
        final Optional<ReplayLayout> found;
        try {
            found = layouts.find(roomId, snapshot.layoutVersion(), traceId);
        } catch (RuntimeException unavailable) {
            return deny(traceId, caller, roomId, at, Denial.DEPENDENCY_UNAVAILABLE, snapshot.layoutVersion());
        }
        if (found.isEmpty()) {
            return deny(traceId, caller, roomId, at, Denial.LAYOUT_CONFLICT, snapshot.layoutVersion());
        }
        ReplayLayout layout = found.get();
        if (layout.version() != snapshot.layoutVersion()) {
            return deny(traceId, caller, roomId, at, Denial.LAYOUT_CONFLICT, snapshot.layoutVersion());
        }
        Map<String, SeatUpdate> states = new HashMap<>();
        for (SeatUpdate seat : snapshot.seats()) {
            states.put(seat.posId(), seat);
        }
        Set<String> layoutIds = new HashSet<>();
        layout.positions().forEach(position -> layoutIds.add(position.posId()));
        if (!layoutIds.equals(states.keySet())) {
            return deny(traceId, caller, roomId, at, Denial.LAYOUT_CONFLICT, snapshot.layoutVersion());
        }
        var seats = new ArrayList<ReplayPage.Seat>(layout.positions().size());
        for (ReplayLayout.Position position : layout.positions()) {
            SeatUpdate update = states.get(position.posId());
            seats.add(new ReplayPage.Seat(randomKey(), position.x(), position.y(), displayState(update)));
        }
        if (audit != null) {
            audit.record(traceId, caller, roomId, at, null, layout.version(), clock.instant());
        }
        return new ReplayPage(roomId, at, layout.version(), Source.REPLAY, ReplayPage.BANNER, seats);
    }

    private Denial deny(UUID traceId, Caller caller, String roomId, OffsetDateTime at, Denial denial,
                        Long layoutVersion) {
        if (audit != null) {
            audit.record(traceId, caller, roomId, at, denial, layoutVersion, clock.instant());
        }
        return denial;
    }

    private static DisplayState displayState(SeatUpdate update) {
        if (update == null || !update.valid() || update.state() == SeatState.UNKNOWN) {
            return DisplayState.UNCONFIRMED;
        }
        return switch (update.state()) {
            case AVAILABLE -> DisplayState.FREE;
            case OCCUPIED -> DisplayState.OCCUPIED;
            case RESERVED_BY_ITEM -> DisplayState.RESERVED_BY_ITEM;
            case UNKNOWN -> DisplayState.UNCONFIRMED;
        };
    }

    private static String randomKey() {
        byte[] random = new byte[12];
        RANDOM.nextBytes(random);
        return "r_" + Base64.getUrlEncoder().withoutPadding().encodeToString(random);
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}
