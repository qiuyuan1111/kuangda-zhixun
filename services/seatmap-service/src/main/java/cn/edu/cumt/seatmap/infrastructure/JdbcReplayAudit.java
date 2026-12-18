package cn.edu.cumt.seatmap.infrastructure;

import cn.edu.cumt.seatmap.application.SeatMapReplay;
import cn.edu.cumt.seatmap.application.SeatMapReplay.Caller;
import cn.edu.cumt.seatmap.application.SeatMapReplay.Denial;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcOperations;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;

public final class JdbcReplayAudit implements SeatMapReplay.Audit {
    private static final Logger LOG = LoggerFactory.getLogger(JdbcReplayAudit.class);
    private static final String INSERT = """
            INSERT INTO display_audit_log
              (log_id, trace_id, event_type, log_level, service_version, operator_role, operator_ref,
               room_id, layout_version, error_code, reason_code, target_at, occurred_at)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """;
    private final JdbcOperations jdbc;
    private final String serviceVersion;

    public JdbcReplayAudit(JdbcOperations jdbc, String serviceVersion) {
        if (serviceVersion == null || serviceVersion.isBlank()
                || serviceVersion.codePointCount(0, serviceVersion.length()) > 32) {
            throw new IllegalArgumentException("审计服务版本必须为 1 至 32 个字符且不能全为空白");
        }
        this.jdbc = jdbc;
        this.serviceVersion = serviceVersion;
    }

    @Override
    public void record(UUID traceId, Caller caller, String roomId, OffsetDateTime at, Denial denial,
                       Long layoutVersion, Instant occurredAt) {
        boolean security = denial == Denial.UNAUTHENTICATED || denial == Denial.FORBIDDEN;
        String eventType = security ? "SECURITY_DENIED"
                : denial == Denial.DEPENDENCY_UNAVAILABLE ? "SYNC_FAILED" : "REPLAY_ACCESS";
        String role = caller == null || caller.role() == null || caller.role().isBlank()
                ? "ANONYMOUS" : caller.role();
        String ref = caller == null || caller.operatorRef() == null || caller.operatorRef().isBlank()
                ? "ANONYMOUS" : caller.operatorRef();
        int errorCode = denial == null ? 0 : denial.code;
        String reason = denial == null ? "REPLAY_ACCESS" : denial.name();
        String room = roomId == null || roomId.isBlank() ? null : roomId;
        try {
            jdbc.update(INSERT, UUID.randomUUID().toString(), traceId.toString(),
                    eventType, denial == null ? "INFO" : "WARN",
                    serviceVersion, role, ref, room, layoutVersion, errorCode, reason,
                    at == null ? null : LocalDateTime.ofInstant(at.toInstant(), ZoneOffset.UTC),
                    LocalDateTime.ofInstant(occurredAt, ZoneOffset.UTC));
        } catch (DataAccessException unavailable) {
            LOG.atError().addKeyValue("service", "seatmap-service")
                    .addKeyValue("environment", System.getenv().getOrDefault("APP_ENV", "unknown"))
                    .addKeyValue("event", "REPLAY_AUDIT_WRITE_FAILED")
                    .addKeyValue("traceId", traceId)
                    .addKeyValue("route", "/api/v1/seatmap/rooms/{roomId}/replay")
                    .addKeyValue("code", errorCode)
                    .addKeyValue("outcome", denial == null ? "SUCCESS" : "DENIED")
                    .log("回放审计写入失败");
        }
    }
}
