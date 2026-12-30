package cn.edu.cumt.campus.search.application;

import cn.edu.cumt.campus.search.domain.exception.BizException;
import cn.edu.cumt.campus.search.domain.exception.ErrorCode;
import cn.edu.cumt.campus.search.domain.model.student.StudentAccount;
import cn.edu.cumt.campus.search.domain.model.student.StoredChatHistory;
import cn.edu.cumt.campus.search.domain.port.StudentChatHistoryRepository;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;

/**
 * 学生对话记录持久化：按学生账号保存/读取/清空最近 80 条对话快照。
 */
@Service
public class StudentChatHistoryService {

    private static final int MAX_STORED_MESSAGES = 80;
    private static final int MAX_HISTORY_JSON_BYTES = 512 * 1024;
    private static final int MAX_ANONYMOUS_SESSION_LENGTH = 128;

    private final StudentSessionService sessionService;
    private final StudentChatHistoryRepository historyRepository;
    private final ObjectMapper objectMapper;

    public StudentChatHistoryService(StudentSessionService sessionService,
                                     StudentChatHistoryRepository historyRepository,
                                     ObjectMapper objectMapper) {
        this.sessionService = sessionService;
        this.historyRepository = historyRepository;
        this.objectMapper = objectMapper;
    }

    public StudentChatHistoryView getChatHistory(String token) {
        StudentAccount account = sessionService.authenticate(token);
        StoredChatHistory stored = historyRepository.findByUserId(account.id()).orElse(null);
        if (stored == null) {
            return new StudentChatHistoryView(objectMapper.createArrayNode(), "");
        }
        JsonNode messages;
        try {
            messages = objectMapper.readTree(stored.messagesJson());
            if (messages == null || !messages.isArray()) {
                messages = objectMapper.createArrayNode();
            }
        } catch (JsonProcessingException ex) {
            messages = objectMapper.createArrayNode();
        }
        return new StudentChatHistoryView(messages, stored.anonymousSessionId() == null ? "" : stored.anonymousSessionId());
    }

    @Transactional
    public StudentChatHistoryView saveChatHistory(String token, JsonNode messages, String anonymousSessionIdRaw) {
        StudentAccount account = sessionService.authenticate(token);
        validateMessages(messages);
        String anonymousSessionId = normalizeAnonymousSessionId(anonymousSessionIdRaw);
        if (messages.isEmpty()) {
            historyRepository.deleteByUserId(account.id());
            return new StudentChatHistoryView(objectMapper.createArrayNode(), "");
        }
        String json;
        try {
            json = objectMapper.writeValueAsString(messages);
        } catch (JsonProcessingException ex) {
            throw new BizException(ErrorCode.BAD_REQUEST, "对话记录格式非法");
        }
        if (json.getBytes(StandardCharsets.UTF_8).length > MAX_HISTORY_JSON_BYTES) {
            throw new BizException(ErrorCode.BAD_REQUEST, "对话记录过大，UTF-8 编码后最多 512 KiB");
        }
        historyRepository.upsert(account.id(), anonymousSessionId, json,
                Instant.now().truncatedTo(ChronoUnit.MICROS));
        return new StudentChatHistoryView(messages, anonymousSessionId);
    }

    @Transactional
    public void clearChatHistory(String token) {
        StudentAccount account = sessionService.authenticate(token);
        historyRepository.deleteByUserId(account.id());
    }

    private void validateMessages(JsonNode messages) {
        if (messages == null || !messages.isArray()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "messages 必须为数组");
        }
        if (messages.size() > MAX_STORED_MESSAGES) {
            throw new BizException(ErrorCode.BAD_REQUEST, "对话记录最多保留最近 80 条");
        }
        for (JsonNode item : messages) {
            if (item == null || !item.isObject()) {
                throw new BizException(ErrorCode.BAD_REQUEST, "对话消息格式非法");
            }
            JsonNode role = item.get("role");
            if (role == null || !role.isTextual()
                    || (!"user".equals(role.asText()) && !"assistant".equals(role.asText()))) {
                throw new BizException(ErrorCode.BAD_REQUEST, "对话消息角色非法");
            }
        }
    }

    private String normalizeAnonymousSessionId(String raw) {
        if (raw == null) {
            return "";
        }
        String normalized = raw.trim();
        int length = normalized.codePointCount(0, normalized.length());
        if (length < 1 || length > MAX_ANONYMOUS_SESSION_LENGTH) {
            throw new BizException(ErrorCode.BAD_REQUEST, "anonymousSessionId 长度非法（1~128）");
        }
        if (normalized.codePoints().anyMatch(cp -> Character.isISOControl(cp) || cp == 0x2028 || cp == 0x2029)) {
            throw new BizException(ErrorCode.BAD_REQUEST, "anonymousSessionId 包含非法控制字符");
        }
        return normalized;
    }
}