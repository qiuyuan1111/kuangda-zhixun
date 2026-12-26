package cn.edu.cumt.campus.governance.domain;

/**
 * 携带契约错误码的业务异常。
 */
public class ApiException extends RuntimeException {

    private final ErrorCode errorCode;

    /**
     * 创建 {@link ApiException} 实例并注入所需依赖。
     *
     * @param errorCode 入参 {@code errorCode}
     */
    public ApiException(ErrorCode errorCode) {
        super(errorCode.name());
        this.errorCode = errorCode;
    }

    /**
     * 返回业务错误码。
     *
     * @return 处理结果或查询结果
     */
    public ErrorCode errorCode() {
        return errorCode;
    }
}
