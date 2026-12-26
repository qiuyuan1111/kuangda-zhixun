package cn.edu.cumt.campus.governance.api;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * 统一响应信封：成功 code=0/message=ok，错误时 data 为 null 并携带 traceId。
 */
@JsonInclude(JsonInclude.Include.ALWAYS)
public record ApiResponse<T>(int code, String message, String traceId, T data) {

    private static final int SUCCESS_CODE = 0;
    private static final String SUCCESS_MESSAGE = "ok";

    /**
     * 构造成功响应信封。
     *
     * @param traceId 请求追踪标识
     * @param data    业务响应数据
     * @param <T>     业务数据类型
     * @return code=0、message=ok 的成功响应
     */
    public static <T> ApiResponse<T> ok(String traceId, T data) {
        return new ApiResponse<>(SUCCESS_CODE, SUCCESS_MESSAGE, traceId, data);
    }
}
