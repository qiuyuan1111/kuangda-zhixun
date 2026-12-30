package cn.edu.cumt.campus.search.application;

import cn.edu.cumt.campus.search.domain.exception.BizException;
import cn.edu.cumt.campus.search.domain.exception.ErrorCode;
import cn.edu.cumt.campus.search.domain.model.student.StudentAccount;
import cn.edu.cumt.campus.search.domain.port.SessionTokenPort;
import cn.edu.cumt.campus.search.domain.port.StudentAccountRepository;
import cn.edu.cumt.campus.search.domain.port.StudentSessionRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

/**
 * 学生服务端会话：签发/校验/吊销会话令牌，供账号资料与对话历史等应用服务复用。
 */
@Service
public class StudentSessionService {

    private final StudentAccountRepository accountRepository;
    private final StudentSessionRepository sessionRepository;
    private final SessionTokenPort tokenPort;
    private final long sessionTtlDays;

    public StudentSessionService(StudentAccountRepository accountRepository,
                                 StudentSessionRepository sessionRepository,
                                 SessionTokenPort tokenPort,
                                 @Value("${campus.search.student.session-ttl-days:30}") long sessionTtlDays) {
        this.accountRepository = accountRepository;
        this.sessionRepository = sessionRepository;
        this.tokenPort = tokenPort;
        this.sessionTtlDays = Math.max(1, sessionTtlDays);
    }

    @Transactional
    public StudentAuthSession issue(StudentAccount account) {
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        String token = tokenPort.issue();
        Instant expiresAt = now.plus(sessionTtlDays, ChronoUnit.DAYS);
        sessionRepository.insert(tokenPort.digest(token), account.id(), now, expiresAt);
        return new StudentAuthSession(token, expiresAt, account);
    }

    @Transactional
    public StudentAccount authenticate(String token) {
        if (token == null || token.isBlank() || token.length() > 128) {
            throw new BizException(ErrorCode.UNAUTHORIZED, "请先登录学生账号");
        }
        String tokenHash = tokenPort.digest(token.trim());
        Instant now = Instant.now();
        String userId = sessionRepository.findActiveUserId(tokenHash, now)
                .orElseThrow(() -> new BizException(ErrorCode.UNAUTHORIZED, "登录状态已失效，请重新登录"));
        StudentAccount account = accountRepository.findById(userId)
                .orElseThrow(() -> new BizException(ErrorCode.UNAUTHORIZED, "登录状态已失效，请重新登录"));
        sessionRepository.touch(tokenHash, now);
        return account;
    }

    @Transactional
    public void logout(String token) {
        if (token == null || token.isBlank()) {
            return;
        }
        sessionRepository.revoke(tokenPort.digest(token.trim()), Instant.now());
    }
}