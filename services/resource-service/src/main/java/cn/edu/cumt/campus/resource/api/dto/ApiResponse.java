package cn.edu.cumt.campus.resource.api.dto;

import cn.edu.cumt.campus.resource.domain.exception.ErrorCode;
import com.fasterxml.jackson.annotation.JsonInclude;

public record ApiResponse<T>(
        int code,
        String message,
        String traceId,
        @JsonInclude(JsonInclude.Include.ALWAYS) T data
) {
    public static <T> ApiResponse<T> ok(String traceId, T data) {
        return new ApiResponse<>(0, "ok", traceId, data);
    }

    public static ApiResponse<Void> error(ErrorCode errorCode, String message, String traceId) {
        return new ApiResponse<>(errorCode.getCode(), message, traceId, null);
    }
}
