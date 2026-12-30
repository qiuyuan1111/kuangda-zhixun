package cn.edu.cumt.campus.search.infrastructure.student;

import cn.edu.cumt.campus.search.domain.model.student.StoredChatHistory;
import cn.edu.cumt.campus.search.domain.port.StudentChatHistoryRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

/**
 * C 自有库 campus_search.student_chat_history 仓库；每个学生账号一条最近对话快照。
 */
@Repository
public class JdbcStudentChatHistoryRepository implements StudentChatHistoryRepository {

    private static final String SELECT = """
            SELECT anonymous_session_id, messages_json
            FROM student_chat_history
            WHERE user_id = ?
            """;

    private static final String UPSERT = """
            INSERT INTO student_chat_history
            (user_id, anonymous_session_id, messages_json, updated_at)
            VALUES (?, ?, ?, ?)
            ON DUPLICATE KEY UPDATE
              anonymous_session_id = VALUES(anonymous_session_id),
              messages_json = VALUES(messages_json),
              updated_at = VALUES(updated_at)
            """;

    private static final String DELETE = """
            DELETE FROM student_chat_history WHERE user_id = ?
            """;

    private final JdbcTemplate jdbc;

    public JdbcStudentChatHistoryRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<StoredChatHistory> findByUserId(String userId) {
        List<StoredChatHistory> rows = jdbc.query(SELECT, (rs, rowNum) -> new StoredChatHistory(
                rs.getString("anonymous_session_id"),
                rs.getString("messages_json")
        ), userId);
        return rows.stream().findFirst();
    }

    @Override
    public void upsert(String userId, String anonymousSessionId, String messagesJson, Instant updatedAt) {
        jdbc.update(UPSERT, userId, anonymousSessionId, messagesJson,
                LocalDateTime.ofInstant(updatedAt, ZoneOffset.UTC));
    }

    @Override
    public void deleteByUserId(String userId) {
        jdbc.update(DELETE, userId);
    }
}