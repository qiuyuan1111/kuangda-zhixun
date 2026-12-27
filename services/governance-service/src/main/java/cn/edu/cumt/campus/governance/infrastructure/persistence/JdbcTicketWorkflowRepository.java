package cn.edu.cumt.campus.governance.infrastructure.persistence;

import cn.edu.cumt.campus.governance.domain.AdminTicket;
import cn.edu.cumt.campus.governance.domain.AdminTicketPage;
import cn.edu.cumt.campus.governance.domain.AdminTicketSummary;
import cn.edu.cumt.campus.governance.domain.RestrictionCaseRow;
import cn.edu.cumt.campus.governance.domain.RestrictionItem;
import cn.edu.cumt.campus.governance.domain.RestrictionRow;
import cn.edu.cumt.campus.governance.domain.RestrictionSnapshotData;
import cn.edu.cumt.campus.governance.domain.RestrictionSnapshotState;
import cn.edu.cumt.campus.governance.domain.StoredIdempotency;
import cn.edu.cumt.campus.governance.domain.TicketAuditItem;
import cn.edu.cumt.campus.governance.domain.TicketEvidenceItem;
import cn.edu.cumt.campus.governance.domain.TicketTransferRow;
import cn.edu.cumt.campus.governance.domain.port.TicketWorkflowRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * 基于 JdbcTemplate 的工单流转与限制/故障项/移交持久化实现。
 */
@Repository
public class JdbcTicketWorkflowRepository implements TicketWorkflowRepository {

    private static final String TICKET_COLUMNS = """
            ticket_no, student_id, room_id, layout_version, pos_id, problem_type, description, ticket_status,
            observed_at, source, handler_id, affects_use, conclusion, close_reason, verified_at, closed_at,
            created_at, updated_at, version, trace_id
            """;

    private static final RowMapper<AdminTicket> TICKET_MAPPER = (rs, rowNum) -> new AdminTicket(
            rs.getString("ticket_no"),
            rs.getString("student_id"),
            rs.getString("room_id"),
            rs.getLong("layout_version"),
            rs.getString("pos_id"),
            rs.getString("problem_type"),
            rs.getString("description"),
            rs.getString("ticket_status"),
            instant(rs, "observed_at"),
            rs.getString("source"),
            rs.getString("handler_id"),
            nullableBoolean(rs, "affects_use"),
            rs.getString("conclusion"),
            rs.getString("close_reason"),
            instant(rs, "verified_at"),
            instant(rs, "closed_at"),
            instant(rs, "created_at"),
            instant(rs, "updated_at"),
            rs.getLong("version"),
            rs.getString("trace_id"));

    private final JdbcTemplate jdbcTemplate;

    /**
     * 创建 {@link JdbcTicketWorkflowRepository} 实例并注入所需依赖。
     *
     * @param jdbcTemplate 入参 {@code jdbcTemplate}
     */
    public JdbcTicketWorkflowRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * 按工单号查询工单。
     *
     * @param ticketNo 工单号
     * @return 处理结果或查询结果
     */
    @Override
    public Optional<AdminTicket> findTicket(String ticketNo) {
        List<AdminTicket> tickets = jdbcTemplate.query(
                "SELECT " + TICKET_COLUMNS + " FROM feedback_ticket WHERE ticket_no = ?",
                TICKET_MAPPER,
                ticketNo);
        return tickets.stream().findFirst();
    }

    /**
     * 按工单号加锁查询工单以执行状态流转。
     *
     * @param ticketNo 工单号
     * @return 处理结果或查询结果
     */
    @Override
    public Optional<AdminTicket> findTicketForUpdate(String ticketNo) {
        List<AdminTicket> tickets = jdbcTemplate.query(
                "SELECT " + TICKET_COLUMNS + " FROM feedback_ticket WHERE ticket_no = ? FOR UPDATE",
                TICKET_MAPPER,
                ticketNo);
        return tickets.stream().findFirst();
    }

