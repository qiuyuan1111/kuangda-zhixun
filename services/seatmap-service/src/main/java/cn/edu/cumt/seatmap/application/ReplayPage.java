package cn.edu.cumt.seatmap.application;

import cn.edu.cumt.seatmap.application.DetailPage.DisplayState;
import cn.edu.cumt.seatmap.application.DetailPage.Source;
import com.fasterxml.jackson.annotation.JsonFormat;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** IF-D-03 历史回放视图；每个位置使用仅本次回放有效的随机键。 */
public record ReplayPage(String roomId, @JsonFormat(shape = JsonFormat.Shape.STRING) OffsetDateTime at,
                         long layoutVersion, Source source, String replayBanner, List<Seat> seats)
        implements SeatMapReplay.Result {
    public static final String BANNER = "历史回放（非当前状态）";

    public ReplayPage {
        if (roomId == null || roomId.isBlank() || roomId.codePointCount(0, roomId.length()) > 64
                || at == null || layoutVersion < 1 || layoutVersion > 0xffff_ffffL
                || source != Source.REPLAY || !BANNER.equals(replayBanner)
                || seats == null || seats.isEmpty()) {
            throw new IllegalArgumentException("回放页面无效");
        }
        seats = List.copyOf(seats);
        Set<String> keys = new HashSet<>();
        for (Seat seat : seats) {
            if (!keys.add(seat.seatKey())) {
                throw new IllegalArgumentException("回放键重复");
            }
        }
    }

    public record Seat(String seatKey, BigDecimal x, BigDecimal y, DisplayState displayState) {
        public Seat {
            if (seatKey == null || seatKey.isBlank() || seatKey.chars().anyMatch(Character::isISOControl)
                    || displayState == null || x == null || y == null) {
                throw new IllegalArgumentException("回放座位无效");
            }
            x = coordinate(x);
            y = coordinate(y);
        }

        private static BigDecimal coordinate(BigDecimal value) {
            BigDecimal normalized = value.stripTrailingZeros();
            if (normalized.scale() < 0) {
                normalized = normalized.setScale(0);
            }
            if (normalized.scale() > 6) {
                throw new IllegalArgumentException("回放坐标无效");
            }
            return normalized;
        }
    }
}
