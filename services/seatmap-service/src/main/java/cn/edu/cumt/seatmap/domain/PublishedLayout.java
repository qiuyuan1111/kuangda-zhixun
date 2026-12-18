package cn.edu.cumt.seatmap.domain;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** IF-A-03 的完整版本。只有 D 库能无损表示且位置一一对应时才可切换。 */
public record PublishedLayout(String roomId, long version, int capacity, int gridRows, int gridCols,
                              Instant publishedAt, List<Position> positions) {
    public PublishedLayout {
        positions = List.copyOf(positions);
        if (roomId == null || roomId.isBlank() || version < 1 || version > 0xffff_ffffL
                || capacity < 1 || capacity != positions.size() || gridRows < 1 || gridCols < 1) {
            throw new IllegalArgumentException("布局版本或容量无效");
        }
        publishedAt = publishedAt.truncatedTo(ChronoUnit.MILLIS);
        Set<String> ids = new HashSet<>();
        Set<Grid> cells = new HashSet<>();
        Set<Point> points = new HashSet<>();
        for (Position p : positions) {
            if (p.row > gridRows || p.col > gridCols || !ids.add(p.posId)
                    || !cells.add(new Grid(p.row, p.col)) || !points.add(new Point(p.x, p.y))) {
                throw new IllegalArgumentException("布局位置重复或越界");
            }
        }
    }

    private record Grid(int row, int col) {}
    private record Point(BigDecimal x, BigDecimal y) {}

    public record Position(String posId, int row, int col, BigDecimal x, BigDecimal y) {
        public Position {
            if (posId == null || posId.isBlank() || posId.codePointCount(0, posId.length()) > 64
                    || row < 1 || col < 1 || row > 65535 || col > 65535) {
                throw new IllegalArgumentException("位置标识或行列无效");
            }
            x = coordinate(x);
            y = coordinate(y);
        }

        private static BigDecimal coordinate(BigDecimal value) {
            if (value == null || value.precision() - (long) value.scale() > 8 || value.scale() > 6) {
                throw new IllegalArgumentException("坐标超出 DECIMAL(14,6)");
            }
            return value.setScale(6, RoundingMode.UNNECESSARY);
        }
    }
}
