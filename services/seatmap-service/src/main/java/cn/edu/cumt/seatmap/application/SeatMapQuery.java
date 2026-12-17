package cn.edu.cumt.seatmap.application;

import cn.edu.cumt.seatmap.domain.RoomEligibility;
import cn.edu.cumt.seatmap.domain.RoomSlot;

import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

public final class SeatMapQuery {
    /** 仅接收认证层核验后的角色、脱敏主体引用与对象授权结果。 */
    public record Caller(String role, String operatorRef, String sessionRef, boolean roomAllowed) {}

    public record Recommendation(String recommendId, String tideRuleVersion, String floorCostVersion) {}

    public interface EligibilityPort {
        Optional<RoomEligibility> lookup(RoomSlot requested, UUID traceId);
    }

    public interface SnapshotReader {
        Result read(Caller student, RoomEligibility eligible, Recommendation recommendation, UUID traceId);
    }

    public interface AccessAudit {
        void record(UUID traceId, Caller caller, String roomId, Denial denial, Instant occurredAt);
    }

    public sealed interface Result permits Denial, DetailPage {}

    public enum Denial implements Result {
        UNAUTHENTICATED(40101), FORBIDDEN(40301), ROOM_UNAVAILABLE(40302),
        LAYOUT_NOT_FOUND(40401), LAYOUT_CONFLICT(40901), DEPENDENCY_UNAVAILABLE(50301);

        public final int code;

        Denial(int code) {
            this.code = code;
        }
    }

    private final EligibilityPort eligibility;
    private final SnapshotReader snapshots;
    private final AccessAudit audit;
    private final Clock clock;

    public SeatMapQuery(EligibilityPort eligibility, SnapshotReader snapshots, AccessAudit audit, Clock clock) {
        this.eligibility = eligibility;
        this.snapshots = snapshots;
        this.audit = audit;
        this.clock = clock;
    }

    public Result query(Caller caller, RoomSlot requested, Recommendation recommendation, UUID traceId) {
        if (caller == null || caller.operatorRef() == null || caller.operatorRef().isBlank()
                || caller.sessionRef() == null || caller.sessionRef().isBlank()
                || caller.role() == null || caller.role().isBlank()) {
            return deny(traceId, null, requested, Denial.UNAUTHENTICATED);
        }
        if (!"STUDENT".equals(caller.role()) || !caller.roomAllowed()) {
            return deny(traceId, caller, requested, Denial.FORBIDDEN);
        }
        // 先查权威资格再读图。不能在远程调用前取时间，也不能复用上次请求的准入结论。
        var decision = eligibility.lookup(requested, traceId);
        if (decision.isEmpty() || !decision.get().permits(requested, clock.instant())) {
            return deny(traceId, caller, requested, Denial.ROOM_UNAVAILABLE);
        }
        Result result = snapshots.read(caller, decision.get(), recommendation, traceId);
        return result instanceof Denial failure ? deny(traceId, caller, requested, failure) : result;
    }

    private Denial deny(UUID traceId, Caller caller, RoomSlot request, Denial denial) {
        audit.record(traceId, caller, request.roomId(), denial, clock.instant());
        return denial;
    }
}
