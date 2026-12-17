package cn.edu.cumt.campus.governance.infrastructure.persistence;

import cn.edu.cumt.campus.governance.domain.HealthEvent;
import cn.edu.cumt.campus.governance.domain.HealthEventLogItem;
import cn.edu.cumt.campus.governance.domain.HealthEventPage;
import cn.edu.cumt.campus.governance.domain.HealthEventSummary;
import cn.edu.cumt.campus.governance.domain.port.HealthEventRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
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

@Repository
public class JdbcHealthEventRepository implements HealthEventRepository {

    private static final String EVENT_COLUMNS = """
            event_id, source_module, health_type, scope_key, scope, room_id, severity, status,
            occurred_at, detected_at, last_valid_at, recovered_at, trace_id, version
            """;

    private static final RowMapper<HealthEvent> EVENT_MAPPER = (rs, rowNum) -> new HealthEvent(
            rs.getString("event_id"),
            rs.getString("source_module"),
            rs.getString("health_type"),
            rs.getString("scope_key"),
            rs.getString("scope"),
            rs.getString("room_id"),
            rs.getString("severity"),
            rs.getString("status"),
            instant(rs, "occurred_at"),
            instant(rs, "detected_at"),
            instant(rs, "last_valid_at"),
            instant(rs, "recovered_at"),
            rs.getString("trace_id"),
            rs.getLong("version"));

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;

    public JdbcHealthEventRepository(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
    }

    @Override
    public Optional<HealthEvent> findById(String eventId) {
        List<HealthEvent> rows = jdbcTemplate.query(
                "SELECT " + EVENT_COLUMNS + " FROM health_event WHERE event_id = ?",
                EVENT_MAPPER, eventId);
        return rows.stream().findFirst();
    }

    @Override
    public Optional<HealthEvent> findActive(String sourceModule, String healthType, String scopeKey) {
        List<HealthEvent> rows = jdbcTemplate.query(
                "SELECT " + EVENT_COLUMNS + " FROM health_event "
                        + "WHERE source_module = ? AND health_type = ? AND scope_key = ? AND status = 'OPEN' "
                        + "ORDER BY occurred_at DESC, event_id DESC",
                EVENT_MAPPER, sourceModule, healthType, scopeKey);
        return rows.stream().findFirst();
    }

    @Override
    public List<HealthEvent> findActiveByScope(String sourceModule, String scopeKey) {
        return jdbcTemplate.query(
                "SELECT " + EVENT_COLUMNS + " FROM health_event "
                        + "WHERE source_module = ? AND scope_key = ? AND status = 'OPEN' "
                        + "ORDER BY occurred_at DESC, event_id DESC",
                EVENT_MAPPER, sourceModule, scopeKey);
    }

    @Override
    public void insertEvent(HealthEvent event) {
        jdbcTemplate.update("""
                        INSERT INTO health_event
                            (event_id, source_module, health_type, scope_key, scope, room_id, severity, status,
                             occurred_at, detected_at, last_valid_at, recovered_at, trace_id, version)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """,
                ps -> {
                    ps.setString(1, event.eventId());
                    ps.setString(2, event.sourceModule());
                    ps.setString(3, event.healthType());
                    ps.setString(4, event.scopeKey());
                    ps.setString(5, event.scopeJson());
                    setNullableString(ps, 6, event.roomId());
                    ps.setString(7, event.severity());
                    ps.setString(8, event.status());
                    setInstant(ps, 9, event.occurredAt());
                    setInstant(ps, 10, event.detectedAt());
                    setNullableInstant(ps, 11, event.lastValidAt());
                    setNullableInstant(ps, 12, event.recoveredAt());
                    ps.setString(13, event.traceId());
                    ps.setLong(14, event.version());
                });
    }

    @Override
    public boolean updateEvent(HealthEvent event) {
        int rows = jdbcTemplate.update("""
                        UPDATE health_event
                        SET scope = ?, room_id = ?, severity = ?, status = ?, last_valid_at = ?,
                            recovered_at = ?, version = ?
                        WHERE event_id = ? AND version = ?
                        """,
                ps -> {
                    ps.setString(1, event.scopeJson());
                    setNullableString(ps, 2, event.roomId());
                    ps.setString(3, event.severity());
                    ps.setString(4, event.status());
                    setNullableInstant(ps, 5, event.lastValidAt());
                    setNullableInstant(ps, 6, event.recoveredAt());
                    ps.setLong(7, event.version());
                    ps.setString(8, event.eventId());
                    ps.setLong(9, event.version() - 1);
                });
        return rows == 1;
    }

    @Override
    public void insertLog(
            String eventId,
            String action,
            String operatorId,
            String evidenceJson,
            String beforeStatus,
            String afterStatus,
            Instant occurredAt,
            String traceId
    ) {
        jdbcTemplate.update("""
                        INSERT INTO health_event_log
                            (event_id, action, operator_id, evidence, before_status, after_status, occurred_at, trace_id)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                        """,
                ps -> {
                    ps.setString(1, eventId);
                    ps.setString(2, action);
                    ps.setString(3, operatorId);
                    ps.setString(4, evidenceJson);
                    setNullableString(ps, 5, beforeStatus);
                    ps.setString(6, afterStatus);
                    setInstant(ps, 7, occurredAt);
                    ps.setString(8, traceId);
                });
    }

    @Override
    public List<HealthEventLogItem> findLogs(String eventId) {
        return jdbcTemplate.query("""
                        SELECT action, occurred_at, evidence
                        FROM health_event_log
                        WHERE event_id = ?
                        ORDER BY occurred_at ASC, log_id ASC
                        """,
                (rs, rowNum) -> new HealthEventLogItem(
                        rs.getString("action"),
                        DateTimeFormatter.ISO_INSTANT.format(instant(rs, "occurred_at")),
                        parseEvidence(rs.getString("evidence"))),
                eventId);
    }

    @Override
    public HealthEventPage search(String roomId, String status, int page, int pageSize) {
        StringBuilder where = new StringBuilder(" FROM health_event WHERE 1=1");
        List<Object> args = new ArrayList<>();
        if (roomId != null) {
            where.append(" AND room_id = ?");
            args.add(roomId);
        }
        if (status != null) {
            where.append(" AND status = ?");
            args.add(status);
        }
        Long countResult = jdbcTemplate.queryForObject(
                "SELECT COUNT(*)" + where, Long.class, args.toArray());
        long total = countResult == null ? 0L : countResult;
        long offset = (long) (page - 1) * pageSize;
        if (total == 0 || offset >= total) {
            return new HealthEventPage(List.of(), page, pageSize, total);
        }
        List<Object> queryArgs = new ArrayList<>(args);
        queryArgs.add(pageSize);
        queryArgs.add(offset);
        List<HealthEventSummary> items = jdbcTemplate.query(
                "SELECT " + EVENT_COLUMNS + where
                        + " ORDER BY occurred_at DESC, event_id DESC LIMIT ? OFFSET ?",
                (rs, rowNum) -> HealthEventSummary.from(EVENT_MAPPER.mapRow(rs, rowNum)),
                queryArgs.toArray());
        return new HealthEventPage(items, page, pageSize, total);
    }

    private JsonNode parseEvidence(String evidence) {
        try {
            return objectMapper.readTree(evidence);
        } catch (Exception e) {
            return objectMapper.nullNode();
        }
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
