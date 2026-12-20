package cn.edu.cumt.campus.search.api.dto;

import cn.edu.cumt.campus.search.domain.exception.ErrorCode;

/**
 * 统一响应体（contracts/common/response.schema.json）：code/message/traceId/data。
 */
public record ApiResponse<T>(int code, String message, String traceId, T data) {

    public static <T> ApiResponse<T> ok(T data, String traceId) {
        return new ApiResponse<>(0, "ok", traceId, data);
    }

    public static <T> ApiResponse<T> ok(T data, String message, String traceId) {
        String msg = (message == null || message.isBlank()) ? "ok" : message;
        return new ApiResponse<>(0, msg, traceId, data);
    }

    public static <T> ApiResponse<T> error(ErrorCode errorCode, String message, String traceId) {
        String msg = (message == null || message.isBlank()) ? errorCode.getDefaultMessage() : message;
        return new ApiResponse<>(errorCode.getCode(), msg, traceId, null);
    }
}
