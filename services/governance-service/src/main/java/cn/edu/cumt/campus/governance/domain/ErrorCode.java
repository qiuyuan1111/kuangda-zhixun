package cn.edu.cumt.campus.governance.domain;

/**
 * 项目统一业务错误码与 HTTP 状态映射。
 */
public enum ErrorCode {
    BAD_REQUEST(40001, 400, "参数错误"),
    UNAUTHENTICATED(40101, 401, "未认证"),
    FORBIDDEN(40301, 403, "无权限"),
    ROOM_UNAVAILABLE(40302, 403, "教室当前不可用"),
    NOT_FOUND(40401, 404, "资源不存在"),
    CONFLICT(40901, 409, "幂等键冲突"),
    RATE_LIMITED(42901, 429, "请求过于频繁"),
    INTERNAL_ERROR(50001, 500, "系统内部错误"),
    DEPENDENCY_UNAVAILABLE(50301, 503, "依赖服务不可用");

    private final int code;
    private final int httpStatus;
    private final String message;

    ErrorCode(int code, int httpStatus, String message) {
        this.code = code;
        this.httpStatus = httpStatus;
        this.message = message;
    }

    /**
     * 返回业务码。
     *
     * @return 处理结果或查询结果
     */
    public int code() {
        return code;
    }

    /**
     * 返回对应 HTTP 状态码。
     *
     * @return 处理结果或查询结果
     */
    public int httpStatus() {
        return httpStatus;
    }

    /**
     * 返回默认错误消息。
     *
     * @return 处理结果或查询结果
     */
    public String message() {
        return message;
    }
}
