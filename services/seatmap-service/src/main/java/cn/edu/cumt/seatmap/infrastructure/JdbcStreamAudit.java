package cn.edu.cumt.seatmap.infrastructure;

import cn.edu.cumt.seatmap.application.SeatMapQuery.Caller;
import cn.edu.cumt.seatmap.application.SeatStreamService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcOperations;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Objects;
import java.util.UUID;

/** IF-D-02 建连前拒绝与流关闭审计，只追加脱敏记录。 */
public final class JdbcStreamAudit implements SeatStreamService.Audit {
    private static final Logger LOG = LoggerFactory.getLogger(JdbcStreamAudit.class);
    private static final String INSERT = """
            INSERT INTO display_audit_log
              (log_id, trace_id, event_type, log_level, service_version, operator_role, operator_ref,
               room_id, layout_version, error_code, reason_code, occurred_at)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """;
    private final JdbcOperations jdbc;
    private final String serviceVersion;

    public JdbcStreamAudit(JdbcOperations jdbc, String serviceVersion) {
        if (serviceVersion == null || serviceVersion.isBlank()
                || serviceVersion.codePointCount(0, serviceVersion.length()) > 32) {
            throw new IllegalArgumentException("审计服务版本必须为 1 至 32 个字符且不能全为空白");
        }
        this.jdbc = Objects.requireNonNull(jdbc);
        this.serviceVersion = serviceVersion;
    }

    @Override
    public void record(UUID traceId, Caller caller, String roomId, SeatStreamService.Denial denial,
                       Instant occurredAt) {
        String event = switch (denial) {
            case UNAUTHENTICATED, FORBIDDEN -> "SECURITY_DENIED";
            case ROOM_UNAVAILABLE, PAGE_CONFLICT -> "ACCESS_DENIED";
            case LAYOUT_NOT_FOUND, LAYOUT_CONFLICT, DEPENDENCY_UNAVAILABLE -> "SYNC_FAILED";
        };
        write(traceId, event, "WARN", caller, roomId, null, denial.code, denial.name(), occurredAt);
    }

    @Override
    public void closed(UUID traceId, Caller caller, String roomId, long layoutVersion, String reason,
                       Instant occurredAt) {
        write(traceId, "ROOM_CLOSED", "WARN", caller, roomId, layoutVersion, 40302, reason, occurredAt);
    }

    private void write(UUID traceId, String event, String level, Caller caller, String roomId,
                       Long layoutVersion, int errorCode, String reason, Instant occurredAt) {
        String role = "ANONYMOUS";
        String operator = "ANONYMOUS";
        if (caller != null && present(caller.role(), 24) && present(caller.operatorRef(), 64)) {
            role = caller.role();
            operator = caller.operatorRef();
        }
        try {
            jdbc.update(INSERT, UUID.randomUUID().toString(), traceId.toString(), event, level,
                    serviceVersion, role, operator, roomId, layoutVersion, errorCode, reason,
                    LocalDateTime.ofInstant(occurredAt, ZoneOffset.UTC));
        } catch (DataAccessException unavailable) {
            // 审计库故障不能改变拒绝或断流结论。只输出白名单字段，不输出 SQL、异常内容或用户标识。
            LOG.atError().addKeyValue("service", "seatmap-service")
                    .addKeyValue("environment", System.getenv().getOrDefault("APP_ENV", "unknown"))
                    .addKeyValue("event", event).addKeyValue("traceId", traceId)
                    .addKeyValue("route", "/api/v1/seatmap/rooms/{roomId}/stream")
                    .addKeyValue("status", errorCode / 100).addKeyValue("code", errorCode)
                    .addKeyValue("outcome", "FAILURE").log("流式订阅审计写入失败");
        }
    }

    private static boolean present(String value, int max) {
        return value != null && !value.isBlank() && value.codePointCount(0, value.length()) <= max;
    }
}
