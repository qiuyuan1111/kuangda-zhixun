package cn.edu.cumt.campus.search.api;

import cn.edu.cumt.campus.search.api.dto.ApiResponse;
import cn.edu.cumt.campus.search.api.dto.StudentAuthDataDto;
import cn.edu.cumt.campus.search.api.dto.StudentProfileDto;
import cn.edu.cumt.campus.search.application.StudentAccountService;
import cn.edu.cumt.campus.search.application.StudentAuthSession;
import cn.edu.cumt.campus.search.domain.model.student.StudentAccount;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;
import java.util.Set;

import static cn.edu.cumt.campus.search.api.StudentControllerSupport.rejectUnknownFields;
import static cn.edu.cumt.campus.search.api.StudentControllerSupport.requireIdempotencyKey;
import static cn.edu.cumt.campus.search.api.StudentControllerSupport.requireStudentAndTraceId;
import static cn.edu.cumt.campus.search.api.StudentControllerSupport.requireText;

/**
 * 学生账号注册、登录、退出、恢复登录态与修改资料接口（C 模块扩展，数据持久化在 campus_search 自有库）。
 * 网关 Bearer 令牌只负责角色校验，学生登录态通过 X-Student-Session 请求头传递。
 */
@RestController
@RequestMapping("/api/v1/search/student")
public class StudentAccountController {

    private static final String SESSION_HEADER = "X-Student-Session";
    private static final Set<String> REGISTER_FIELDS = Set.of("studentNo", "name", "password", "confirmPassword", "avatar");
    private static final Set<String> LOGIN_FIELDS = Set.of("studentNo", "password");
    private static final Set<String> PROFILE_FIELDS = Set.of("name", "avatar");

    private final StudentAccountService studentAccountService;

    public StudentAccountController(StudentAccountService studentAccountService) {
        this.studentAccountService = studentAccountService;
    }

    @PostMapping(value = "/register", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ApiResponse<StudentAuthDataDto> register(
            @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey,
            @RequestBody(required = false) Map<String, Object> body) {
        String traceId = requireStudentAndTraceId();
        requireIdempotencyKey(idempotencyKey);
        rejectUnknownFields(body, REGISTER_FIELDS);
        StudentAuthSession session = studentAccountService.register(
                requireText(body, "studentNo"),
                requireText(body, "name"),
                requireText(body, "password"),
                requireText(body, "confirmPassword"),
                requireText(body, "avatar"));
        return ApiResponse.ok(StudentAuthDataDto.from(session), traceId);
    }

    @PostMapping(value = "/login", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ApiResponse<StudentAuthDataDto> login(
            @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey,
            @RequestBody(required = false) Map<String, Object> body) {
        String traceId = requireStudentAndTraceId();
        requireIdempotencyKey(idempotencyKey);
        rejectUnknownFields(body, LOGIN_FIELDS);
        StudentAuthSession session = studentAccountService.login(
                requireText(body, "studentNo"), requireText(body, "password"));
        return ApiResponse.ok(StudentAuthDataDto.from(session), traceId);
    }

    @PostMapping(value = "/logout", produces = MediaType.APPLICATION_JSON_VALUE)
    public ApiResponse<Void> logout(
            @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey,
            @RequestHeader(name = SESSION_HEADER, required = false) String token) {
        String traceId = requireStudentAndTraceId();
        requireIdempotencyKey(idempotencyKey);
        studentAccountService.logout(token);
        return ApiResponse.ok(null, traceId);
    }

    @GetMapping(value = "/me", produces = MediaType.APPLICATION_JSON_VALUE)
    public ApiResponse<StudentProfileDto> me(@RequestHeader(name = SESSION_HEADER, required = false) String token) {
        String traceId = requireStudentAndTraceId();
        StudentAccount account = studentAccountService.me(token);
        return ApiResponse.ok(StudentProfileDto.from(account), traceId);
    }

    @PatchMapping(value = "/profile", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ApiResponse<StudentProfileDto> updateProfile(
            @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey,
            @RequestHeader(name = SESSION_HEADER, required = false) String token,
            @RequestBody(required = false) Map<String, Object> body) {
        String traceId = requireStudentAndTraceId();
        requireIdempotencyKey(idempotencyKey);
        rejectUnknownFields(body, PROFILE_FIELDS);
        StudentAccount account = studentAccountService.updateProfile(
                token, requireText(body, "name"), requireText(body, "avatar"));
        return ApiResponse.ok(StudentProfileDto.from(account), traceId);
    }
}