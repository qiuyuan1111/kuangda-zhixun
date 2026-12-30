package cn.edu.cumt.campus.search.infrastructure.student;

import cn.edu.cumt.campus.search.domain.port.StudentSessionRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

/**
 * C 自有库 campus_search.student_session 仓库；只保存令牌 SHA-256 摘要。
 */
@Repository
public class JdbcStudentSessionRepository implements StudentSessionRepository {

    private static final String INSERT = """
            INSERT INTO student_session
            (token_hash, user_id, created_at, expires_at, last_seen_at)
            VALUES (?, ?, ?, ?, ?)
            """;

    private static final String SELECT_ACTIVE = """
            SELECT user_id FROM student_session
            WHERE token_hash = ? AND revoked_at IS NULL AND expires_at > ?
            """;

    private static final String TOUCH = """
            UPDATE student_session SET last_seen_at = ? WHERE token_hash = ?
            """;

    private static final String REVOKE = """
            UPDATE student_session SET revoked_at = ?
            WHERE token_hash = ? AND revoked_at IS NULL
            """;

    private final JdbcTemplate jdbc;

    public JdbcStudentSessionRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void insert(String tokenHash, String userId, Instant createdAt, Instant expiresAt) {
        LocalDateTime created = toUtc(createdAt);
        jdbc.update(INSERT, tokenHash, userId, created, toUtc(expiresAt), created);
    }

    @Override
    public Optional<String> findActiveUserId(String tokenHash, Instant now) {
        List<String> rows = jdbc.query(SELECT_ACTIVE,
                (rs, rowNum) -> rs.getString("user_id"), tokenHash, toUtc(now));
        return rows.stream().findFirst();
    }

    @Override
    public void touch(String tokenHash, Instant now) {
        jdbc.update(TOUCH, toUtc(now), tokenHash);
    }

    @Override
    public void revoke(String tokenHash, Instant revokedAt) {
        jdbc.update(REVOKE, toUtc(revokedAt), tokenHash);
    }

    private static LocalDateTime toUtc(Instant instant) {
        return LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
    }
}