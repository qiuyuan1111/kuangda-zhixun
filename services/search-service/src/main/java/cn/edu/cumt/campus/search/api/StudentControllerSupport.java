package cn.edu.cumt.campus.search.api;

import cn.edu.cumt.campus.search.domain.exception.BizException;
import cn.edu.cumt.campus.search.domain.exception.ErrorCode;
import cn.edu.cumt.campus.search.infrastructure.security.AuthContext;

import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 学生账号相关控制器的公共鉴权与请求字段校验。
 */
final class StudentControllerSupport {

    private StudentControllerSupport() {
    }

    static String requireStudentAndTraceId() {
        AuthContext.Principal principal = AuthContext.get();
        if (principal == null || principal.role() == null || !"STUDENT".equals(principal.role())) {
            throw new BizException(ErrorCode.FORBIDDEN, "仅普通学生可访问学生账号功能");
        }
        return principal.traceId() != null ? principal.traceId() : UUID.randomUUID().toString();
    }

    static void rejectUnknownFields(Map<String, Object> body, Set<String> allowed) {
        if (body == null) {
            throw new BizException(ErrorCode.BAD_REQUEST, "请求体不能为空");
        }
        Set<String> unknown = new LinkedHashSet<>(body.keySet());
        unknown.removeAll(allowed);
        if (!unknown.isEmpty()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "请求包含未定义字段");
        }
    }

    static String requireText(Map<String, Object> body, String field) {
        Object value = body.get(field);
        if (!(value instanceof String text)) {
            throw new BizException(ErrorCode.BAD_REQUEST, field + " 必须为字符串");
        }
        return text;
    }

    static void requireIdempotencyKey(String idempotencyKey) {
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "缺少必填请求头: Idempotency-Key");
        }
        if (idempotencyKey.length() > 128) {
            throw new BizException(ErrorCode.BAD_REQUEST, "Idempotency-Key 长度非法（1~128）");
        }
    }
}