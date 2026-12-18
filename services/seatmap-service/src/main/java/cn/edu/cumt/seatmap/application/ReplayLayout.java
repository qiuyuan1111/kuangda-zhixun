package cn.edu.cumt.seatmap.application;

import java.math.BigDecimal;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** 历史回放使用的布局几何；不改变 layout_head 或实时投影。 */
public record ReplayLayout(long version, List<Position> positions) {
    public record Position(String posId, BigDecimal x, BigDecimal y) {
        public Position {
            if (posId == null || posId.isBlank() || posId.codePointCount(0, posId.length()) > 64
                    || x == null || y == null) {
                throw new IllegalArgumentException("历史位置无效");
            }
            x = coordinate(x);
            y = coordinate(y);
        }

        private static BigDecimal coordinate(BigDecimal value) {
            BigDecimal normalized = value.stripTrailingZeros();
            if (normalized.scale() < 0) {
                normalized = normalized.setScale(0);
            }
            if (normalized.scale() > 6 || normalized.precision() - (long) normalized.scale() > 8) {
                throw new IllegalArgumentException("历史坐标无效");
            }
            return normalized;
        }
    }

    public ReplayLayout {
        if (version < 1 || version > 0xffff_ffffL || positions == null || positions.isEmpty()) {
            throw new IllegalArgumentException("历史布局无效");
        }
        positions = List.copyOf(positions);
        Set<String> ids = new HashSet<>();
        for (Position position : positions) {
            if (!ids.add(position.posId())) {
                throw new IllegalArgumentException("历史布局位置重复");
            }
        }
    }
}
