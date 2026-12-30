package cn.edu.cumt.campus.search.application;

import cn.edu.cumt.campus.search.domain.exception.BizException;
import cn.edu.cumt.campus.search.domain.exception.DuplicateStudentNoException;
import cn.edu.cumt.campus.search.domain.exception.ErrorCode;
import cn.edu.cumt.campus.search.domain.model.student.StudentAccount;
import cn.edu.cumt.campus.search.domain.model.student.StudentCredential;
import cn.edu.cumt.campus.search.domain.port.StudentAccountRepository;
import cn.edu.cumt.campus.search.domain.port.StudentSessionRepository;
import cn.edu.cumt.campus.search.infrastructure.security.BcryptPasswordHasher;
import cn.edu.cumt.campus.search.infrastructure.security.StudentSessionTokenAdapter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StudentAccountServiceTest {

    private InMemoryAccounts accounts;
    private InMemorySessions sessions;
    private StudentAccountService service;

    @BeforeEach
    void setUp() {
        accounts = new InMemoryAccounts();
        sessions = new InMemorySessions();
        StudentSessionService sessionService = new StudentSessionService(
                accounts, sessions, new StudentSessionTokenAdapter(), 30);
        service = new StudentAccountService(accounts, new BcryptPasswordHasher(), sessionService,
                new LoginAttemptLimiter());
    }

    @Test
    void registerStoresHashAndReturnsWorkingSession() {
        StudentAuthSession session = service.register("20261234", "张三", "secret1", "secret1", "preset:panda");

        assertNotNull(session.token());
        assertTrue(session.token().length() >= 40);
        assertEquals("20261234", session.account().studentNo());
        assertEquals("preset:panda", session.account().avatar());
        String storedHash = accounts.byStudentNo.get("20261234").passwordHash();
        assertTrue(storedHash.startsWith("$2"));
        assertFalse(storedHash.contains("secret1"));
        assertEquals(session.account().id(), service.me(session.token()).id());
        assertEquals(session.account().id(), service.me("  " + session.token() + "  ").id());
    }

    @Test
    void duplicateStudentNoIsConflictAndRegistrationInputIsValidated() {
        service.register("20261234", "张三", "secret1", "secret1", "preset:panda");

        BizException duplicate = assertThrows(BizException.class,
                () -> service.register("20261234", "李四", "secret1", "secret1", "preset:fox"));
        assertEquals(ErrorCode.CONFLICT, duplicate.getErrorCode());

        BizException mismatch = assertThrows(BizException.class,
                () -> service.register("20261235", "李四", "secret1", "secret2", "preset:fox"));
        assertEquals(ErrorCode.BAD_REQUEST, mismatch.getErrorCode());

        BizException badAvatar = assertThrows(BizException.class,
                () -> service.register("20261236", "李四", "secret1", "secret1", "data:image/svg+xml;base64,AAAA"));
        assertEquals(ErrorCode.BAD_REQUEST, badAvatar.getErrorCode());
    }

    @Test
    void loginChecksPasswordCaseInsensitiveStudentNoAndLogoutRevokesToken() {
        StudentAuthSession registered = service.register("Student_01", "张三", "secret1", "secret1", "preset:book");
        service.logout(registered.token());

        BizException expired = assertThrows(BizException.class, () -> service.me(registered.token()));
        assertEquals(ErrorCode.UNAUTHORIZED, expired.getErrorCode());

        BizException wrong = assertThrows(BizException.class, () -> service.login("student_01", "wrong12"));
        assertEquals(ErrorCode.UNAUTHORIZED, wrong.getErrorCode());

        StudentAuthSession loggedIn = service.login("STUDENT_01", "secret1");
        assertEquals("student_01", loggedIn.account().studentNo());
        assertEquals("张三", service.me(loggedIn.token()).name());
    }

    @Test
    void fiveFailedLoginsLockForFifteenMinutes() {
        MutableClock clock = new MutableClock(Instant.parse("2026-12-28T00:00:00Z"));
        StudentSessionService sessionService = new StudentSessionService(
                accounts, sessions, new StudentSessionTokenAdapter(), 30);
        StudentAccountService limitedService = new StudentAccountService(
                accounts, new BcryptPasswordHasher(), sessionService, new LoginAttemptLimiter(clock));
        limitedService.register("20261235", "李四", "secret1", "secret1", "preset:fox");

        for (int i = 0; i < 5; i++) {
            BizException wrong = assertThrows(BizException.class,
                    () -> limitedService.login("20261235", "wrong12"));
            assertEquals(ErrorCode.UNAUTHORIZED, wrong.getErrorCode());
        }

        BizException blocked = assertThrows(BizException.class,
                () -> limitedService.login("20261235", "secret1"));
        assertEquals(ErrorCode.TOO_MANY_REQUESTS, blocked.getErrorCode());

        clock.advance(Duration.ofMinutes(15).plusSeconds(1));
        StudentAuthSession unlocked = limitedService.login("20261235", "secret1");
        assertNotNull(unlocked.token());
    }

    @Test
    void updateProfilePersistsNameAndAvatar() {
        StudentAuthSession session = service.register("20261234", "张三", "secret1", "secret1", "preset:panda");

        StudentAccount updated = service.updateProfile(session.token(), "张三丰", "data:image/png;base64,AAAA");

        assertEquals("张三丰", updated.name());
        assertEquals("data:image/png;base64,AAAA", updated.avatar());
        assertEquals("张三丰", service.me(session.token()).name());
        assertEquals("data:image/png;base64,AAAA", service.me(session.token()).avatar());
    }

    @Test
    void concurrentDuplicateInsertIsMappedToConflict() {
        InMemoryAccounts failing = new InMemoryAccounts() {
            @Override
            public void insert(StudentAccount account, String passwordHash) {
                throw new DuplicateStudentNoException("duplicate", null);
            }
        };
        StudentSessionService sessionService = new StudentSessionService(
                failing, sessions, new StudentSessionTokenAdapter(), 30);
        StudentAccountService conflictService = new StudentAccountService(
                failing, new BcryptPasswordHasher(), sessionService, new LoginAttemptLimiter());

        BizException error = assertThrows(BizException.class,
                () -> conflictService.register("20261234", "张三", "secret1", "secret1", "preset:panda"));
        assertEquals(ErrorCode.CONFLICT, error.getErrorCode());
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

    private static final class MutableClock extends Clock {
        private Instant now;
        private final ZoneId zone = ZoneOffset.UTC;

        private MutableClock(Instant now) {
            this.now = now;
        }

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return zone;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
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