    /**
     * 按分页与过滤条件查询管理员工单。
     *
     * @param roomId 教室标识
     * @param status 状态过滤条件
     * @param type 问题类型过滤条件
     * @param page 页码（从 1 开始，默认 1）
     * @param pageSize 每页条数（默认 20，最大 100）
     * @return 处理结果或查询结果
     */
    @Override
    public AdminTicketPage searchTickets(String roomId, String status, String type, int page, int pageSize) {
        StringBuilder where = new StringBuilder(" FROM feedback_ticket WHERE 1=1");
        List<Object> args = new ArrayList<>();
        if (roomId != null) {
            where.append(" AND room_id = ?");
            args.add(roomId);
        }
        if (status != null) {
            where.append(" AND ticket_status = ?");
            args.add(status);
        }
        if (type != null) {
            where.append(" AND problem_type = ?");
            args.add(type);
        }
        Long countResult = jdbcTemplate.queryForObject(
                "SELECT COUNT(*)" + where, Long.class, args.toArray());
        long total = countResult == null ? 0L : countResult;
        long offset = (long) (page - 1) * pageSize;
        if (total == 0 || offset >= total) {
            return new AdminTicketPage(List.of(), page, pageSize, total);
        }
        String sql = "SELECT " + TICKET_COLUMNS + where
                + " ORDER BY created_at DESC, ticket_no DESC LIMIT ? OFFSET ?";
        List<Object> queryArgs = new ArrayList<>(args);
        queryArgs.add(pageSize);
        queryArgs.add(offset);
        List<AdminTicketSummary> items = jdbcTemplate.query(sql, (rs, rowNum) -> {
            AdminTicket ticket = TICKET_MAPPER.mapRow(rs, rowNum);
            return AdminTicketSummary.from(ticket);
        }, queryArgs.toArray());
        return new AdminTicketPage(items, page, pageSize, total);
    }

    /**
     * 查询工单审计明细。
     *
     * @param ticketNo 工单号
     * @return 处理结果或查询结果
     */
    @Override
    public List<TicketAuditItem> findAudits(String ticketNo) {
        return jdbcTemplate.query("""
                        SELECT action, operator_id, occurred_at, conclusion
                        FROM ticket_audit_log
                        WHERE ticket_no = ?
                        ORDER BY occurred_at ASC, audit_id ASC
                        """,
                (rs, rowNum) -> new TicketAuditItem(
                        rs.getString("action"),
                        rs.getString("operator_id"),
                        formatInstant(instant(rs, "occurred_at")),
                        rs.getString("conclusion")),
                ticketNo);
    }

    /**
     * 查询工单核实证据列表。
     *
     * @param ticketNo 工单号
     * @return 处理结果或查询结果
     */
    @Override
    public List<TicketEvidenceItem> findEvidence(String ticketNo) {
        return jdbcTemplate.query("""
                        SELECT evidence_id, description
                        FROM ticket_evidence
                        WHERE ticket_no = ?
                        ORDER BY evidence_id ASC
                        """,
                (rs, rowNum) -> new TicketEvidenceItem(
                        String.valueOf(rs.getLong("evidence_id")),
                        rs.getString("description")),
                ticketNo);
    }

    /**
     * 按期望版本乐观更新工单，返回是否更新成功。
     *
     * @param updated 更新后的工单
     * @param expectedVersion 期望的乐观锁版本
     * @return 处理结果或查询结果
     */
    @Override
    public boolean updateTicket(AdminTicket updated, long expectedVersion) {
        int rows = jdbcTemplate.update("""
                        UPDATE feedback_ticket
                        SET ticket_status = ?, handler_id = ?, affects_use = ?, conclusion = ?, close_reason = ?,
                            verified_at = ?, closed_at = ?, updated_at = ?, version = ?
                        WHERE ticket_no = ? AND version = ?
                        """,
                ps -> {
                    ps.setString(1, updated.status());
                    setNullableString(ps, 2, updated.handlerId());
                    setNullableBoolean(ps, 3, updated.affectsUse());
                    setNullableString(ps, 4, updated.conclusion());
                    setNullableString(ps, 5, updated.closeReason());
                    setNullableInstant(ps, 6, updated.verifiedAt());
                    setNullableInstant(ps, 7, updated.closedAt());
                    setInstant(ps, 8, updated.updatedAt());
                    ps.setLong(9, updated.version());
                    ps.setString(10, updated.ticketNo());
                    ps.setLong(11, expectedVersion);
                });
        return rows == 1;
    }

