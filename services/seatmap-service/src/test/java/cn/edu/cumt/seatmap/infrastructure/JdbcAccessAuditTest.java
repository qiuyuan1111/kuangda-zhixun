package cn.edu.cumt.seatmap.infrastructure;

import cn.edu.cumt.seatmap.application.SeatMapQuery.Caller;
import cn.edu.cumt.seatmap.application.SeatMapQuery.Denial;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

class JdbcAccessAuditTest {
    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "012345678901234567890123456789012"})
    void rejectsMissingOrOversizedVersionAtConstruction(String version) {
        assertThatIllegalArgumentException().isThrownBy(() -> new JdbcAccessAudit(new JdbcTemplate(), version));
    }

    @ParameterizedTest
    @EnumSource(value = Denial.class, names = {"LAYOUT_NOT_FOUND", "LAYOUT_CONFLICT", "DEPENDENCY_UNAVAILABLE"})
    void snapshotFailuresAreAuditedAsSyncFailed(Denial denial) {
        var captured = new AtomicReference<Object[]>();
        var jdbc = new JdbcTemplate() {
            @Override
            public int update(String sql, Object... args) {
                captured.set(args);
                return 1;
            }
        };
        var trace = UUID.randomUUID();
        new JdbcAccessAudit(jdbc, "test").record(trace, new Caller("STUDENT", "student-ref", "session-a", true),
                "B2-B203", denial, Instant.parse("2026-12-16T02:30:00Z"));

        Object[] args = captured.get();
        assertThat(args).hasSize(10);
        assertThat(UUID.fromString((String) args[0]).toString()).isEqualTo(args[0]);
        assertThat(args).containsExactly(args[0], trace.toString(), "SYNC_FAILED", "test", "STUDENT",
                "student-ref", "B2-B203", denial.code, denial.name(),
                LocalDateTime.parse("2026-12-16T02:30:00"));
    }
}
