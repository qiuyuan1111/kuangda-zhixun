package cn.edu.cumt.campus.search.domain.model;

import java.time.Instant;
import java.util.List;

/**
 * B IF-B-02 教室最新状态快照。
 */
public record MonitorFrame(
        String roomId,
        Integer layoutVersion,
        Instant captureTime,
        List<SeatState> seats
) {
}
