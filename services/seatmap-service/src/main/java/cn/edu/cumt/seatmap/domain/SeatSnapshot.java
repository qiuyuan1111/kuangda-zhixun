package cn.edu.cumt.seatmap.domain;

import cn.edu.cumt.seatmap.domain.ProjectionEvent.SeatUpdate;
import cn.edu.cumt.seatmap.domain.ProjectionEvent.Source;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** IF-B-02 最近状态帧，仅用于漏收事件/启动时回查对账，不写 inbox_event。 */
public record SeatSnapshot(String roomId, long layoutVersion, String cameraId, String sessionId,
                           Instant captureTime, Instant publishTime, Source source, String modelVersion,
                           List<SeatUpdate> seats) {
    public SeatSnapshot {
        if (layoutVersion < 1 || layoutVersion > 0xffff_ffffL || captureTime == null || publishTime == null
                || publishTime.isBefore(captureTime) || source == null || seats == null || seats.isEmpty()) {
            throw new IllegalArgumentException("最新状态字段无效");
        }
        text(roomId, 64, "roomId");
        text(cameraId, 64, "cameraId");
        text(sessionId, 64, "sessionId");
        text(modelVersion, 64, "modelVersion");
        captureTime = captureTime.truncatedTo(ChronoUnit.MILLIS);
        publishTime = publishTime.truncatedTo(ChronoUnit.MILLIS);
        seats = List.copyOf(seats);
        Set<String> ids = new HashSet<>();
        for (SeatUpdate seat : seats) {
            if (!ids.add(seat.posId())) {
                throw new IllegalArgumentException("最新状态包含重复位置");
            }
        }
    }

    private static void text(String value, int max, String name) {
        if (value == null || value.isBlank() || value.codePointCount(0, value.length()) > max) {
            throw new IllegalArgumentException(name + " 无效");
        }
    }
}
