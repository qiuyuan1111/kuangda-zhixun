package cn.edu.cumt.seatmap.application;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.Map;

/** 页面签发时的最小快照水位，仅存于页面映射内，用于订阅时补齐快照后的差异。 */
public record PageSnapshot(DetailPage.Source source, OffsetDateTime latestCaptureTime,
                           DetailPage.InvalidInfo invalid, Map<String, SeatState> seats) {
    public record SeatState(DetailPage.DisplayState displayState, Boolean restricted) {
        public SeatState {
            if (displayState == null) {
                throw new IllegalArgumentException("快照座位缺少展示状态");
            }
        }
    }

    public PageSnapshot {
        if ((source == null) != (latestCaptureTime == null)) {
            throw new IllegalArgumentException("快照来源与采集时间必须同时提供");
        }
        if (latestCaptureTime != null) {
            latestCaptureTime = latestCaptureTime.withOffsetSameInstant(ZoneOffset.UTC);
        }
        if (seats == null || seats.isEmpty()) {
            throw new IllegalArgumentException("快照必须包含全部座位");
        }
        var copy = new LinkedHashMap<String, SeatState>();
        for (var entry : seats.entrySet()) {
            String key = entry.getKey();
            SeatState state = entry.getValue();
            if (key == null || key.isBlank() || state == null) {
                throw new IllegalArgumentException("快照座位键或状态无效");
            }
            copy.put(key, state);
        }
        seats = Map.copyOf(copy);
    }
}