    /**
     * 追加工单审计记录。
     *
     * @param ticketNo 工单号
     * @param operatorId 操作人用户标识
     * @param action 处置动作（CONFIRM/REJECT）
     * @param beforeStatus 变更前状态
     * @param afterStatus 变更后状态
     * @param beforeSnapshot 入参 {@code beforeSnapshot}
     * @param afterSnapshot 入参 {@code afterSnapshot}
     * @param conclusion 处置结论
     * @param occurredAt 事件发生时间（UTC）
     * @param traceId X-Trace-Id 链路追踪标识
     */
    @Override
    public void insertAudit(
            String ticketNo,
            String operatorId,
            String action,
            String beforeStatus,
            String afterStatus,
            String beforeSnapshot,
            String afterSnapshot,
            String conclusion,
            Instant occurredAt,
            String traceId
    ) {
        jdbcTemplate.update("""
                        INSERT INTO ticket_audit_log
                            (ticket_no, operator_id, action, before_status, after_status, before_snapshot,
                             after_snapshot, conclusion, occurred_at, trace_id)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """,
                ps -> {
                    ps.setString(1, ticketNo);
                    ps.setString(2, operatorId);
                    ps.setString(3, action);
                    setNullableString(ps, 4, beforeStatus);
                    ps.setString(5, afterStatus);
                    setNullableString(ps, 6, beforeSnapshot);
                    ps.setString(7, afterSnapshot);
                    ps.setString(8, conclusion);
                    setInstant(ps, 9, occurredAt);
                    ps.setString(10, traceId);
                });
    }

    /**
     * 写入工单核实证据记录。
     *
     * @param ticketNo 工单号
     * @param evidenceType 入参 {@code evidenceType}
     * @param description 入参 {@code description}
     * @param uploaderId 证据上传人用户标识
     * @param createdAt 创建时间
     */
    @Override
    public void insertEvidence(
            String ticketNo, String evidenceType, String description,
            String uploaderId, Instant createdAt) {
        jdbcTemplate.update("""
                        INSERT INTO ticket_evidence
                            (ticket_no, evidence_type, description, uploader_id, created_at)
                        VALUES (?, ?, ?, ?, ?)
                        """,
                ticketNo, evidenceType, description, uploaderId, toUtcDateTime(createdAt));
    }

    /**
     * 按调用方、操作与幂等键查询幂等记录。
     *
     * @param callerId 调用方用户标识
     * @param operation 幂等操作标识
     * @param idempotencyKey Idempotency-Key 幂等键
     * @return 处理结果或查询结果
     */
    @Override
    public Optional<StoredIdempotency> findIdempotency(String callerId, String operation, String idempotencyKey) {
        List<StoredIdempotency> rows = jdbcTemplate.query("""
                        SELECT request_hash, response_data
                        FROM idempotency_record
                        WHERE caller_id = ? AND operation = ? AND idempotency_key = ?
                        """,
                (rs, rowNum) -> new StoredIdempotency(
                        rs.getString("request_hash"),
                        rs.getString("response_data")),
                callerId, operation, idempotencyKey);
        return rows.stream().findFirst();
    }

    /**
     * 写入幂等记录。
     *
     * @param callerId 调用方用户标识
     * @param operation 幂等操作标识
     * @param idempotencyKey Idempotency-Key 幂等键
     * @param requestHash 请求摘要（SHA-256）
     * @param responseJson 已保存的响应 JSON
     * @param createdAt 创建时间
     */
    @Override
    public void insertIdempotency(
            String callerId,
            String operation,
            String idempotencyKey,
            String requestHash,
            String responseJson,
            Instant createdAt
    ) {
        jdbcTemplate.update("""
                        INSERT INTO idempotency_record
                            (caller_id, operation, idempotency_key, request_hash, response_data, created_at, expires_at)
                        VALUES (?, ?, ?, ?, ?, ?, NULL)
                        """,
                callerId, operation, idempotencyKey, requestHash, responseJson, toUtcDateTime(createdAt));
    }

    /**
     * 查询指定教室/布局/位置的限制聚合记录。
     *
     * @param roomId 教室标识
     * @param layoutVersion 布局版本号
     * @param posId 座位内部位置标识（仅内部使用）
     * @return 处理结果或查询结果
     */
    @Override
    public Optional<RestrictionRow> findRestriction(String roomId, long layoutVersion, String posId) {
        List<RestrictionRow> rows = jdbcTemplate.query("""
                        SELECT id, room_id, layout_version, pos_id, restricted, active_case_count, reason,
                               last_ticket_no, updated_at, version
                        FROM seat_restriction
                        WHERE room_id = ? AND layout_version = ? AND pos_id = ?
                        """,
                (rs, rowNum) -> mapRestriction(rs),
                roomId, layoutVersion, posId);
        return rows.stream().findFirst();
    }

