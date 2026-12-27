package cn.edu.cumt.campus.governance.infrastructure.persistence;

import cn.edu.cumt.campus.governance.domain.ApiException;
import cn.edu.cumt.campus.governance.domain.ErrorCode;
import cn.edu.cumt.campus.governance.domain.FeedbackSubmissionResult;
import cn.edu.cumt.campus.governance.domain.FeedbackTicket;
import cn.edu.cumt.campus.governance.domain.IdempotencyRecord;
import cn.edu.cumt.campus.governance.domain.MyFeedbackItem;
import cn.edu.cumt.campus.governance.domain.MyFeedbackPage;
import cn.edu.cumt.campus.governance.domain.TicketAudit;
import cn.edu.cumt.campus.governance.domain.TicketStatus;
import cn.edu.cumt.campus.governance.domain.port.FeedbackRepository;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Types;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Iterator;
import java.util.List;
import java.util.Optional;

import static cn.edu.cumt.campus.governance.domain.GovernanceConstants.MAX_IDENTIFIER_LENGTH;

/**
 * 基于 JdbcTemplate 的反馈、幂等与审计持久化实现。
 */
@Repository
public class JdbcFeedbackRepository implements FeedbackRepository {

    private static final String INSERT_IDEMPOTENCY = """
            INSERT INTO idempotency_record
                (caller_id, operation, idempotency_key, request_hash, response_data, created_at, expires_at)
            VALUES (?, ?, ?, ?, ?, ?, NULL)
            """;
    private static final String INSERT_TICKET = """
            INSERT INTO feedback_ticket
                (ticket_no, student_id, room_id, layout_version, pos_id, problem_type, description,
                 ticket_status, observed_at, source, created_at, updated_at, trace_id)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """;
    private static final String INSERT_AUDIT = """
            INSERT INTO ticket_audit_log
                (ticket_no, operator_id, action, before_status, after_status, before_snapshot,
                 after_snapshot, conclusion, occurred_at, trace_id)
            VALUES (?, ?, ?, NULL, ?, NULL, ?, ?, ?, ?)
            """;

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final ObjectMapper strictMapper;

    /**
     * 创建 {@link JdbcFeedbackRepository} 实例并注入所需依赖。
     *
     * @param jdbcTemplate 入参 {@code jdbcTemplate}
     * @param objectMapper 入参 {@code objectMapper}
     */
    public JdbcFeedbackRepository(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.strictMapper = strictMapper();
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
    public Optional<IdempotencyRecord> findIdempotency(String callerId, String operation, String idempotencyKey) {
        String sql = """
                SELECT caller_id, operation, idempotency_key, request_hash, response_data
                FROM idempotency_record
                WHERE caller_id = ? AND operation = ? AND idempotency_key = ?
                """;
        return jdbcTemplate.query(sql, (rs, rowNum) -> {
            String responseJson = rs.getString("response_data");
            FeedbackSubmissionResult response = responseJson == null ? null : parseResponse(responseJson);
            return new IdempotencyRecord(
                    rs.getString("caller_id"),
                    rs.getString("operation"),
                    rs.getString("idempotency_key"),
                    rs.getString("request_hash"),
                    response);
        }, callerId, operation, idempotencyKey).stream().findFirst();
    }

    /**
     * 在同一事务内保存幂等记录、工单与创建审计。
     *
     * @param record 幂等记录
     * @param ticket 工单领域记录
     * @param audit 工单审计记录
     */
    @Override
    public void save(IdempotencyRecord record, FeedbackTicket ticket, TicketAudit audit) {
        String responseJson = serializeResponse(record.response());
        LocalDateTime createdAt = toUtcDateTime(ticket.createdAt());
        jdbcTemplate.update(INSERT_IDEMPOTENCY, ps -> {
            ps.setString(1, record.callerId());
            ps.setString(2, record.operation());
            ps.setString(3, record.idempotencyKey());
            ps.setString(4, record.requestHash());
            ps.setString(5, responseJson);
            ps.setObject(6, createdAt);
        });

        LocalDateTime observedAt = ticket.observedAt() == null ? null : toUtcDateTime(ticket.observedAt());
        jdbcTemplate.update(INSERT_TICKET, ps -> {
            ps.setString(1, ticket.ticketNo());
            ps.setString(2, ticket.studentId());
            ps.setString(3, ticket.roomId());
            ps.setLong(4, ticket.layoutVersion());
            ps.setString(5, ticket.posId());
            ps.setString(6, ticket.problemType().name());
            ps.setString(7, ticket.description());
            ps.setString(8, ticket.status());
            if (observedAt == null) {
                ps.setNull(9, Types.TIMESTAMP);
            } else {
                ps.setObject(9, observedAt);
            }
            if (ticket.source() == null) {
                ps.setNull(10, Types.VARCHAR);
            } else {
                ps.setString(10, ticket.source().name());
            }
            ps.setObject(11, createdAt);
            ps.setObject(12, createdAt);
            ps.setString(13, ticket.traceId());
        });

        LocalDateTime occurredAt = toUtcDateTime(audit.occurredAt());
        jdbcTemplate.update(INSERT_AUDIT, ps -> {
            ps.setString(1, audit.ticketNo());
            ps.setString(2, audit.operatorId());
            ps.setString(3, audit.action());
            ps.setString(4, audit.afterStatus());
            ps.setString(5, audit.afterSnapshotJson());
            ps.setString(6, audit.conclusion());
            ps.setObject(7, occurredAt);
            ps.setString(8, audit.traceId());
        });
    }

    /**
     * 分页查询指定学生的反馈工单列表。
     *
     * @param studentId 入参 {@code studentId}
     * @param status 状态过滤条件
     * @param page 页码（从 1 开始，默认 1）
     * @param pageSize 每页条数（默认 20，最大 100）
     * @return 处理结果或查询结果
     */
    @Override
    public MyFeedbackPage findMine(String studentId, TicketStatus status, int page, int pageSize) {
        String statusClause = status == null ? "" : " AND ticket_status = ?";
        Object[] countArgs = status == null
                ? new Object[]{studentId}
                : new Object[]{studentId, status.name()};
        Long countResult = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM feedback_ticket WHERE student_id = ?" + statusClause,
                Long.class,
                countArgs);
        long total = countResult == null ? 0L : countResult;

        long offset = (long) (page - 1) * pageSize;
        if (total == 0 || offset >= total) {
            return new MyFeedbackPage(List.of(), page, pageSize, total);
        }

        String selectSql = """
                SELECT ticket_no, ticket_status, problem_type, description, created_at, updated_at
                FROM feedback_ticket
                WHERE student_id = ?%s
                ORDER BY created_at DESC, ticket_no DESC
                LIMIT ? OFFSET ?
                """.formatted(statusClause);
        Object[] selectArgs = status == null
                ? new Object[]{studentId, pageSize, offset}
                : new Object[]{studentId, status.name(), pageSize, offset};
        List<MyFeedbackItem> items = jdbcTemplate.query(selectSql, (rs, rowNum) -> new MyFeedbackItem(
                rs.getString("ticket_no"),
                rs.getString("ticket_status"),
                rs.getString("problem_type"),
                rs.getString("description"),
                formatInstant(rs.getObject("created_at", LocalDateTime.class)),
                formatInstant(rs.getObject("updated_at", LocalDateTime.class))
        ), selectArgs);
        return new MyFeedbackPage(items, page, pageSize, total);
    }

