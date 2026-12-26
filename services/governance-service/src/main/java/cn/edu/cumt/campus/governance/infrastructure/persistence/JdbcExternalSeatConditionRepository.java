package cn.edu.cumt.campus.governance.infrastructure.persistence;

import cn.edu.cumt.campus.governance.domain.RestrictionCaseRow;
import cn.edu.cumt.campus.governance.domain.port.ExternalSeatConditionRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

/**
 * 基于 JdbcTemplate 的故障项查询实现。
 */
@Repository
public class JdbcExternalSeatConditionRepository implements ExternalSeatConditionRepository {

    private static final String CASE_COLUMNS = """
            condition_id, ticket_no, room_id, layout_version, pos_id, fault_type, reason,
            restricted, verifier_id, verified_at, repair_confirmed_by, repaired_at, version
            """;

    private static final RowMapper<RestrictionCaseRow> CASE_MAPPER = (rs, rowNum) -> new RestrictionCaseRow(
            rs.getString("condition_id"),
            rs.getString("ticket_no"),
            rs.getString("room_id"),
            rs.getLong("layout_version"),
            rs.getString("pos_id"),
            rs.getString("fault_type"),
            rs.getString("reason"),
            rs.getBoolean("restricted"),
            rs.getString("verifier_id"),
            instant(rs, "verified_at"),
            rs.getString("repair_confirmed_by"),
            instant(rs, "repaired_at"),
            rs.getLong("version"));

    private final JdbcTemplate jdbcTemplate;

    /**
     * 创建 {@link JdbcExternalSeatConditionRepository} 实例并注入所需依赖。
     *
     * @param jdbcTemplate 入参 {@code jdbcTemplate}
     */
    public JdbcExternalSeatConditionRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * 查询指定教室全部已核实故障项（含已修复）。
     *
     * @param roomId 教室标识
     * @return 处理结果或查询结果
     */
    @Override
    public List<RestrictionCaseRow> findCasesByRoom(String roomId) {
        return jdbcTemplate.query(
                "SELECT " + CASE_COLUMNS
                        + " FROM seat_restriction_case WHERE room_id = ?"
                        + " ORDER BY verified_at ASC, condition_id ASC",
                CASE_MAPPER,
                roomId);
    }

    /**
     * 按故障项编号查询故障项记录。
     *
     * @param conditionId 故障项编号
     * @return 处理结果或查询结果
     */
    @Override
    public Optional<RestrictionCaseRow> findCase(String conditionId) {
        return jdbcTemplate.query(
                "SELECT " + CASE_COLUMNS + " FROM seat_restriction_case WHERE condition_id = ?",
                CASE_MAPPER,
                conditionId).stream().findFirst();
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp value = rs.getTimestamp(column);
        return value == null ? null : value.toLocalDateTime().toInstant(ZoneOffset.UTC);
    }
}
