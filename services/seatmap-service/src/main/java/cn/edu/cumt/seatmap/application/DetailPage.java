package cn.edu.cumt.seatmap.application;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.HashSet;
import java.util.List;

/** 只序列化 Detail。pageId 单独写入响应头，内部位置标识不进入学生视图。 */
public record DetailPage(String pageId, Detail detail) implements SeatMapQuery.Result {
    public DetailPage {
        if (pageId == null || pageId.isBlank() || pageId.chars().anyMatch(Character::isISOControl)
                || detail == null) {
            throw new IllegalArgumentException("缺少页面标识或详情");
        }
    }

    public record Detail(Room room, long layoutVersion, String noticeSlot, Source source,
                         @JsonFormat(shape = JsonFormat.Shape.STRING) OffsetDateTime latestCaptureTime,
                         InvalidInfo invalid, boolean highlightFlag, List<Seat> seats) {
        public Detail {
            if (room == null || layoutVersion < 1 || noticeSlot == null || noticeSlot.isBlank()) {
                throw new IllegalArgumentException("教室、布局版本或公告时段无效");
            }
            if (seats == null || seats.isEmpty()) {
                throw new IllegalArgumentException("详情必须包含完整布局");
            }
            seats = List.copyOf(seats);
            var keys = new HashSet<String>();
            for (Seat seat : seats) {
                if (!keys.add(seat.seatKey())) {
                    throw new IllegalArgumentException("页面座位键重复");
                }
            }
        }
    }

    public record Room(String building, Integer floor, String roomNo) {
        public Room {
            if (floor != null && floor < 0) {
                throw new IllegalArgumentException("楼层不能为负数");
            }
        }
    }

    public record InvalidInfo(InvalidType type, @JsonFormat(shape = JsonFormat.Shape.STRING) OffsetDateTime since) {
        public InvalidInfo {
            if (type == null || since == null) {
                throw new IllegalArgumentException("失效类型和起始时刻必须同时提供");
            }
        }
    }

    public record Seat(String seatKey, BigDecimal x, BigDecimal y, DisplayState displayState,
                       @JsonInclude(JsonInclude.Include.NON_NULL) Boolean restricted) {
        public Seat {
            if (seatKey == null || seatKey.isBlank() || displayState == null) {
                throw new IllegalArgumentException("缺少座位键或展示状态");
            }
            x = coordinate(x);
            y = coordinate(y);
        }

        private static BigDecimal coordinate(BigDecimal value) {
            if (value == null || value.stripTrailingZeros().scale() > 6) {
                throw new IllegalArgumentException("座位坐标不能为空或超过六位小数");
            }
            return value.scale() > 6 ? value.setScale(6, java.math.RoundingMode.UNNECESSARY) : value;
        }
    }

    public enum DisplayState { FREE, OCCUPIED, UNCONFIRMED, RESERVED_BY_ITEM }
    public enum Source { SIMULATED, REPLAY, LIVE }
    public enum InvalidType { PAUSED, STREAM_LOST, INFERENCE_FAILED, STALE }
}