    private static String formatInstant(LocalDateTime value) {
        if (value == null) {
            return null;
        }
        return DateTimeFormatter.ISO_INSTANT.format(value.toInstant(ZoneOffset.UTC));
    }

    private String serializeResponse(FeedbackSubmissionResult result) {
        if (result == null) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR);
        }
        ObjectNode node = objectMapper.createObjectNode();
        node.put("ticketNo", result.ticketNo());
        node.put("status", result.status());
        node.put("createdAt", result.createdAt());
        try {
            return objectMapper.writeValueAsString(node);
        } catch (JsonProcessingException e) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR);
        }
    }

    private FeedbackSubmissionResult parseResponse(String json) {
        try {
            JsonNode root = strictMapper.readTree(json);
            if (root == null || !root.isObject() || root.size() != 3
                    || !root.has("ticketNo") || !root.has("status") || !root.has("createdAt")) {
                throw new ApiException(ErrorCode.INTERNAL_ERROR);
            }
            String ticketNo = root.get("ticketNo").isTextual() ? root.get("ticketNo").asText() : null;
            String status = root.get("status").isTextual() ? root.get("status").asText() : null;
            String createdAt = root.get("createdAt").isTextual() ? root.get("createdAt").asText() : null;
            if (ticketNo == null || ticketNo.isEmpty() || ticketNo.length() > MAX_IDENTIFIER_LENGTH
                    || !TicketStatus.PENDING.name().equals(status) || createdAt == null) {
                throw new ApiException(ErrorCode.INTERNAL_ERROR);
            }
            Instant.parse(createdAt);
            Iterator<String> names = root.fieldNames();
            while (names.hasNext()) {
                String name = names.next();
                if (!name.equals("ticketNo") && !name.equals("status") && !name.equals("createdAt")) {
                    throw new ApiException(ErrorCode.INTERNAL_ERROR);
                }
            }
            return new FeedbackSubmissionResult(ticketNo, status, createdAt);
        } catch (ApiException e) {
            throw e;
        } catch (DateTimeParseException | java.io.IOException e) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR);
        }
    }

    private static LocalDateTime toUtcDateTime(Instant instant) {
        return LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    private static ObjectMapper strictMapper() {
        ObjectMapper mapper = new ObjectMapper();
        mapper.enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
        mapper.getFactory().enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
        return mapper;
    }
}
