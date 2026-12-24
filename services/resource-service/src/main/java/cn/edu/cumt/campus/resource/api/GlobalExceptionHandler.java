package cn.edu.cumt.campus.resource.api;

import cn.edu.cumt.campus.resource.api.dto.ApiResponse;
import cn.edu.cumt.campus.resource.domain.exception.BizException;
import cn.edu.cumt.campus.resource.domain.exception.ErrorCode;
import cn.edu.cumt.campus.resource.infrastructure.security.AuthContext;
import jakarta.persistence.OptimisticLockException;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;

import java.time.format.DateTimeParseException;
import java.util.UUID;

/**
 * 模块 A 全局异常处理器：将业务异常、参数校验异常、并发冲突与未知异常统一转换为冻结响应信封。
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(BizException.class)
    public ResponseEntity<ApiResponse<Void>> handleBiz(BizException ex, HttpServletRequest request) {
        String traceId = resolveTraceId(request);
        return ResponseEntity
                .status(HttpStatus.valueOf(ex.getErrorCode().getHttpStatus()))
                .body(ApiResponse.error(ex.getErrorCode(), ex.getMessage(), traceId));
    }

    @ExceptionHandler({
            MissingServletRequestParameterException.class,
            MissingServletRequestPartException.class,
            MissingRequestHeaderException.class,
            MethodArgumentTypeMismatchException.class,
            HttpMessageNotReadableException.class,
            DateTimeParseException.class,
            IllegalArgumentException.class
    })
    public ResponseEntity<ApiResponse<Void>> handleBadRequest(Exception ex, HttpServletRequest request) {
        String traceId = resolveTraceId(request);
        String safeMsg = (ex instanceof MissingRequestHeaderException mrh)
                ? "缺少必填请求头: " + mrh.getHeaderName()
                : (ex instanceof MissingServletRequestParameterException msp)
                ? "缺少必填请求参数: " + msp.getParameterName()
                : (ex instanceof MethodArgumentTypeMismatchException mtm)
                ? "参数格式非法: " + mtm.getName()
                : (ex instanceof DateTimeParseException)
                ? "日期或时间格式非法"
                : (ex instanceof HttpMessageNotReadableException)
                ? "请求体 JSON 格式非法"
                : "请求参数非法";
        return ResponseEntity
                .status(HttpStatus.valueOf(ErrorCode.BAD_REQUEST.getHttpStatus()))
                .body(ApiResponse.error(ErrorCode.BAD_REQUEST, safeMsg, traceId));
    }

    @ExceptionHandler({
            ObjectOptimisticLockingFailureException.class,
            OptimisticLockException.class,
            DataIntegrityViolationException.class
    })
    public ResponseEntity<ApiResponse<Void>> handleConflict(Exception ex, HttpServletRequest request) {
        String traceId = resolveTraceId(request);
        log.warn("Conflict detected traceId={} type={}", traceId, ex.getClass().getSimpleName());
        return ResponseEntity
                .status(HttpStatus.valueOf(ErrorCode.CONFLICT.getHttpStatus()))
                .body(ApiResponse.error(ErrorCode.CONFLICT, "资源版本或唯一性冲突，请刷新后重试（40901）", traceId));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiResponse<Void>> handleUnexpected(Exception ex, HttpServletRequest request) {
        String traceId = resolveTraceId(request);
        log.error("Unexpected error traceId={}", traceId, ex);
        return ResponseEntity
                .status(HttpStatus.valueOf(ErrorCode.INTERNAL_ERROR.getHttpStatus()))
                .body(ApiResponse.error(ErrorCode.INTERNAL_ERROR, "服务内部错误", traceId));
    }

    private String resolveTraceId(HttpServletRequest request) {
        String traceId = AuthContext.getTraceId();
        if (traceId != null && !traceId.isBlank()) {
            return traceId;
        }
        String header = request.getHeader("X-Trace-Id");
        if (header != null && !header.isBlank()) {
            try {
                return UUID.fromString(header.trim()).toString();
            } catch (IllegalArgumentException ex) {
                log.debug("请求头 X-Trace-Id 非合法 UUID，回退生成新 traceId");
            }
        }
        return UUID.randomUUID().toString();
    }
}
