package cn.edu.cumt.campus.search.domain.exception;

/**
 * 统一业务错误码枚举（对齐 contracts/common/errors.csv 与 module-c.yaml，纯领域枚举不依赖 Web 框架）。
 */
public enum ErrorCode {
    BAD_REQUEST(40001, 400, "参数缺失或格式错误"),
    UNAUTHORIZED(40101, 401, "未登录或令牌无效"),
    FORBIDDEN(40301, 403, "角色越权"),
    ROOM_UNAVAILABLE(40302, 403, "教室当前不可用"),
    NOT_FOUND(40401, 404, "资源不存在"),
    CONFLICT(40901, 409, "版本或幂等冲突"),
    TOO_MANY_REQUESTS(42901, 429, "请求过于频繁"),
    INTERNAL_ERROR(50001, 500, "服务内部错误"),
    SERVICE_UNAVAILABLE(50301, 503, "依赖服务不可用");

    private final int code;
    private final int httpStatus;
    private final String defaultMessage;

    ErrorCode(int code, int httpStatus, String defaultMessage) {
        this.code = code;
        this.httpStatus = httpStatus;
        this.defaultMessage = defaultMessage;
    }

    public int getCode() {
        return code;
    }

    public int getHttpStatus() {
        return httpStatus;
    }

    public String getDefaultMessage() {
        return defaultMessage;
    }
}
