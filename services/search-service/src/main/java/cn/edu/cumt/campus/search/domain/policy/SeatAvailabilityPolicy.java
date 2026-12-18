package cn.edu.cumt.campus.search.domain.policy;

import cn.edu.cumt.campus.search.domain.model.MonitorFrame;
import cn.edu.cumt.campus.search.domain.model.RestrictionItem;
import cn.edu.cumt.campus.search.domain.model.RestrictionSnapshot;
import cn.edu.cumt.campus.search.domain.model.SeatEvaluation;
import cn.edu.cumt.campus.search.domain.model.SeatState;
import cn.edu.cumt.campus.search.domain.model.StaleState;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;

/**
 * FR-C-003 / BR-C-003：可推荐空座 = B 有效且 AVAILABLE、且 E 未暂停推荐的座位。
 * 未知不折算为 0；监测缺失/超龄/全部无效/限制快照不可读时 recommendableFree=null。
 */
public final class SeatAvailabilityPolicy {

    private static final ZoneId CAMPUS_ZONE = ZoneId.of("Asia/Shanghai");

    private SeatAvailabilityPolicy() {
    }

    public static SeatEvaluation evaluate(MonitorFrame frame,
                                          RestrictionSnapshot restrictions,
                                          boolean restrictionsUnavailable,
                                          Instant now,
                                          Duration freshThreshold) {
        if (frame == null) {
            return SeatEvaluation.unknown(null, "NO_MONITOR_SNAPSHOT");
        }
        Instant capture = frame.captureTime();
        if (capture == null) {
            return SeatEvaluation.unknown(null, "MONITOR_CAPTURE_MISSING");
        }
        OffsetDateTime captureTime = capture.atZone(CAMPUS_ZONE).toOffsetDateTime();
        Duration age = Duration.between(capture, now);
        if (age.isNegative() || age.compareTo(freshThreshold) > 0) {
            return SeatEvaluation.expired(captureTime, "MONITOR_EXPIRED");
        }
        if (frame.seats() == null || frame.seats().isEmpty()) {
            return SeatEvaluation.expired(captureTime, "MONITOR_EMPTY");
        }
        boolean anyValid = frame.seats().stream().filter(Objects::nonNull).anyMatch(SeatState::valid);
        if (!anyValid) {
            return SeatEvaluation.expired(captureTime, "MONITOR_INVALID");
        }
        boolean anyKnownState = false;
        for (SeatState seat : frame.seats()) {
            if (seat == null || !seat.valid()) {
                continue;
            }
            if (SeatState.AVAILABLE.equals(seat.state())
                    || SeatState.OCCUPIED.equals(seat.state())
                    || SeatState.RESERVED_BY_ITEM.equals(seat.state())) {
                anyKnownState = true;
                break;
            }
        }
        if (!anyKnownState) {
            // B 可能产出 valid=true 但全部 state=UNKNOWN 的帧：无可判定座位即未知，不得折算为 0。
            return SeatEvaluation.unknown(captureTime, "SEAT_STATE_UNKNOWN");
        }
        if (restrictionsUnavailable || restrictions == null) {
            return SeatEvaluation.unknown(captureTime, "RESTRICTION_UNAVAILABLE");
        }
        if (!Objects.equals(frame.layoutVersion(), restrictions.layoutVersion())) {
            return SeatEvaluation.unknown(captureTime, "RESTRICTION_LAYOUT_MISMATCH");
        }
        Set<String> restrictedPosIds = new HashSet<>();
        if (restrictions.items() != null) {
            for (RestrictionItem item : restrictions.items()) {
                if (item != null && item.restricted() && item.posId() != null) {
                    restrictedPosIds.add(item.posId());
                }
            }
        }
        int free = 0;
        for (SeatState seat : frame.seats()) {
            if (seat == null || !seat.valid()) {
                continue;
            }
            if (SeatState.AVAILABLE.equals(seat.state())
                    && seat.posId() != null
                    && !restrictedPosIds.contains(seat.posId())) {
                free++;
            }
        }
        return new SeatEvaluation(free, StaleState.FRESH, captureTime, null);
    }
}
