package cn.edu.cumt.campus.resource.api.dto;

import cn.edu.cumt.campus.resource.domain.exception.ErrorCode;
import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * 统一 HTTP JSON 响应信封，对齐 contracts/common/response.schema.json。
 *
 * @param code    业务状态码（0 表示成功）
 * @param message 响应提示信息
 * @param traceId 全链路追踪标识
 * @param data    业务载荷（错误响应固定为 null）
 */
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
