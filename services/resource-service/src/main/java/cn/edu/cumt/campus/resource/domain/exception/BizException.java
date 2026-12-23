package cn.edu.cumt.campus.resource.domain.exception;

/**
 * 领域业务异常，携带统一错误码并由全局异常处理器转换为对应 HTTP 状态与响应信封。
 */
public class BizException extends RuntimeException {
    private final ErrorCode errorCode;

    public BizException(ErrorCode errorCode, String message) {
        super(message != null ? message : errorCode.getDefaultMessage());
        this.errorCode = errorCode;
    }

    public ErrorCode getErrorCode() {
        return errorCode;
    }
}
