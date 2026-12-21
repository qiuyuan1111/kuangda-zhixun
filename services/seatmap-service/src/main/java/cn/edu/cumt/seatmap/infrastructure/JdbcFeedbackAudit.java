package cn.edu.cumt.seatmap.infrastructure;

import cn.edu.cumt.seatmap.application.FeedbackContextService.Audit;
import cn.edu.cumt.seatmap.application.FeedbackContextService.Denial;
import cn.edu.cumt.seatmap.application.SeatMapQuery.Caller;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcOperations;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.UUID;

/** D-API-05 审计：成功写 FEEDBACK_HANDOFF，拒绝按原因归类为安全拒绝、准入拒绝或同步失败。 */
public final class JdbcFeedbackAudit implements Audit {
    private static final Logger LOG = LoggerFactory.getLogger(JdbcFeedbackAudit.class);
    private static final long MAX_LAYOUT_VERSION = 0xffff_ffffL;
    private static final String INSERT = """
            INSERT INTO display_audit_log
              (log_id, trace_id, event_type, log_level, service_version, operator_role, operator_ref,
               room_id, layout_version, error_code, reason_code, occurred_at)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """;

    private final JdbcOperations jdbc;
    private final String serviceVersion;

    public JdbcFeedbackAudit(JdbcOperations jdbc, String serviceVersion) {
        if (serviceVersion == null || serviceVersion.isBlank()
                || serviceVersion.codePointCount(0, serviceVersion.length()) > 32) {
            throw new IllegalArgumentException("审计服务版本必须为 1 至 32 个字符且不能全为空白");
        }
        this.jdbc = jdbc;
        this.serviceVersion = serviceVersion;
    }

    @Override
    public void record(UUID traceId, Caller caller, String roomId, Long layoutVersion, Denial denial,
                       boolean idempotentReplay, Instant occurredAt) {
        String event;
        String level;
        int errorCode;
        String reason;
        if (denial == null) {
            event = "FEEDBACK_HANDOFF";
            level = "INFO";
            errorCode = 0;
            reason = idempotentReplay ? "IDEMPOTENT_REPLAY" : "ISSUED";
        } else {
            event = switch (denial) {
                case UNAUTHENTICATED, FORBIDDEN -> "SECURITY_DENIED";
                case ROOM_UNAVAILABLE, PAGE_CONFLICT, IDEMPOTENCY_CONFLICT -> "ACCESS_DENIED";
                case LAYOUT_NOT_FOUND, LAYOUT_CONFLICT, DEPENDENCY_UNAVAILABLE -> "SYNC_FAILED";
            };
            level = "WARN";
            errorCode = denial.code;
            reason = denial.name();
        }
        String role = caller == null || !text(caller.role(), 24) ? "ANONYMOUS" : caller.role();
        String operator = caller == null || !text(caller.operatorRef(), 64)
                ? "ANONYMOUS" : caller.operatorRef();
        String room = text(roomId, 64) ? roomId : null;
        Long version = room != null && layoutVersion != null && layoutVersion > 0
                && layoutVersion <= MAX_LAYOUT_VERSION ? layoutVersion : null;
        UUID trace = traceId == null ? UUID.randomUUID() : traceId;
        try {
            jdbc.update(INSERT, UUID.randomUUID().toString(), trace.toString(), event, level, serviceVersion,
                    role, operator, room, version, errorCode, reason,
                    LocalDateTime.ofInstant(occurredAt, ZoneOffset.UTC));
        } catch (DataAccessException unavailable) {
            // 审计写入失败不能改变请求结果，只输出白名单元数据的脱敏告警。
            LOG.atError().addKeyValue("service", "seatmap-service")
                    .addKeyValue("environment", System.getenv().getOrDefault("APP_ENV", "unknown"))
                    .addKeyValue("traceId", trace).addKeyValue("event", "FEEDBACK_AUDIT_WRITE_FAILED")
                    .addKeyValue("route", "/api/v1/seatmap/rooms/{roomId}/feedback-contexts")
                    .addKeyValue("status", errorCode / 100).addKeyValue("code", errorCode)
                    .addKeyValue("outcome", denial == null ? "SUCCESS" : "DENIED")
                    .log("反馈上下文审计写入失败");
        }
    }

    private static boolean text(String value, int max) {
        return value != null && !value.isBlank()
                && value.codePointCount(0, value.length()) <= max;
    }
}
