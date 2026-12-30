package cn.edu.cumt.campus.search.infrastructure.student;

import cn.edu.cumt.campus.search.domain.exception.DuplicateStudentNoException;
import cn.edu.cumt.campus.search.domain.model.student.StudentAccount;
import cn.edu.cumt.campus.search.domain.model.student.StudentCredential;
import cn.edu.cumt.campus.search.domain.port.StudentAccountRepository;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

/**
 * C 自有库 campus_search.student_account 仓库。
 */
@Repository
public class JdbcStudentAccountRepository implements StudentAccountRepository {

    private static final String SELECT_ACCOUNT = """
            SELECT user_id, student_no, name, avatar, password_hash, created_at
            FROM student_account
            WHERE student_no = ?
            """;

    private static final String SELECT_BY_ID = """
            SELECT user_id, student_no, name, avatar, created_at
            FROM student_account
            WHERE user_id = ?
            """;

    private static final String INSERT = """
            INSERT INTO student_account
            (user_id, student_no, name, avatar, password_hash, created_at, updated_at)
            VALUES (?, ?, ?, ?, ?, ?, ?)
            """;

    private static final String UPDATE_PROFILE = """
            UPDATE student_account SET name = ?, avatar = ?, updated_at = ?
            WHERE user_id = ?
            """;

    private final JdbcTemplate jdbc;

    public JdbcStudentAccountRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<StudentCredential> findByStudentNo(String studentNo) {
        List<StudentCredential> rows = jdbc.query(SELECT_ACCOUNT, (rs, rowNum) -> new StudentCredential(
                rs.getString("password_hash"),
                new StudentAccount(
                        rs.getString("user_id"),
                        rs.getString("student_no"),
                        rs.getString("name"),
                        rs.getString("avatar"),
                        toInstant(rs.getTimestamp("created_at"))
                )
        ), studentNo);
        return rows.stream().findFirst();
    }

    @Override
    public Optional<StudentAccount> findById(String userId) {
        List<StudentAccount> rows = jdbc.query(SELECT_BY_ID, (rs, rowNum) -> new StudentAccount(
                rs.getString("user_id"),
                rs.getString("student_no"),
                rs.getString("name"),
                rs.getString("avatar"),
                toInstant(rs.getTimestamp("created_at"))
        ), userId);
        return rows.stream().findFirst();
    }

    @Override
    public void insert(StudentAccount account, String passwordHash) {
        LocalDateTime createdAt = toUtc(account.createdAt());
        try {
            jdbc.update(INSERT,
                    account.id(), account.studentNo(), account.name(), account.avatar(),
                    passwordHash, createdAt, createdAt);
        } catch (DuplicateKeyException ex) {
            throw new DuplicateStudentNoException("学号已存在: " + account.studentNo(), ex);
        }
    }

    @Override
    public void updateProfile(String userId, String name, String avatar, Instant updatedAt) {
        jdbc.update(UPDATE_PROFILE, name, avatar, toUtc(updatedAt), userId);
    }

    private static LocalDateTime toUtc(Instant instant) {
        return LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    private static Instant toInstant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }
}