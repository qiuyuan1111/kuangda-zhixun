package cn.edu.cumt.campus.search.api;

import cn.edu.cumt.campus.search.api.dto.ApiResponse;
import cn.edu.cumt.campus.search.api.dto.StudentChatHistoryDataDto;
import cn.edu.cumt.campus.search.application.StudentChatHistoryService;
import cn.edu.cumt.campus.search.application.StudentChatHistoryView;
import cn.edu.cumt.campus.search.domain.exception.BizException;
import cn.edu.cumt.campus.search.domain.exception.ErrorCode;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Iterator;
import java.util.Set;

import static cn.edu.cumt.campus.search.api.StudentControllerSupport.requireIdempotencyKey;
import static cn.edu.cumt.campus.search.api.StudentControllerSupport.requireStudentAndTraceId;

/**
 * 学生服务端对话历史接口（按学生账号保存/读取/清空最近 80 条对话）。
 */
@RestController
@RequestMapping("/api/v1/search/student")
public class StudentChatHistoryController {

    private static final String SESSION_HEADER = "X-Student-Session";
    private static final Set<String> HISTORY_FIELDS = Set.of("messages", "anonymousSessionId");

    private final StudentChatHistoryService chatHistoryService;

    public StudentChatHistoryController(StudentChatHistoryService chatHistoryService) {
        this.chatHistoryService = chatHistoryService;
    }

    @GetMapping(value = "/chat-history", produces = MediaType.APPLICATION_JSON_VALUE)
    public ApiResponse<StudentChatHistoryDataDto> getChatHistory(
            @RequestHeader(name = SESSION_HEADER, required = false) String token) {
        String traceId = requireStudentAndTraceId();
        StudentChatHistoryView view = chatHistoryService.getChatHistory(token);
        return ApiResponse.ok(StudentChatHistoryDataDto.from(view), traceId);
    }

    @PutMapping(value = "/chat-history", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ApiResponse<StudentChatHistoryDataDto> saveChatHistory(
            @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey,
            @RequestHeader(name = SESSION_HEADER, required = false) String token,
            @RequestBody(required = false) JsonNode body) {
        String traceId = requireStudentAndTraceId();
        requireIdempotencyKey(idempotencyKey);
        if (body == null || !body.isObject()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "请求体不能为空");
        }
        Iterator<String> names = body.fieldNames();
        while (names.hasNext()) {
            if (!HISTORY_FIELDS.contains(names.next())) {
                throw new BizException(ErrorCode.BAD_REQUEST, "请求包含未定义字段");
            }
        }
        JsonNode messages = body.get("messages");
        if (messages == null || !messages.isArray()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "messages 必须为数组");
        }
        JsonNode sessionNode = body.get("anonymousSessionId");
        if (sessionNode != null && !sessionNode.isNull() && !sessionNode.isTextual()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "anonymousSessionId 必须为字符串");
        }
        String sessionId = sessionNode == null || sessionNode.isNull() ? null : sessionNode.asText();
        StudentChatHistoryView view = chatHistoryService.saveChatHistory(token, messages, sessionId);
        return ApiResponse.ok(StudentChatHistoryDataDto.from(view), traceId);
    }

    @PostMapping(value = "/chat-history/clear", produces = MediaType.APPLICATION_JSON_VALUE)
    public ApiResponse<Void> clearChatHistory(
            @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey,
            @RequestHeader(name = SESSION_HEADER, required = false) String token) {
        String traceId = requireStudentAndTraceId();
        requireIdempotencyKey(idempotencyKey);
        chatHistoryService.clearChatHistory(token);
        return ApiResponse.ok(null, traceId);
    }
}