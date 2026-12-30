package cn.edu.cumt.campus.search.application;

import cn.edu.cumt.campus.search.domain.exception.BizException;
import cn.edu.cumt.campus.search.domain.exception.ErrorCode;
import cn.edu.cumt.campus.search.domain.model.student.StudentAccount;
import cn.edu.cumt.campus.search.domain.model.student.StudentCredential;
import cn.edu.cumt.campus.search.domain.model.student.StoredChatHistory;
import cn.edu.cumt.campus.search.domain.port.StudentAccountRepository;
import cn.edu.cumt.campus.search.domain.port.StudentChatHistoryRepository;
import cn.edu.cumt.campus.search.domain.port.StudentSessionRepository;
import cn.edu.cumt.campus.search.infrastructure.security.BcryptPasswordHasher;
import cn.edu.cumt.campus.search.infrastructure.security.StudentSessionTokenAdapter;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StudentChatHistoryServiceTest {

    private Map<String, StoredChatHistory> histories;
    private StudentAccountService accountService;
    private StudentChatHistoryService chatService;
    private ObjectMapper objectMapper;

    @BeforeEach
    void setUp() {
        histories = new HashMap<>();
        InMemoryAccounts accounts = new InMemoryAccounts();
        InMemorySessions sessions = new InMemorySessions();
        StudentSessionService sessionService = new StudentSessionService(
                accounts, sessions, new StudentSessionTokenAdapter(), 30);
        accountService = new StudentAccountService(accounts, new BcryptPasswordHasher(), sessionService,
                new LoginAttemptLimiter());
        objectMapper = new ObjectMapper();
        StudentChatHistoryRepository historyRepository = new StudentChatHistoryRepository() {
            @Override
            public Optional<StoredChatHistory> findByUserId(String userId) {
                return Optional.ofNullable(histories.get(userId));
            }

            @Override
            public void upsert(String userId, String anonymousSessionId, String messagesJson, Instant updatedAt) {
                histories.put(userId, new StoredChatHistory(anonymousSessionId, messagesJson));
            }

            @Override
            public void deleteByUserId(String userId) {
                histories.remove(userId);
            }
        };
        chatService = new StudentChatHistoryService(sessionService, historyRepository, objectMapper);
    }

    @Test
    void chatHistoryIsSavedReloadedAndClearedPerStudent() {
        StudentAuthSession first = accountService.register("20261234", "张三", "secret1", "secret1", "preset:panda");
        StudentAuthSession second = accountService.register("20261235", "李四", "secret1", "secret1", "preset:fox");

        ArrayNode messages = objectMapper.createArrayNode();
        messages.addObject().put("id", 1).put("role", "user").put("text", "明天10点博二有座吗");
        messages.addObject().put("id", 2).put("role", "assistant").put("text", "当前可推荐教室...");
        chatService.saveChatHistory(first.token(), messages, "session-1");

        StudentChatHistoryView loaded = chatService.getChatHistory(first.token());
        assertEquals(2, loaded.messages().size());
        assertEquals("明天10点博二有座吗", loaded.messages().get(0).get("text").asText());
        assertEquals("session-1", loaded.anonymousSessionId());
        assertTrue(chatService.getChatHistory(second.token()).messages().isEmpty());

        chatService.clearChatHistory(first.token());
        assertTrue(chatService.getChatHistory(first.token()).messages().isEmpty());
        assertNull(histories.get(first.account().id()));
    }

    @Test
    void chatHistoryRejectsInvalidPayloadAndUnauthenticatedAccess() {
        StudentAuthSession session = accountService.register("20261234", "张三", "secret1", "secret1", "preset:panda");

        BizException noAuth = assertThrows(BizException.class, () -> chatService.getChatHistory("bad-token"));
        assertEquals(ErrorCode.UNAUTHORIZED, noAuth.getErrorCode());

        ArrayNode tooMany = objectMapper.createArrayNode();
        for (int i = 0; i < 81; i++) {
            tooMany.addObject().put("id", i).put("role", "user").put("text", "x");
        }
        BizException tooManyError = assertThrows(BizException.class,
                () -> chatService.saveChatHistory(session.token(), tooMany, "s"));
        assertEquals(ErrorCode.BAD_REQUEST, tooManyError.getErrorCode());

        ArrayNode badRole = objectMapper.createArrayNode();
        badRole.addObject().put("id", 1).put("role", "system").put("text", "x");
        BizException roleError = assertThrows(BizException.class,
                () -> chatService.saveChatHistory(session.token(), badRole, "s"));
        assertEquals(ErrorCode.BAD_REQUEST, roleError.getErrorCode());
    }

    @Test
    void anonymousSessionIdRejectsBlankAndNormalizesNullAndTrimmedValue() {
        StudentAuthSession session = accountService.register("20261236", "王五", "secret1", "secret1", "preset:cat");
        ArrayNode messages = objectMapper.createArrayNode();
        messages.addObject().put("id", 1).put("role", "user").put("text", "教一有空座吗");

        for (String blank : new String[]{"", "   ", "\t\n"}) {
            BizException error = assertThrows(BizException.class,
                    () -> chatService.saveChatHistory(session.token(), messages, blank));
            assertEquals(ErrorCode.BAD_REQUEST, error.getErrorCode());
        }

        StudentChatHistoryView trimmed = chatService.saveChatHistory(session.token(), messages, "  session-1  ");
        assertEquals("session-1", trimmed.anonymousSessionId());
        assertEquals("session-1", chatService.getChatHistory(session.token()).anonymousSessionId());

        StudentChatHistoryView nullSession = chatService.saveChatHistory(session.token(), messages, null);
        assertEquals("", nullSession.anonymousSessionId());
        assertEquals("", chatService.getChatHistory(session.token()).anonymousSessionId());
    }

    @Test
    void emptyHistoryDeletesRecordAndReturnsEmptyAnonymousSessionId() {
        StudentAuthSession session = accountService.register("20261237", "赵六", "secret1", "secret1", "preset:cat");
        ArrayNode messages = objectMapper.createArrayNode();
        messages.addObject().put("id", 1).put("role", "user").put("text", "明天10点博二有座吗");
        chatService.saveChatHistory(session.token(), messages, "session-1");

        StudentChatHistoryView deleted = chatService.saveChatHistory(
                session.token(), objectMapper.createArrayNode(), "session-1");
        assertTrue(deleted.messages().isEmpty());
        assertEquals("", deleted.anonymousSessionId());
        assertNull(histories.get(session.account().id()));
        StudentChatHistoryView loaded = chatService.getChatHistory(session.token());
        assertTrue(loaded.messages().isEmpty());
        assertEquals("", loaded.anonymousSessionId());
    }

    @Test
    void chatHistoryEnforces512KiBUtf8ByteLimitInsteadOfJavaCharLength() throws Exception {
        StudentAuthSession session = accountService.register("20261238", "钱七", "secret1", "secret1", "preset:cat");
        int limit = 512 * 1024;

        ArrayNode withinLimit = objectMapper.createArrayNode();
        withinLimit.addObject().put("id", 1).put("role", "user").put("text", "座".repeat(174000));
        byte[] withinBytes = objectMapper.writeValueAsBytes(withinLimit);
        assertTrue(withinBytes.length <= limit);
        assertTrue(withinLimit.toString().length() < limit);
        StudentChatHistoryView saved = chatService.saveChatHistory(session.token(), withinLimit, "s-byte");
        assertEquals(174000, saved.messages().get(0).get("text").asText().length());

        ArrayNode overLimit = objectMapper.createArrayNode();
        overLimit.addObject().put("id", 1).put("role", "user").put("text", "座".repeat(175000));
        byte[] overBytes = objectMapper.writeValueAsBytes(overLimit);
        assertTrue(overBytes.length > limit);
        assertTrue(objectMapper.writeValueAsString(overLimit).length() < limit);
        BizException error = assertThrows(BizException.class,
                () -> chatService.saveChatHistory(session.token(), overLimit, "s-byte"));
        assertEquals(ErrorCode.BAD_REQUEST, error.getErrorCode());
        assertEquals(174000, chatService.getChatHistory(session.token()).messages().get(0).get("text").asText().length());
    }

    private static class InMemoryAccounts implements StudentAccountRepository {
        final Map<String, StudentCredential> byStudentNo = new HashMap<>();
        final Map<String, StudentCredential> byId = new HashMap<>();

        @Override
        public Optional<StudentCredential> findByStudentNo(String studentNo) {
            return Optional.ofNullable(byStudentNo.get(studentNo));
        }

        @Override
        public Optional<StudentAccount> findById(String userId) {
            return Optional.ofNullable(byId.get(userId)).map(StudentCredential::account);
        }

        @Override
        public void insert(StudentAccount account, String passwordHash) {
            StudentCredential credential = new StudentCredential(passwordHash, account);
            byStudentNo.put(account.studentNo(), credential);
            byId.put(account.id(), credential);
        }

        @Override
        public void updateProfile(String userId, String name, String avatar, Instant updatedAt) {
            StudentCredential old = byId.get(userId);
            StudentAccount updated = new StudentAccount(
                    old.account().id(), old.account().studentNo(), name, avatar, old.account().createdAt());
            StudentCredential credential = new StudentCredential(old.passwordHash(), updated);
            byId.put(userId, credential);
            byStudentNo.put(updated.studentNo(), credential);
        }
    }

    private static class InMemorySessions implements StudentSessionRepository {
        final Map<String, String> active = new HashMap<>();

        @Override
        public void insert(String tokenHash, String userId, Instant createdAt, Instant expiresAt) {
            active.put(tokenHash, userId);
        }

        @Override
        public Optional<String> findActiveUserId(String tokenHash, Instant now) {
            return Optional.ofNullable(active.get(tokenHash));
        }

        @Override
        public void touch(String tokenHash, Instant now) {
        }

        @Override
        public void revoke(String tokenHash, Instant revokedAt) {
            active.remove(tokenHash);
        }
    }
}