    /**
     * 加锁查询限制聚合记录。
     *
     * @param roomId 教室标识
     * @param layoutVersion 布局版本号
     * @param posId 座位内部位置标识（仅内部使用）
     * @return 处理结果或查询结果
     */
    @Override
    public Optional<RestrictionRow> findRestrictionForUpdate(String roomId, long layoutVersion, String posId) {
        List<RestrictionRow> rows = jdbcTemplate.query("""
                        SELECT id, room_id, layout_version, pos_id, restricted, active_case_count, reason,
                               last_ticket_no, updated_at, version
                        FROM seat_restriction
                        WHERE room_id = ? AND layout_version = ? AND pos_id = ?
                        FOR UPDATE
                        """,
                (rs, rowNum) -> mapRestriction(rs),
                roomId, layoutVersion, posId);
        return rows.stream().findFirst();
    }

    /**
     * 核实影响使用时原子递增限制聚合的故障计数与版本。
     *
     * @param roomId 教室标识
     * @param layoutVersion 布局版本号
     * @param posId 座位内部位置标识（仅内部使用）
     * @param reason 原因说明
     * @param ticketNo 工单号
     * @param now 当前时刻（UTC）
     * @return 处理结果或查询结果
     */
    @Override
    public RestrictionRow incrementRestrictionForVerify(
            String roomId,
            long layoutVersion,
            String posId,
            String reason,
            String ticketNo,
            Instant now
    ) {
        LocalDateTime updatedAt = toUtcDateTime(now);
        jdbcTemplate.update("""
                        INSERT INTO seat_restriction
                            (room_id, layout_version, pos_id, restricted, active_case_count, reason,
                             last_ticket_no, updated_at, version)
                        VALUES (?, ?, ?, TRUE, 1, ?, ?, ?, 1)
                        ON DUPLICATE KEY UPDATE
                            restricted = TRUE,
                            active_case_count = active_case_count + 1,
                            reason = ?,
                            last_ticket_no = ?,
                            updated_at = ?,
                            version = version + 1
                        """,
                roomId, layoutVersion, posId, reason, ticketNo, updatedAt,
                reason, ticketNo, updatedAt);
        return findRestriction(roomId, layoutVersion, posId)
                .orElseThrow(() -> new IllegalStateException("seat_restriction upsert failed"));
    }

    /**
     * 按期望版本乐观更新限制聚合记录。
     *
     * @param row 领域/持久化记录
     * @param expectedVersion 期望的乐观锁版本
     * @return 处理结果或查询结果
     */
    @Override
    public boolean updateRestriction(RestrictionRow row, long expectedVersion) {
        int rows = jdbcTemplate.update("""
                        UPDATE seat_restriction
                        SET restricted = ?, active_case_count = ?, reason = ?, last_ticket_no = ?,
                            updated_at = ?, version = ?
                        WHERE id = ? AND version = ?
                        """,
                ps -> {
                    ps.setBoolean(1, row.restricted());
                    ps.setInt(2, row.activeCaseCount());
                    setNullableString(ps, 3, row.reason());
                    setNullableString(ps, 4, row.lastTicketNo());
                    setInstant(ps, 5, row.updatedAt());
                    ps.setLong(6, row.version());
                    ps.setLong(7, row.id());
                    ps.setLong(8, expectedVersion);
                });
        return rows == 1;
    }

    /**
     * 按故障项编号查询故障项记录。
     *
     * @param conditionId 故障项编号
     * @return 处理结果或查询结果
     */
    @Override
    public Optional<RestrictionCaseRow> findCase(String conditionId) {
        List<RestrictionCaseRow> rows = jdbcTemplate.query("""
                        SELECT condition_id, ticket_no, room_id, layout_version, pos_id, fault_type, reason,
                               restricted, verifier_id, verified_at, repair_confirmed_by, repaired_at, version
                        FROM seat_restriction_case
                        WHERE condition_id = ?
                        """,
                (rs, rowNum) -> new RestrictionCaseRow(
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
                        rs.getLong("version")),
                conditionId);
        return rows.stream().findFirst();
    }

