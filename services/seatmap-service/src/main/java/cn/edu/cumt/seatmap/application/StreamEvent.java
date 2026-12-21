package cn.edu.cumt.seatmap.application;

import cn.edu.cumt.seatmap.application.DetailPage.DisplayState;
import cn.edu.cumt.seatmap.application.DetailPage.InvalidInfo;
import cn.edu.cumt.seatmap.application.DetailPage.Source;
import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HashSet;
import java.util.List;

/** IF-D-02 冻结的五类事件载荷，字段白名单与 module-d.yaml x-sse-events 一致。 */
public sealed interface StreamEvent
        permits StreamEvent.State, StreamEvent.Invalid, StreamEvent.Restriction, StreamEvent.Closed, StreamEvent.Layout {

    record SeatState(String seatKey, DisplayState displayState) {
        public SeatState {
            if (seatKey == null || seatKey.isBlank() || displayState == null) {
                throw new IllegalArgumentException("状态项缺少座位键或展示状态");
            }
        }
    }

    record State(long layoutVersion, Source source,
                 @JsonFormat(shape = JsonFormat.Shape.STRING) OffsetDateTime latestCaptureTime,
                 List<SeatState> seats) implements StreamEvent {
        public State {
            if (layoutVersion < 1 || layoutVersion > 0xffff_ffffL) {
                throw new IllegalArgumentException("布局版本无效");
            }
            if (source == null || latestCaptureTime == null || seats == null) {
                throw new IllegalArgumentException("状态事件缺少来源、采集时间或座位列表");
            }
            latestCaptureTime = latestCaptureTime.withOffsetSameInstant(ZoneOffset.UTC);
            var keys = new HashSet<String>();
            for (SeatState seat : seats) {
                if (seat == null || !keys.add(seat.seatKey())) {
                    throw new IllegalArgumentException("状态事件座位项为空或重复");
                }
            }
            seats = List.copyOf(seats);
        }
    }

    record Invalid(long layoutVersion, InvalidInfo invalid, List<String> seatKeys) implements StreamEvent {
        public Invalid {
            if (layoutVersion < 1 || layoutVersion > 0xffff_ffffL) {
                throw new IllegalArgumentException("布局版本无效");
            }
            if (invalid == null || seatKeys == null || seatKeys.isEmpty()) {
                throw new IllegalArgumentException("失效事件缺少原因或受影响座位");
            }
            invalid = new InvalidInfo(invalid.type(), invalid.since().withOffsetSameInstant(ZoneOffset.UTC));
            var keys = new HashSet<String>();
            for (String key : seatKeys) {
                if (key == null || key.isBlank() || !keys.add(key)) {
                    throw new IllegalArgumentException("失效事件座位键无效或重复");
                }
            }
            seatKeys = List.copyOf(seatKeys);
        }
    }

    record Restriction(long layoutVersion, String seatKey,
                       @JsonInclude(JsonInclude.Include.NON_NULL) Boolean restricted) implements StreamEvent {
        public Restriction {
            if (layoutVersion < 1 || layoutVersion > 0xffff_ffffL) {
                throw new IllegalArgumentException("布局版本无效");
            }
            if (seatKey == null || seatKey.isBlank()) {
                throw new IllegalArgumentException("限制事件缺少座位键");
            }
        }
    }

    record Closed(int code, String message) implements StreamEvent {
        public static final int UNAVAILABLE_CODE = 40302;

        public Closed {
            if (code != UNAVAILABLE_CODE || message == null || message.isBlank()) {
                throw new IllegalArgumentException("关闭事件仅支持已确认教室不可用");
            }
        }
    }

    record Layout(long layoutVersion) implements StreamEvent {
        public Layout {
            if (layoutVersion < 1 || layoutVersion > 0xffff_ffffL) {
                throw new IllegalArgumentException("布局版本无效");
            }
        }
    }
}
