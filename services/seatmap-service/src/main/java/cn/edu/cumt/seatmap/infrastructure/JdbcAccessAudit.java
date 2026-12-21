package cn.edu.cumt.seatmap.infrastructure;

import cn.edu.cumt.seatmap.application.SeatMapQuery.AccessAudit;
import cn.edu.cumt.seatmap.application.SeatMapQuery.Caller;
import cn.edu.cumt.seatmap.application.SeatMapQuery.Denial;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcOperations;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.UUID;

public final class JdbcAccessAudit implements AccessAudit {
    private static final Logger LOG = LoggerFactory.getLogger(JdbcAccessAudit.class);
    private static final String INSERT = """
            INSERT INTO display_audit_log
              (log_id, trace_id, event_type, log_level, service_version, operator_role, operator_ref,
               room_id, error_code, reason_code, occurred_at)
            VALUES (?, ?, ?, 'WARN', ?, ?, ?, ?, ?, ?, ?)
            """;

    private final JdbcOperations jdbc;
    private final String serviceVersion;

    public JdbcAccessAudit(JdbcOperations jdbc, String serviceVersion) {
        if (serviceVersion == null || serviceVersion.isBlank()
                || serviceVersion.codePointCount(0, serviceVersion.length()) > 32) {
            throw new IllegalArgumentException("审计服务版本必须为 1 至 32 个字符且不能全为空白");
        }
        this.jdbc = jdbc;
        this.serviceVersion = serviceVersion;
    }

    @Override
    public void record(UUID traceId, Caller caller, String roomId, Denial denial, Instant occurredAt) {
        String event = switch (denial) {
            case ROOM_UNAVAILABLE -> "ACCESS_DENIED";
            case FORBIDDEN, UNAUTHENTICATED -> "SECURITY_DENIED";
            case LAYOUT_NOT_FOUND, LAYOUT_CONFLICT, DEPENDENCY_UNAVAILABLE -> "SYNC_FAILED";
        };
        try {
            jdbc.update(INSERT, UUID.randomUUID().toString(), traceId.toString(), event,
                    serviceVersion, caller == null ? "ANONYMOUS" : caller.role(),
                    caller == null ? "ANONYMOUS" : caller.operatorRef(), roomId, denial.code, denial.name(),
                    LocalDateTime.ofInstant(occurredAt, ZoneOffset.UTC));
        } catch (DataAccessException unavailable) {
            // 审计库故障不能改变拒绝结论。只记录告警白名单，不输出 SQL、异常内容或用户标识。
            LOG.atError().addKeyValue("service", "seatmap-service")
                    .addKeyValue("environment", System.getenv().getOrDefault("APP_ENV", "unknown"))
                    .addKeyValue("event", event).addKeyValue("traceId", traceId)
                    .addKeyValue("route", "/api/v1/seatmap/rooms/{roomId}")
                    .addKeyValue("status", denial.code / 100).addKeyValue("code", denial.code)
                    .addKeyValue("outcome", "DENIED").log("拒绝审计写入失败");
        }
    }
}