    /**
     * 写入座位故障项记录。
     *
     * @param row 领域/持久化记录
     */
    @Override
    public void insertCase(RestrictionCaseRow row) {
        jdbcTemplate.update("""
                        INSERT INTO seat_restriction_case
                            (condition_id, ticket_no, room_id, layout_version, pos_id, fault_type, reason,
                             restricted, verifier_id, verified_at, repair_confirmed_by, repaired_at, version)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, NULL, NULL, ?)
                        """,
                ps -> {
                    ps.setString(1, row.conditionId());
                    ps.setString(2, row.ticketNo());
                    ps.setString(3, row.roomId());
                    ps.setLong(4, row.layoutVersion());
                    ps.setString(5, row.posId());
                    ps.setString(6, row.faultType());
                    ps.setString(7, row.reason());
                    ps.setBoolean(8, row.restricted());
                    ps.setString(9, row.verifierId());
                    setInstant(ps, 10, row.verifiedAt());
                    ps.setLong(11, row.version());
                });
    }

    /**
     * 将故障项标记为已修复并记录修复人与时间。
     *
     * @param conditionId 故障项编号
     * @param repairedBy 修复操作人用户标识
     * @param repairedAt 修复时间
     */
    @Override
    public void markCaseRepaired(String conditionId, String repairedBy, Instant repairedAt) {
        int rows = jdbcTemplate.update(
                "UPDATE seat_restriction_case SET restricted = ?, repair_confirmed_by = ?, repaired_at = ?, "
                        + "version = version + 1 WHERE condition_id = ? AND restricted = ?",
                false, repairedBy, toUtcDateTime(repairedAt), conditionId, true);
        if (rows != 1) {
            throw new IllegalStateException("restriction case already repaired");
        }
    }

