package cn.edu.cumt.campus.governance.infrastructure.persistence;

import cn.edu.cumt.campus.governance.domain.ReportIdempotency;
import cn.edu.cumt.campus.governance.domain.ReportTask;
import cn.edu.cumt.campus.governance.domain.port.ReportRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;

/**
 * 基于 JdbcTemplate 的报告任务、快照、幂等与统计持久化实现。
 */
@Repository
public class JdbcReportRepository implements ReportRepository {

    private static final Set<String> TICKET_GROUP_COLUMNS = Set.of("ticket_status", "problem_type");
    private static final Set<String> HEALTH_GROUP_COLUMNS = Set.of("status", "source_module", "health_type");

    private final JdbcTemplate jdbcTemplate;

    /**
     * 创建 {@link JdbcReportRepository} 实例并注入所需依赖。
     *
     * @param jdbcTemplate 入参 {@code jdbcTemplate}
     */
    public JdbcReportRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * 按业务标识查询记录。
     *
     * @param reportId 报告编号
     * @return 处理结果或查询结果
     */
    @Override
    public Optional<ReportTask> findById(String reportId) {
        List<ReportTask> rows = jdbcTemplate.query("""
                        SELECT report_id, requester_id, report_scope, template_version, status, snapshot_at,
                               object_key, file_hash, error_message, created_at, started_at, finished_at, version
                        FROM report_task
                        WHERE report_id = ?
                        """,
                (rs, rowNum) -> new ReportTask(
                        rs.getString("report_id"),
                        rs.getString("requester_id"),
                        rs.getString("report_scope"),
                        rs.getString("template_version"),
                        rs.getString("status"),
                        instant(rs, "snapshot_at"),
                        rs.getString("object_key"),
                        rs.getString("file_hash"),
                        rs.getString("error_message"),
                        instant(rs, "created_at"),
                        instant(rs, "started_at"),
                        instant(rs, "finished_at"),
                        rs.getLong("version")),
                reportId);
        return rows.stream().findFirst();
    }

    /**
     * 写入报告任务记录。
     *
     * @param task 报告任务记录
     */
    @Override
    public void insertTask(ReportTask task) {
        jdbcTemplate.update("""
                        INSERT INTO report_task
                            (report_id, requester_id, report_scope, template_version, status, snapshot_at,
                             object_key, file_hash, error_message, created_at, started_at, finished_at, version)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """,
                ps -> {
                    ps.setString(1, task.reportId());
                    ps.setString(2, task.requesterId());
                    ps.setString(3, task.reportScopeJson());
                    ps.setString(4, task.templateVersion());
                    ps.setString(5, task.status());
                    setNullableInstant(ps, 6, task.snapshotAt());
                    setNullableString(ps, 7, task.objectKey());
                    setNullableString(ps, 8, task.fileHash());
                    setNullableString(ps, 9, task.errorMessage());
                    setInstant(ps, 10, task.createdAt());
                    setNullableInstant(ps, 11, task.startedAt());
                    setNullableInstant(ps, 12, task.finishedAt());
                    ps.setLong(13, task.version());
                });
    }

    /**
     * 写入报告统计快照记录。
     *
     * @param reportId 报告编号
     * @param snapshotAt 报告统计快照时间
     * @param statisticsJson 统计结果 JSON
     * @param sourceRecordsJson 来源记录 JSON
     * @param missingDataNotesJson 缺失数据说明 JSON
     * @param snapshotHash 快照内容 SHA-256 摘要
     * @param createdAt 创建时间
     */
    @Override
    public void insertSnapshot(
            String reportId,
            Instant snapshotAt,
            String statisticsJson,
            String sourceRecordsJson,
            String missingDataNotesJson,
            String snapshotHash,
            Instant createdAt
    ) {
        jdbcTemplate.update("""
                        INSERT INTO report_snapshot
                            (report_id, snapshot_at, statistics, source_records, missing_data_notes,
                             snapshot_hash, created_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?)
                        """,
                reportId,
                toUtcDateTime(snapshotAt),
                statisticsJson,
                sourceRecordsJson,
                missingDataNotesJson,
                snapshotHash,
                toUtcDateTime(createdAt));
    }

