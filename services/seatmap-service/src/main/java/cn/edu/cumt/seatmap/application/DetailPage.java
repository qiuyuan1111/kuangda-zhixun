package cn.edu.cumt.seatmap.application;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;

/** 只序列化 Detail。pageId 单独写入响应头，内部位置标识不进入学生视图。 */
public record DetailPage(String pageId, Detail detail) implements SeatMapQuery.Result {
    public DetailPage {
        if (pageId == null || pageId.isBlank() || detail == null) {
            throw new IllegalArgumentException("缺少页面标识或详情");
        }
    }

    public record Detail(Room room, long layoutVersion, String noticeSlot, Source source,
                         @JsonFormat(shape = JsonFormat.Shape.STRING) OffsetDateTime latestCaptureTime,
                         InvalidInfo invalid, boolean highlightFlag, List<Seat> seats) {
        public Detail {
            seats = List.copyOf(seats);
            if (seats.isEmpty()) {
                throw new IllegalArgumentException("详情必须包含完整布局");
            }
        }
    }

    public record Room(String building, Integer floor, String roomNo) {}

    public record InvalidInfo(InvalidType type, @JsonFormat(shape = JsonFormat.Shape.STRING) OffsetDateTime since) {}

    public record Seat(String seatKey, BigDecimal x, BigDecimal y, DisplayState displayState,
                       @JsonInclude(JsonInclude.Include.NON_NULL) Boolean restricted) {}

    public enum DisplayState { FREE, OCCUPIED, UNCONFIRMED, RESERVED_BY_ITEM }
    public enum Source { SIMULATED, REPLAY, LIVE }
    public enum InvalidType { PAUSED, STREAM_LOST, INFERENCE_FAILED, STALE }
}
