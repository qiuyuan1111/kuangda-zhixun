package cn.edu.cumt.seatmap.infrastructure;

import cn.edu.cumt.seatmap.application.ReplayLayout;
import cn.edu.cumt.seatmap.application.SeatMapReplay.LayoutLookup;
import cn.edu.cumt.seatmap.domain.PublishedLayout;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DataRetrievalFailureException;
import org.springframework.jdbc.core.JdbcOperations;

import java.util.Optional;
import java.util.UUID;

/** 优先读取 D 库已保存的历史版本坐标；缺失时只读回查 IF-A-03，不安装或切换实时指针。 */
public final class ReplayLayouts implements LayoutLookup {
    private final JdbcOperations jdbc;
    private final ResourceCatalog catalog;

    public ReplayLayouts(JdbcOperations jdbc, ResourceCatalog catalog) {
        this.jdbc = jdbc;
        this.catalog = catalog;
    }

    @Override
    public Optional<ReplayLayout> find(String roomId, long version, UUID traceId) {
        var capacity = jdbc.query("SELECT capacity FROM layout_projection WHERE room_id = ? AND layout_version = ?",
                (rs, row) -> rs.getInt(1), roomId, version);
        if (!capacity.isEmpty()) {
            int expected = capacity.getFirst();
            var positions = jdbc.query("""
                    SELECT pos_id, x, y FROM layout_position
                     WHERE room_id = ? AND layout_version = ? ORDER BY pos_id
                    """, (rs, row) -> new ReplayLayout.Position(rs.getString(1), rs.getBigDecimal(2),
                    rs.getBigDecimal(3)), roomId, version);
            if (expected < 1 || positions.size() != expected) {
                throw new DataIntegrityViolationException("历史布局副本不完整");
            }
            try {
                return Optional.of(new ReplayLayout(version, positions));
            } catch (IllegalArgumentException malformed) {
                throw new DataIntegrityViolationException("历史布局副本无效");
            }
        }
        PublishedLayout fetched = catalog.fetch(roomId, version, traceId);
        if (fetched == null) {
            return Optional.empty();
        }
        if (fetched.version() != version || !roomId.equals(fetched.roomId())) {
            throw new DataRetrievalFailureException("A 历史布局版本不匹配");
        }
        var positions = fetched.positions().stream()
                .map(position -> new ReplayLayout.Position(position.posId(), position.x(), position.y()))
                .toList();
        return Optional.of(new ReplayLayout(version, positions));
    }
}
