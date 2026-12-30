package cn.edu.cumt.campus.search.domain.port;

import cn.edu.cumt.campus.search.domain.model.student.StoredChatHistory;

import java.time.Instant;
import java.util.Optional;

public interface StudentChatHistoryRepository {

    Optional<StoredChatHistory> findByUserId(String userId);

    void upsert(String userId, String anonymousSessionId, String messagesJson, Instant updatedAt);

    void deleteByUserId(String userId);
}