package cn.edu.cumt.campus.governance.infrastructure.persistence;

import cn.edu.cumt.campus.governance.domain.TicketRelation;
import cn.edu.cumt.campus.governance.domain.port.RelationRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

/**
 * 基于 JdbcTemplate 的工单关联持久化实现。
 */
@Repository
public class JdbcRelationRepository implements RelationRepository {

    private static final String RELATION_COLUMNS = """
            relation_id, ticket_no, related_ticket_no, relation_type, relation_status, reason,
            operator_id, created_at, confirmed_at
            """;

    private static final RowMapper<TicketRelation> RELATION_MAPPER = (rs, rowNum) -> new TicketRelation(
            rs.getLong("relation_id"),
            rs.getString("ticket_no"),
            rs.getString("related_ticket_no"),
            rs.getString("relation_type"),
            rs.getString("relation_status"),
            rs.getString("reason"),
            rs.getString("operator_id"),
            instant(rs.getObject("created_at", LocalDateTime.class)),
            instant(rs.getObject("confirmed_at", LocalDateTime.class)));

    private final JdbcTemplate jdbcTemplate;

    /**
     * 创建 {@link JdbcRelationRepository} 实例并注入所需依赖。
     *
     * @param jdbcTemplate 入参 {@code jdbcTemplate}
     */
    public JdbcRelationRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * 查询满足同教室、同布局、同位置、同类型且时间窗内的候选工单。
     *
     * @param ticketNo 工单号
     * @param roomId 教室标识
     * @param layoutVersion 布局版本号
     * @param posId 座位内部位置标识（仅内部使用）
     * @param problemType 入参 {@code problemType}
     * @param from 范围起始时间（UTC）
     * @param to 范围结束时间（UTC）
     * @return 处理结果或查询结果
     */
    @Override
    public List<String> findCandidateTicketNos(
            String ticketNo,
            String roomId,
            long layoutVersion,
            String posId,
            String problemType,
            Instant from,
            Instant to
    ) {
        return jdbcTemplate.query("""
                        SELECT ticket_no
                        FROM feedback_ticket
                        WHERE ticket_no <> ?
                          AND room_id = ?
                          AND layout_version = ?
                          AND pos_id = ?
                          AND problem_type = ?
                          AND created_at >= ?
                          AND created_at <= ?
                        ORDER BY ticket_no ASC
                        """,
                (rs, rowNum) -> rs.getString("ticket_no"),
                ticketNo, roomId, layoutVersion, posId, problemType,
                toUtcDateTime(from), toUtcDateTime(to));
    }

    /**
     * 幂等写入待处置的工单关联记录。
     *
     * @param ticketNo 工单号
     * @param relatedTicketNo 入参 {@code relatedTicketNo}
     * @param relationType 入参 {@code relationType}
     * @param reason 原因说明
     * @param createdAt 创建时间
     */
    @Override
    public void insertPendingIfAbsent(
            String ticketNo,
            String relatedTicketNo,
            String relationType,
            String reason,
            Instant createdAt
    ) {
        jdbcTemplate.update("""
                        INSERT INTO ticket_relation
                            (ticket_no, related_ticket_no, relation_type, relation_status, reason, created_at)
                        SELECT ?, ?, ?, 'PENDING', ?, ?
                        WHERE NOT EXISTS (
                            SELECT 1 FROM ticket_relation WHERE ticket_no = ? AND related_ticket_no = ?
                        )
                        """,
                ticketNo, relatedTicketNo, relationType, reason, toUtcDateTime(createdAt),
                ticketNo, relatedTicketNo);
    }

    /**
     * 查询指定工单的全部关联记录。
     *
     * @param ticketNo 工单号
     * @return 处理结果或查询结果
     */
    @Override
    public List<TicketRelation> findRelationsForTicket(String ticketNo) {
        return jdbcTemplate.query(
                "SELECT " + RELATION_COLUMNS
                        + " FROM ticket_relation WHERE ticket_no = ? OR related_ticket_no = ?"
                        + " ORDER BY relation_id ASC",
                RELATION_MAPPER,
                ticketNo, ticketNo);
    }

    /**
     * 加锁查询指定关联记录以执行处置。
     *
     * @param relationId 关联记录编号
     * @return 处理结果或查询结果
     */
    @Override
    public Optional<TicketRelation> findRelationForUpdate(long relationId) {
        List<TicketRelation> rows = jdbcTemplate.query(
                "SELECT " + RELATION_COLUMNS + " FROM ticket_relation WHERE relation_id = ? FOR UPDATE",
                RELATION_MAPPER,
                relationId);
        return rows.stream().findFirst();
    }

    /**
     * 按待处置条件更新关联状态并记录处置人。
     *
     * @param relationId 关联记录编号
     * @param status 状态过滤条件
     * @param operatorId 操作人用户标识
     * @param confirmedAt 入参 {@code confirmedAt}
     * @return 处理结果或查询结果
     */
    @Override
    public boolean decideRelation(long relationId, String status, String operatorId, Instant confirmedAt) {
        int rows = jdbcTemplate.update("""
                        UPDATE ticket_relation
                        SET relation_status = ?, operator_id = ?, confirmed_at = ?
                        WHERE relation_id = ? AND relation_status = 'PENDING'
                        """,
                status, operatorId, toUtcDateTime(confirmedAt), relationId);
        return rows == 1;
    }

    private static Instant instant(LocalDateTime value) {
        return value == null ? null : value.toInstant(ZoneOffset.UTC);
    }

    private static LocalDateTime toUtcDateTime(Instant instant) {
        return LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
    }
}
