package cn.edu.cumt.seatmap.infrastructure;

import cn.edu.cumt.seatmap.application.SeatMapQuery.Caller;
import cn.edu.cumt.seatmap.application.SeatMapQuery.Denial;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** 显式指定 -Dtest=JdbcAccessAuditIT，在本机隔离空库验证冻结迁移和实际审计行。 */
class JdbcAccessAuditIT {
    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void auditFailurePreservesDenialWithoutLoggingPrivateDetails(CapturedOutput output) {
        var broken = new JdbcTemplate() {
            @Override
            public int update(String sql, Object... args) {
                throw new DataAccessResourceFailureException("private-sql-detail");
            }
        };
        var audit = new JdbcAccessAudit(broken, "test");
        audit.record(UUID.randomUUID(), new Caller("STUDENT", "private-ref", "session-a", true),
                "B2-B203", Denial.ROOM_UNAVAILABLE, Instant.EPOCH);
        assertThat(output.getAll()).contains("拒绝审计写入失败").doesNotContain("private-ref", "private-sql-detail");
    }

    @Test
    void insertsOnlyDenialMetadataInUtc() {
        int port = Integer.parseInt(System.getenv("SEATMAP_TEST_MYSQL_PORT"));
        var db = new DriverManagerDataSource("jdbc:mysql://127.0.0.1:" + port
                + "/campus_seatmap?connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true",
                System.getenv("SEATMAP_TEST_MYSQL_USER"), System.getenv("SEATMAP_TEST_MYSQL_PASSWORD"));
        var jdbc = new JdbcTemplate(db);
        assertThat(jdbc.queryForList("SHOW TABLES")).as("仅允许本机隔离空库").isEmpty();
        var flyway = Flyway.configure().dataSource(db)
                .locations("filesystem:../../database/seatmap/migration").load();
        flyway.migrate();
        flyway.validate();
        assertThat(flyway.migrate().migrationsExecuted).isZero();

        var audit = new JdbcAccessAudit(jdbc, "test");
        var trace = UUID.randomUUID();
        var time = Instant.parse("2026-12-16T02:30:00.123Z");
        audit.record(trace, new Caller("STUDENT", "anonymous-ref", "session-a", true),
                "B2-B203", Denial.ROOM_UNAVAILABLE, time);
        audit.record(trace, null, "B2-B203", Denial.UNAUTHENTICATED, time);
        var rows = jdbc.queryForList("SELECT * FROM display_audit_log WHERE trace_id = ? ORDER BY audit_id",
                trace.toString());
        assertThat(rows).hasSize(2);
        assertThat(rows.getFirst()).containsEntry("event_type", "ACCESS_DENIED")
                .containsEntry("operator_ref", "anonymous-ref").containsEntry("room_id", "B2-B203")
                .containsEntry("reason_code", "ROOM_UNAVAILABLE").containsEntry("error_code", 40302L)
                .containsEntry("occurred_at", LocalDateTime.parse("2026-12-16T02:30:00.123"))
                .containsEntry("layout_version", null);
        assertThat(rows.getLast()).containsEntry("event_type", "SECURITY_DENIED")
                .containsEntry("operator_ref", "ANONYMOUS").containsEntry("error_code", 40101L);
    }
}