    /**
     * 统计指定座位当前活动故障项数量。
     *
     * @param roomId 教室标识
     * @param layoutVersion 布局版本号
     * @param posId 座位内部位置标识（仅内部使用）
     * @return 处理结果或查询结果
     */
    @Override
    public int countActiveCases(String roomId, long layoutVersion, String posId) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM seat_restriction_case "
                        + "WHERE room_id = ? AND layout_version = ? AND pos_id = ? AND restricted = ?",
                Integer.class, roomId, layoutVersion, posId, true);
        return count == null ? 0 : count;
    }

    /**
     * 统计指定工单当前活动故障项数量。
     *
     * @param ticketNo 工单号
     * @return 处理结果或查询结果
     */
    @Override
    public int countActiveCasesForTicket(String ticketNo) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM seat_restriction_case WHERE ticket_no = ? AND restricted = TRUE",
                Integer.class,
                ticketNo);
        return count == null ? 0 : count;
    }

    /**
     * 原子递增并返回指定教室/布局的限制快照水位。
     *
     * @param roomId 教室标识
     * @param layoutVersion 布局版本号
     * @param now 当前时刻（UTC）
     * @return 处理结果或查询结果
     */
    @Override
    public long nextSnapshotVersion(String roomId, long layoutVersion, Instant now) {
        LocalDateTime updatedAt = toUtcDateTime(now);
        jdbcTemplate.update("""
                        INSERT INTO restriction_snapshot_state
                            (room_id, layout_version, snapshot_version, updated_at)
                        VALUES (?, ?, 1, ?)
                        ON DUPLICATE KEY UPDATE
                            snapshot_version = snapshot_version + 1,
                            updated_at = ?
                        """,
                roomId, layoutVersion, updatedAt, updatedAt);
        Long current = jdbcTemplate.queryForObject(
                "SELECT snapshot_version FROM restriction_snapshot_state WHERE room_id = ? AND layout_version = ?",
                Long.class,
                roomId, layoutVersion);
        if (current == null) {
            throw new IllegalStateException("restriction_snapshot_state upsert failed");
        }
        return current;
    }

    /**
     * 查询指定教室/布局的限制快照水位与生效限制项。
     *
     * @param roomId 教室标识
     * @param layoutVersion 布局版本号
     * @return 处理结果或查询结果
     */
    @Override
    public Optional<RestrictionSnapshotData> findRestrictionSnapshot(String roomId, long layoutVersion) {
        RestrictionSnapshotData result = jdbcTemplate.query("""
                        SELECT s.snapshot_version, s.updated_at AS snapshot_updated_at,
                               r.room_id, r.pos_id, r.layout_version, r.restricted, r.reason,
                               r.version AS restriction_version, r.updated_at AS restriction_updated_at
                        FROM restriction_snapshot_state s
                        LEFT JOIN seat_restriction r
                          ON r.room_id = s.room_id
                         AND r.layout_version = s.layout_version
                         AND r.restricted = TRUE
                        WHERE s.room_id = ? AND s.layout_version = ?
                        ORDER BY r.pos_id ASC
                        """,
                (ResultSetExtractor<RestrictionSnapshotData>) rs -> {
                    RestrictionSnapshotState state = null;
                    List<RestrictionItem> items = new ArrayList<>();
                    while (rs.next()) {
                        if (state == null) {
                            state = new RestrictionSnapshotState(
                                    rs.getLong("snapshot_version"),
                                    instant(rs, "snapshot_updated_at"));
                        }
                        String posId = rs.getString("pos_id");
                        if (posId != null) {
                            items.add(new RestrictionItem(
                                    rs.getString("room_id"),
                                    posId,
                                    rs.getLong("layout_version"),
                                    rs.getBoolean("restricted"),
                                    rs.getString("reason"),
                                    rs.getLong("restriction_version"),
                                    formatInstant(instant(rs, "restriction_updated_at"))));
                        }
                    }
                    return state == null ? null : new RestrictionSnapshotData(state, items);
                },
                roomId, layoutVersion);
        return Optional.ofNullable(result);
    }

    /**
     * 写入事务性发件箱事件记录。
     *
     * @param eventId 健康事件标识
     * @param eventType 事件类型
     * @param aggregateKey 事件聚合键
     * @param aggregateVersion 事件聚合版本
     * @param topic Kafka topic
     * @param payload 事件载荷 JSON
     * @param createdAt 创建时间
     * @param traceId X-Trace-Id 链路追踪标识
     */
    @Override
    public void insertOutbox(
            String eventId,
            String eventType,
            String aggregateKey,
            long aggregateVersion,
            String topic,
            String payload,
            Instant createdAt,
            String traceId
    ) {
        jdbcTemplate.update("""
                        INSERT INTO outbox_event
                            (event_id, event_type, aggregate_key, aggregate_version, topic, payload, status,
                             retry_count, next_retry_at, created_at, trace_id)
                        VALUES (?, ?, ?, ?, ?, ?, 'PENDING', 0, ?, ?, ?)
                        """,
                eventId, eventType, aggregateKey, aggregateVersion, topic, payload,
                toUtcDateTime(createdAt), toUtcDateTime(createdAt), traceId);
    }

    /**
     * 判断工单是否存在指定新布局版本的映射记录。
     *
     * @param ticketNo 工单号
     * @param newLayoutVersion 映射后的新布局版本
     * @return 处理结果或查询结果
     */
    @Override
    public boolean mappingExists(String ticketNo, long newLayoutVersion) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM ticket_layout_mapping WHERE ticket_no = ? AND new_layout_version = ?",
                Integer.class, ticketNo, newLayoutVersion);
        return count != null && count > 0;
    }

    /**
     * 写入工单布局映射记录。
     *
     * @param ticketNo 工单号
     * @param roomId 教室标识
     * @param oldLayoutVersion 入参 {@code oldLayoutVersion}
     * @param oldPosId 入参 {@code oldPosId}
     * @param newLayoutVersion 映射后的新布局版本
     * @param newPosId 映射后的新位置标识
     * @param mappingStatus 入参 {@code mappingStatus}
     * @param mappingBasis 入参 {@code mappingBasis}
     * @param reviewerId 入参 {@code reviewerId}
     * @param createdAt 创建时间
     * @param reviewedAt 入参 {@code reviewedAt}
     */
    @Override
    public void insertMapping(
            String ticketNo,
            String roomId,
            long oldLayoutVersion,
            String oldPosId,
            long newLayoutVersion,
            String newPosId,
            String mappingStatus,
            String mappingBasis,
            String reviewerId,
            Instant createdAt,
            Instant reviewedAt
    ) {
        jdbcTemplate.update("""
                        INSERT INTO ticket_layout_mapping
                            (ticket_no, room_id, old_layout_version, old_pos_id, new_layout_version, new_pos_id,
                             mapping_status, mapping_basis, reviewer_id, created_at, reviewed_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """,
                ps -> {
                    ps.setString(1, ticketNo);
                    ps.setString(2, roomId);
                    ps.setLong(3, oldLayoutVersion);
                    ps.setString(4, oldPosId);
                    ps.setLong(5, newLayoutVersion);
                    setNullableString(ps, 6, newPosId);
                    ps.setString(7, mappingStatus);
                    ps.setString(8, mappingBasis);
                    setNullableString(ps, 9, reviewerId);
                    setInstant(ps, 10, createdAt);
                    setNullableInstant(ps, 11, reviewedAt);
                });
    }

    /**
     * 按工单号查询公告错误移交记录。
     *
     * @param ticketNo 工单号
     * @return 处理结果或查询结果
     */
    @Override
    public Optional<TicketTransferRow> findTransfer(String ticketNo) {
        List<TicketTransferRow> rows = jdbcTemplate.query("""
                        SELECT transfer_id, ticket_no, room_id, target_date, slot, notice_version,
                               transfer_reason, sender_id, receiver_id, transfer_status, transferred_at,
                               received_at, result, new_notice_version, completed_at, version,
                               expected_ticket_version
                        FROM ticket_transfer
                        WHERE ticket_no = ?
                        """,
                (rs, rowNum) -> mapTransfer(rs),
                ticketNo);
        return rows.stream().findFirst();
    }

    /**
     * 按工单号加锁查询移交记录。
     *
     * @param ticketNo 工单号
     * @return 处理结果或查询结果
     */
    @Override
    public Optional<TicketTransferRow> findTransferForUpdate(String ticketNo) {
        List<TicketTransferRow> rows = jdbcTemplate.query("""
                        SELECT transfer_id, ticket_no, room_id, target_date, slot, notice_version,
                               transfer_reason, sender_id, receiver_id, transfer_status, transferred_at,
                               received_at, result, new_notice_version, completed_at, version,
                               expected_ticket_version
                        FROM ticket_transfer
                        WHERE ticket_no = ?
                        FOR UPDATE
                        """,
                (rs, rowNum) -> mapTransfer(rs),
                ticketNo);
        return rows.stream().findFirst();
    }

    /**
     * 写入公告错误移交记录。
     *
     * @param row 领域/持久化记录
     */
    @Override
    public void insertTransfer(TicketTransferRow row) {
        jdbcTemplate.update("""
                        INSERT INTO ticket_transfer
                            (ticket_no, room_id, target_date, slot, notice_version, transfer_reason,
                             sender_id, receiver_id, transfer_status, transferred_at, received_at,
                             result, new_notice_version, completed_at, version, expected_ticket_version)
                        VALUES (?, ?, ?, ?, ?, ?, ?, NULL, ?, ?, NULL, NULL, NULL, NULL, ?, ?)
                        """,
                ps -> {
                    ps.setString(1, row.ticketNo());
                    ps.setString(2, row.roomId());
                    ps.setDate(3, java.sql.Date.valueOf(row.targetDate()));
                    ps.setString(4, row.slot());
                    ps.setString(5, row.noticeVersion());
                    ps.setString(6, row.transferReason());
                    ps.setString(7, row.senderId());
                    ps.setString(8, row.transferStatus());
                    setInstant(ps, 9, row.transferredAt());
                    ps.setLong(10, row.version());
                    ps.setLong(11, row.expectedTicketVersion());
                });
    }

    /**
     * 按期望版本乐观更新移交记录。
     *
     * @param row 领域/持久化记录
     * @param expectedVersion 期望的乐观锁版本
     * @return 处理结果或查询结果
     */
    @Override
    public boolean updateTransfer(TicketTransferRow row, long expectedVersion) {
        int rows = jdbcTemplate.update("""
                        UPDATE ticket_transfer
                        SET room_id = ?, target_date = ?, slot = ?, notice_version = ?, transfer_reason = ?,
                            sender_id = ?, transfer_status = ?, transferred_at = ?, version = ?,
                            expected_ticket_version = ?
                        WHERE transfer_id = ? AND transfer_status = 'PENDING' AND version = ?
                        """,
                ps -> {
                    ps.setString(1, row.roomId());
                    ps.setDate(2, java.sql.Date.valueOf(row.targetDate()));
                    ps.setString(3, row.slot());
                    ps.setString(4, row.noticeVersion());
                    ps.setString(5, row.transferReason());
                    ps.setString(6, row.senderId());
                    ps.setString(7, row.transferStatus());
                    setInstant(ps, 8, row.transferredAt());
                    ps.setLong(9, row.version());
                    ps.setLong(10, row.expectedTicketVersion());
                    ps.setLong(11, row.transferId());
                    ps.setLong(12, expectedVersion);
                });
        return rows == 1;
    }

    /**
     * 以移交与工单期望版本 CAS 完成移交回执。
     *
     * @param transferId 移交记录编号
     * @param receiverId 移交回执接收人用户标识
     * @param receivedAt 回执接收时间
     * @param conclusion 处置结论
     * @param newNoticeVersion 更正后的新公告版本号
     * @param completedAt 移交完成时间
     * @param expectedTransferVersion 期望的移交记录版本
     * @param expectedTicketVersion 期望的工单版本
     * @return 处理结果或查询结果
     */
    @Override
    public boolean completeTransfer(
            Long transferId,
            String receiverId,
            Instant receivedAt,
            String conclusion,
            String newNoticeVersion,
            Instant completedAt,
            long expectedTransferVersion,
            long expectedTicketVersion
    ) {
        int rows = jdbcTemplate.update("""
                        UPDATE ticket_transfer
                        SET transfer_status = 'COMPLETED', receiver_id = ?, received_at = ?, result = ?,
                            new_notice_version = ?, completed_at = ?, version = version + 1
                        WHERE transfer_id = ? AND transfer_status = 'PENDING'
                          AND version = ? AND expected_ticket_version = ?
                        """,
                ps -> {
                    ps.setString(1, receiverId);
                    setInstant(ps, 2, receivedAt);
                    ps.setString(3, conclusion);
                    setNullableString(ps, 4, newNoticeVersion);
                    setInstant(ps, 5, completedAt);
                    ps.setLong(6, transferId);
                    ps.setLong(7, expectedTransferVersion);
                    ps.setLong(8, expectedTicketVersion);
                });
        return rows == 1;
    }

    private static TicketTransferRow mapTransfer(ResultSet rs) throws SQLException {
        return new TicketTransferRow(
                rs.getLong("transfer_id"),
                rs.getString("ticket_no"),
                rs.getString("room_id"),
                rs.getDate("target_date").toLocalDate(),
                rs.getString("slot"),
                rs.getString("notice_version"),
                rs.getString("transfer_reason"),
                rs.getString("sender_id"),
                rs.getString("receiver_id"),
                rs.getString("transfer_status"),
                instant(rs, "transferred_at"),
                instant(rs, "received_at"),
                rs.getString("result"),
                rs.getString("new_notice_version"),
                instant(rs, "completed_at"),
                rs.getLong("version"),
                rs.getLong("expected_ticket_version"));
    }

    private static RestrictionRow mapRestriction(ResultSet rs) throws SQLException {
        return new RestrictionRow(
                rs.getLong("id"),
                rs.getString("room_id"),
                rs.getLong("layout_version"),
                rs.getString("pos_id"),
                rs.getBoolean("restricted"),
                rs.getInt("active_case_count"),
                rs.getString("reason"),
                rs.getString("last_ticket_no"),
                instant(rs, "updated_at"),
                rs.getLong("version"));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp value = rs.getTimestamp(column);
        return value == null ? null : value.toLocalDateTime().toInstant(ZoneOffset.UTC);
    }

    private static Boolean nullableBoolean(ResultSet rs, String column) throws SQLException {
        boolean value = rs.getBoolean(column);
        return rs.wasNull() ? null : value;
    }

    private static String formatInstant(Instant value) {
        return value == null ? null : DateTimeFormatter.ISO_INSTANT.format(value);
    }

    private static LocalDateTime toUtcDateTime(Instant instant) {
        return LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    private static void setInstant(PreparedStatement ps, int index, Instant value) throws SQLException {
        ps.setObject(index, toUtcDateTime(value));
    }

    private static void setNullableInstant(PreparedStatement ps, int index, Instant value) throws SQLException {
        if (value == null) {
            ps.setNull(index, Types.TIMESTAMP);
        } else {
            ps.setObject(index, toUtcDateTime(value));
        }
    }

    private static void setNullableString(PreparedStatement ps, int index, String value) throws SQLException {
        if (value == null) {
            ps.setNull(index, Types.VARCHAR);
        } else {
            ps.setString(index, value);
        }
    }

    private static void setNullableBoolean(PreparedStatement ps, int index, Boolean value) throws SQLException {
        if (value == null) {
            ps.setNull(index, Types.BOOLEAN);
        } else {
            ps.setBoolean(index, value);
        }
    }
}
