package cn.edu.cumt.campus.governance.infrastructure.persistence;

import cn.edu.cumt.campus.governance.domain.port.StatisticsRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 基于 JdbcTemplate 的工单分组统计实现。
 */
@Repository
public class JdbcStatisticsRepository implements StatisticsRepository {

    private final JdbcTemplate jdbcTemplate;

    /**
     * 创建 {@link JdbcStatisticsRepository} 实例并注入所需依赖。
     *
     * @param jdbcTemplate 入参 {@code jdbcTemplate}
     */
    public JdbcStatisticsRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * 按指定列分组统计工单数量。
     *
     * @param column 入参 {@code column}
     * @param roomId 教室标识
     * @param from 范围起始时间（UTC）
     * @param to 范围结束时间（UTC）
     * @return 处理结果或查询结果
     */
    @Override
    public Map<String, Long> countTicketsGroupedBy(String column, String roomId, Instant from, Instant to) {
        List<Object> args = new ArrayList<>();
        StringBuilder where = new StringBuilder(" WHERE 1=1");
        appendFilters(where, args, roomId, from, to);
        String sql = "SELECT " + column + " AS group_key, COUNT(*) AS group_count FROM feedback_ticket"
                + where + " GROUP BY " + column + " ORDER BY " + column + " ASC";
        List<Map.Entry<String, Long>> rows = jdbcTemplate.query(
                sql,
                (rs, rowNum) -> Map.entry(rs.getString("group_key"), rs.getLong("group_count")),
                args.toArray());
        Map<String, Long> result = new LinkedHashMap<>();
        for (Map.Entry<String, Long> row : rows) {
            result.put(row.getKey(), row.getValue());
        }
        return result;
    }

    /**
     * 统计范围内工单总数。
     *
     * @param roomId 教室标识
     * @param from 范围起始时间（UTC）
     * @param to 范围结束时间（UTC）
     * @return 处理结果或查询结果
     */
    @Override
    public long countTickets(String roomId, Instant from, Instant to) {
        List<Object> args = new ArrayList<>();
        StringBuilder where = new StringBuilder(" WHERE 1=1");
        appendFilters(where, args, roomId, from, to);
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM feedback_ticket" + where, Long.class, args.toArray());
        return count == null ? 0L : count;
    }

    private static void appendFilters(StringBuilder where, List<Object> args, String roomId, Instant from, Instant to) {
        if (roomId != null) {
            where.append(" AND room_id = ?");
            args.add(roomId);
        }
        if (from != null) {
            where.append(" AND created_at >= ?");
            args.add(toUtcDateTime(from));
        }
        if (to != null) {
            where.append(" AND created_at <= ?");
            args.add(toUtcDateTime(to));
        }
    }

    private static LocalDateTime toUtcDateTime(Instant instant) {
        return LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
    }
}
