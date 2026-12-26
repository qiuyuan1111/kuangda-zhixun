package cn.edu.cumt.campus.governance.api;

import cn.edu.cumt.campus.governance.domain.ApiException;
import cn.edu.cumt.campus.governance.domain.ErrorCode;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

/**
 * 全局异常处理器，将业务异常与框架异常统一转换为响应信封与契约错误码。
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    /**
     * 将业务异常转换为对应 HTTP 状态与错误信封。
     *
     * @param exception 入参 {@code exception}
     * @param request 请求 DTO
     * @return 处理结果或查询结果
     */
    @ExceptionHandler(ApiException.class)
    public ResponseEntity<ApiResponse<Void>> handleApiException(ApiException exception, HttpServletRequest request) {
        return errorResponse(exception.errorCode(), request);
    }

    @ExceptionHandler({
            HttpMessageNotReadableException.class,
            MethodArgumentNotValidException.class,
            MissingRequestHeaderException.class,
            MissingServletRequestParameterException.class,
            HttpMediaTypeNotSupportedException.class,
            MethodArgumentTypeMismatchException.class
    })
    /**
     * 将参数绑定或校验异常转换为 400/40001 响应。
     *
     * @param exception 入参 {@code exception}
     * @param request 请求 DTO
     * @return 处理结果或查询结果
     */
    public ResponseEntity<ApiResponse<Void>> handleBadRequest(Exception exception, HttpServletRequest request) {
        return errorResponse(ErrorCode.BAD_REQUEST, request);
    }

    /**
     * 将未知路径或方法不支持异常转换为 404/40401 响应。
     *
     * @param exception 入参 {@code exception}
     * @param request 请求 DTO
     * @return 处理结果或查询结果
     */
    @ExceptionHandler({NoResourceFoundException.class, HttpRequestMethodNotSupportedException.class})
    public ResponseEntity<ApiResponse<Void>> handleNotFound(Exception exception, HttpServletRequest request) {
        return errorResponse(ErrorCode.NOT_FOUND, request);
    }

    /**
     * 兜底处理未预期异常，记录脱敏日志并返回 500/50001 响应。
     *
     * @param exception 入参 {@code exception}
     * @param request 请求 DTO
     * @return 处理结果或查询结果
     */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiResponse<Void>> handleUnexpected(Exception exception, HttpServletRequest request) {
        String traceId = TraceIdSupport.resolve(request);
        log.error("event=request_failed route={} traceId={} status=500 code={} outcome=FAILED errorClass={}",
                request.getRequestURI(), traceId, ErrorCode.INTERNAL_ERROR.code(), exception.getClass().getName());
        return ResponseEntity.status(ErrorCode.INTERNAL_ERROR.httpStatus())
                .body(new ApiResponse<>(
                        ErrorCode.INTERNAL_ERROR.code(), ErrorCode.INTERNAL_ERROR.message(), traceId, null));
    }

    private ResponseEntity<ApiResponse<Void>> errorResponse(ErrorCode errorCode, HttpServletRequest request) {
        String traceId = TraceIdSupport.resolve(request);
        log.warn("event=request_failed route={} traceId={} status={} code={} outcome=FAILED",
                request.getRequestURI(), traceId, errorCode.httpStatus(), errorCode.code());
        return ResponseEntity.status(errorCode.httpStatus())
                .body(new ApiResponse<>(errorCode.code(), errorCode.message(), traceId, null));
    }
}
