package cn.edu.cumt.campus.search.application;

import cn.edu.cumt.campus.search.domain.exception.BizException;
import cn.edu.cumt.campus.search.domain.exception.DuplicateStudentNoException;
import cn.edu.cumt.campus.search.domain.exception.ErrorCode;
import cn.edu.cumt.campus.search.domain.model.student.StudentAccount;
import cn.edu.cumt.campus.search.domain.model.student.StudentCredential;
import cn.edu.cumt.campus.search.domain.port.PasswordHasher;
import cn.edu.cumt.campus.search.domain.port.StudentAccountRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * 学生注册、登录与资料管理；会话签发/校验委托给 StudentSessionService。
 */
@Service
public class StudentAccountService {

    private static final Pattern STUDENT_NO_PATTERN = Pattern.compile("^[A-Za-z0-9_-]{4,20}$");
    private static final Set<String> AVATAR_PRESETS = Set.of(
            "preset:book", "preset:panda", "preset:fox", "preset:rabbit",
            "preset:cat", "preset:penguin", "preset:koala", "preset:bear");
    private static final String[] AVATAR_IMAGE_PREFIXES = {
            "data:image/png;base64,", "data:image/jpeg;base64,", "data:image/jpg;base64,",
            "data:image/webp;base64,", "data:image/gif;base64,"
    };
    private static final int MAX_AVATAR_DATA_URL_LENGTH = 1_500_000;
    private static final int MAX_AVATAR_DECODED_BYTES = 1024 * 1024;
    private static final int MIN_PASSWORD_LENGTH = 6;
    private static final int MAX_PASSWORD_LENGTH = 32;

    private final StudentAccountRepository accountRepository;
    private final PasswordHasher passwordHasher;
    private final StudentSessionService sessionService;
    private final LoginAttemptLimiter loginAttemptLimiter;

    public StudentAccountService(StudentAccountRepository accountRepository,
                                 PasswordHasher passwordHasher,
                                 StudentSessionService sessionService,
                                 LoginAttemptLimiter loginAttemptLimiter) {
        this.accountRepository = accountRepository;
        this.passwordHasher = passwordHasher;
        this.sessionService = sessionService;
        this.loginAttemptLimiter = loginAttemptLimiter;
    }

    @Transactional
    public StudentAuthSession register(String studentNoRaw, String nameRaw, String password,
                                       String confirmPassword, String avatar) {
        String studentNo = normalizeStudentNo(studentNoRaw);
        String name = normalizeName(nameRaw);
        validatePassword(password);
        if (confirmPassword == null || !confirmPassword.equals(password)) {
            throw new BizException(ErrorCode.BAD_REQUEST, "两次输入的密码不一致");
        }
        validateAvatar(avatar);
        if (accountRepository.findByStudentNo(studentNo).isPresent()) {
            throw new BizException(ErrorCode.CONFLICT, "该学号已注册，请直接登录");
        }
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        StudentAccount account = new StudentAccount(UUID.randomUUID().toString(), studentNo, name, avatar, now);
        try {
            accountRepository.insert(account, passwordHasher.hash(password));
        } catch (DuplicateStudentNoException ex) {
            throw new BizException(ErrorCode.CONFLICT, "该学号已注册，请直接登录");
        }
        return sessionService.issue(account);
    }

    @Transactional
    public StudentAuthSession login(String studentNoRaw, String password) {
        String studentNo = normalizeStudentNo(studentNoRaw);
        validatePassword(password);
        loginAttemptLimiter.checkAllowed(studentNo);
        StudentCredential credential = accountRepository.findByStudentNo(studentNo).orElse(null);
        if (credential == null) {
            // 不存在账号时也执行一次哈希运算，避免通过响应时间枚举已注册学号。
            passwordHasher.hash(password);
            loginAttemptLimiter.recordFailure(studentNo);
            throw new BizException(ErrorCode.UNAUTHORIZED, "学号或密码错误");
        }
        if (!passwordHasher.matches(password, credential.passwordHash())) {
            loginAttemptLimiter.recordFailure(studentNo);
            throw new BizException(ErrorCode.UNAUTHORIZED, "学号或密码错误");
        }
        loginAttemptLimiter.recordSuccess(studentNo);
        return sessionService.issue(credential.account());
    }

    public void logout(String token) {
        sessionService.logout(token);
    }

    public StudentAccount me(String token) {
        return sessionService.authenticate(token);
    }

    @Transactional
    public StudentAccount updateProfile(String token, String nameRaw, String avatar) {
        StudentAccount account = sessionService.authenticate(token);
        String name = normalizeName(nameRaw);
        validateAvatar(avatar);
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        accountRepository.updateProfile(account.id(), name, avatar, now);
        return new StudentAccount(account.id(), account.studentNo(), name, avatar, account.createdAt());
    }

    private static String normalizeStudentNo(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "请输入学号或账号");
        }
        String value = raw.trim().toLowerCase(Locale.ROOT);
        if (!STUDENT_NO_PATTERN.matcher(value).matches()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "学号需为 4-20 位字母、数字、下划线或短横线");
        }
        return value;
    }

    private static String normalizeName(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "请输入姓名");
        }
        String value = raw.trim();
        if (value.length() < 2 || value.length() > 20) {
            throw new BizException(ErrorCode.BAD_REQUEST, "姓名长度需为 2-20 个字符");
        }
        return value;
    }

    private static void validatePassword(String password) {
        if (password == null || password.isEmpty()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "请输入密码");
        }
        if (password.length() < MIN_PASSWORD_LENGTH || password.length() > MAX_PASSWORD_LENGTH) {
            throw new BizException(ErrorCode.BAD_REQUEST, "密码长度需为 6-32 位");
        }
    }

    private static void validateAvatar(String avatar) {
        if (avatar == null || avatar.isBlank()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "请选择头像");
        }
        if (AVATAR_PRESETS.contains(avatar)) {
            return;
        }
        if (avatar.length() > MAX_AVATAR_DATA_URL_LENGTH) {
            throw new BizException(ErrorCode.BAD_REQUEST, "头像图片不能超过 1MB");
        }
        String matchedPrefix = null;
        for (String prefix : AVATAR_IMAGE_PREFIXES) {
            if (avatar.startsWith(prefix)) {
                matchedPrefix = prefix;
                break;
            }
        }
        if (matchedPrefix == null) {
            throw new BizException(ErrorCode.BAD_REQUEST, "头像格式不支持，请选择预设头像或上传 PNG/JPG/WEBP/GIF 图片");
        }
        try {
            byte[] decoded = Base64.getDecoder().decode(avatar.substring(matchedPrefix.length()));
            if (decoded.length == 0 || decoded.length > MAX_AVATAR_DECODED_BYTES) {
                throw new BizException(ErrorCode.BAD_REQUEST, "头像图片不能超过 1MB");
            }
        } catch (IllegalArgumentException ex) {
            throw new BizException(ErrorCode.BAD_REQUEST, "头像图片内容非法");
        }
    }
}