    /**
     * 将 PENDING 报告任务 CAS 领取为 RUNNING。
     *
     * @param reportId 报告编号
     * @param startedAt 任务开始时间
     * @return 处理结果或查询结果
     */
    @Override
    public boolean claimPending(String reportId, Instant startedAt) {
        return jdbcTemplate.update("""
                        UPDATE report_task
                        SET status = 'RUNNING', started_at = ?, version = version + 1
                        WHERE report_id = ? AND status = 'PENDING'
                        """,
                toUtcDateTime(startedAt), reportId) == 1;
    }

    /**
     * 将 RUNNING 报告任务更新为 SUCCESS 并记录产物信息。
     *
     * @param reportId 报告编号
     * @param snapshotAt 报告统计快照时间
     * @param objectKey 私有存储对象键
     * @param fileHash 报告文件 SHA-256 摘要
     * @param finishedAt 完成时间
     * @return 处理结果或查询结果
     */
    @Override
    public boolean completeSuccess(
            String reportId, Instant snapshotAt, String objectKey, String fileHash, Instant finishedAt) {
        return jdbcTemplate.update("""
                        UPDATE report_task
                        SET status = 'SUCCESS', snapshot_at = ?, object_key = ?, file_hash = ?,
                            error_message = NULL, finished_at = ?, version = version + 1
                        WHERE report_id = ? AND status = 'RUNNING'
                        """,
                toUtcDateTime(snapshotAt), objectKey, fileHash, toUtcDateTime(finishedAt), reportId) == 1;
    }

    /**
     * 将 RUNNING 报告任务更新为 FAILED 并记录脱敏错误信息。
     *
     * @param reportId 报告编号
     * @param errorMessage 脱敏后的失败原因
     * @param finishedAt 完成时间
     * @return 处理结果或查询结果
     */
    @Override
    public boolean completeFailed(String reportId, String errorMessage, Instant finishedAt) {
        return jdbcTemplate.update("""
                        UPDATE report_task
                        SET status = 'FAILED', error_message = ?, finished_at = ?, version = version + 1
                        WHERE report_id = ? AND status = 'RUNNING'
                        """,
                errorMessage, toUtcDateTime(finishedAt), reportId) == 1;
    }

    /**
     * 回收超过时限的 RUNNING 任务并重置为 PENDING。
     *
     * @param startedBefore 超时判定截止时间
     * @return 处理结果或查询结果
     */
    @Override
    public int resetStaleRunning(Instant startedBefore) {
        return jdbcTemplate.update("""
                        UPDATE report_task
                        SET status = 'PENDING', started_at = NULL, version = version + 1
                        WHERE status = 'RUNNING' AND started_at < ?
                        """,
                toUtcDateTime(startedBefore));
    }

    /**
     * 批量查询待处理报告任务编号。
     *
     * @param limit 批量查询数量上限
     * @return 处理结果或查询结果
     */
    @Override
    public List<String> findPendingIds(int limit) {
        return jdbcTemplate.query("""
                        SELECT report_id FROM report_task
                        WHERE status = 'PENDING'
                        ORDER BY created_at, report_id
                        LIMIT ?
                        """,
                (rs, rowNum) -> rs.getString("report_id"),
                Math.max(1, limit));
    }

    /**
     * 判断报告快照是否已存在。
     *
     * @param reportId 报告编号
     * @return 处理结果或查询结果
     */
    @Override
    public boolean hasSnapshot(String reportId) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM report_snapshot WHERE report_id = ?", Integer.class, reportId);
        return count != null && count > 0;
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
    public Optional<ReportIdempotency> findIdempotency(String callerId, String operation, String idempotencyKey) {
        List<ReportIdempotency> rows = jdbcTemplate.query("""
                        SELECT request_hash, response_data
                        FROM idempotency_record
                        WHERE caller_id = ? AND operation = ? AND idempotency_key = ?
                        """,
                (rs, rowNum) -> new ReportIdempotency(
                        rs.getString("request_hash"),
                        rs.getString("response_data")),
                callerId, operation, idempotencyKey);
        return rows.stream().findFirst();
    }

    /**
     * 写入报告幂等记录。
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
     * 统计范围内工单总数。
     *
     * @param from 范围起始时间（UTC）
     * @param to 范围结束时间（UTC）
     * @param roomId 教室标识
     * @return 处理结果或查询结果
     */
    @Override
    public long countTickets(Instant from, Instant to, String roomId) {
        return count("feedback_ticket", "created_at", from, to, roomId);
    }

    /**
     * 按指定列分组统计范围内工单数量。
     *
     * @param column 入参 {@code column}
     * @param from 范围起始时间（UTC）
     * @param to 范围结束时间（UTC）
     * @param roomId 教室标识
     * @return 处理结果或查询结果
     */
    @Override
    public Map<String, Long> countTicketsBy(String column, Instant from, Instant to, String roomId) {
        if (!TICKET_GROUP_COLUMNS.contains(column)) {
            throw new IllegalArgumentException("invalid ticket group column");
        }
        return groupCount("feedback_ticket", column, "created_at", from, to, roomId);
    }

    /**
     * 查询范围内全部工单号。
     *
     * @param from 范围起始时间（UTC）
     * @param to 范围结束时间（UTC）
     * @param roomId 教室标识
     * @return 处理结果或查询结果
     */
    @Override
    public List<String> findTicketNumbers(Instant from, Instant to, String roomId) {
        return findIds("feedback_ticket", "ticket_no", "created_at", from, to, roomId);
    }

    /**
     * 统计范围内健康事件总数。
     *
     * @param from 范围起始时间（UTC）
     * @param to 范围结束时间（UTC）
     * @param roomId 教室标识
     * @return 处理结果或查询结果
     */
    @Override
    public long countHealthEvents(Instant from, Instant to, String roomId) {
        return count("health_event", "occurred_at", from, to, roomId);
    }

    /**
     * 按指定列分组统计范围内健康事件数量。
     *
     * @param column 入参 {@code column}
     * @param from 范围起始时间（UTC）
     * @param to 范围结束时间（UTC）
     * @param roomId 教室标识
     * @return 处理结果或查询结果
     */
    @Override
    public Map<String, Long> countHealthEventsBy(String column, Instant from, Instant to, String roomId) {
        if (!HEALTH_GROUP_COLUMNS.contains(column)) {
            throw new IllegalArgumentException("invalid health group column");
        }
        return groupCount("health_event", column, "occurred_at", from, to, roomId);
    }

    /**
     * 查询范围内全部健康事件编号。
     *
     * @param from 范围起始时间（UTC）
     * @param to 范围结束时间（UTC）
     * @param roomId 教室标识
     * @return 处理结果或查询结果
     */
    @Override
    public List<String> findHealthEventIds(Instant from, Instant to, String roomId) {
        return findIds("health_event", "event_id", "occurred_at", from, to, roomId);
    }

    private long count(String table, String timeColumn, Instant from, Instant to, String roomId) {
        List<Object> args = new ArrayList<>();
        String where = filter(timeColumn, from, to, roomId, args);
        Long value = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM " + table + where, Long.class, args.toArray());
        return value == null ? 0L : value;
    }

    private Map<String, Long> groupCount(
            String table,
            String groupColumn,
            String timeColumn,
            Instant from,
            Instant to,
            String roomId
    ) {
        List<Object> args = new ArrayList<>();
        String where = filter(timeColumn, from, to, roomId, args);
        Map<String, Long> result = new TreeMap<>();
        jdbcTemplate.query(
                "SELECT " + groupColumn + " AS k, COUNT(*) AS c FROM " + table + where
                        + " GROUP BY " + groupColumn + " ORDER BY " + groupColumn,
                rs -> {
                    result.put(rs.getString("k"), rs.getLong("c"));
                },
                args.toArray());
        return result;
    }

    private List<String> findIds(
            String table,
            String idColumn,
            String timeColumn,
            Instant from,
            Instant to,
            String roomId
    ) {
        List<Object> args = new ArrayList<>();
        String where = filter(timeColumn, from, to, roomId, args);
        return jdbcTemplate.query(
                "SELECT " + idColumn + " FROM " + table + where + " ORDER BY " + idColumn,
                (rs, rowNum) -> rs.getString(1),
                args.toArray());
    }

    private String filter(String timeColumn, Instant from, Instant to, String roomId, List<Object> args) {
        StringBuilder where = new StringBuilder(" WHERE 1=1");
        if (from != null) {
            where.append(" AND ").append(timeColumn).append(" >= ?");
            args.add(toUtcDateTime(from));
        }
        if (to != null) {
            where.append(" AND ").append(timeColumn).append(" <= ?");
            args.add(toUtcDateTime(to));
        }
        if (roomId != null) {
            where.append(" AND room_id = ?");
            args.add(roomId);
        }
        return where.toString();
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp value = rs.getTimestamp(column);
        return value == null ? null : value.toLocalDateTime().toInstant(ZoneOffset.UTC);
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
}
