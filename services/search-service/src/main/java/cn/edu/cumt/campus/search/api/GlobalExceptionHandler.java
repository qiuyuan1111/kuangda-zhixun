package cn.edu.cumt.campus.search.api;

import cn.edu.cumt.campus.search.api.dto.ApiResponse;
import cn.edu.cumt.campus.search.domain.exception.BizException;
import cn.edu.cumt.campus.search.domain.exception.ErrorCode;
import cn.edu.cumt.campus.search.infrastructure.security.AuthContext;
import cn.edu.cumt.campus.search.infrastructure.security.SimpleBearerAuthFilter;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;

import java.time.format.DateTimeParseException;

/**
 * 统一异常 → 统一响应体（contracts/common/errors.csv）。
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(BizException.class)
    public ResponseEntity<ApiResponse<Void>> handleBiz(BizException ex, HttpServletRequest request) {
        String traceId = resolveTraceId(request);
        return ResponseEntity
                .status(HttpStatus.valueOf(ex.getErrorCode().getHttpStatus()))
                .contentType(MediaType.APPLICATION_JSON)
                .body(ApiResponse.error(ex.getErrorCode(), ex.getMessage(), traceId));
    }

    @ExceptionHandler({
            MissingServletRequestParameterException.class,
            MethodArgumentTypeMismatchException.class,
            DateTimeParseException.class,
            IllegalArgumentException.class,
            HttpMessageNotReadableException.class,
            HttpMediaTypeNotSupportedException.class,
            MissingServletRequestPartException.class,
            MultipartException.class,
            MaxUploadSizeExceededException.class
    })
    public ResponseEntity<ApiResponse<Void>> handleBadRequest(Exception ex, HttpServletRequest request) {
        String traceId = resolveTraceId(request);
        String safeMsg = (ex instanceof MissingServletRequestParameterException msp)
                ? "缺少必填请求参数: " + msp.getParameterName()
                : (ex instanceof MethodArgumentTypeMismatchException mtm)
                ? "参数格式非法: " + mtm.getName()
                : (ex instanceof DateTimeParseException)
                ? "日期或时间格式非法"
                : (ex instanceof HttpMessageNotReadableException)
                ? "请求体缺失或 JSON 格式非法"
                : (ex instanceof HttpMediaTypeNotSupportedException)
                ? "不支持的请求内容类型"
                : (ex instanceof MaxUploadSizeExceededException)
                ? "音频文件过大，请重录或改用文字输入"
                : (ex instanceof MissingServletRequestPartException mrsp)
                ? "缺少必填请求分片: " + mrsp.getRequestPartName()
                : (ex instanceof MultipartException)
                ? "multipart 请求格式非法"
                : "请求参数非法";
        return ResponseEntity
                .status(HttpStatus.valueOf(ErrorCode.BAD_REQUEST.getHttpStatus()))
                .contentType(MediaType.APPLICATION_JSON)
                .body(ApiResponse.error(ErrorCode.BAD_REQUEST, safeMsg, traceId));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiResponse<Void>> handleUnexpected(Exception ex, HttpServletRequest request) {
        String traceId = resolveTraceId(request);
        log.error("未处理异常 traceId={} path={}", traceId, request.getRequestURI(), ex);
        return ResponseEntity
                .status(HttpStatus.valueOf(ErrorCode.INTERNAL_ERROR.getHttpStatus()))
                .contentType(MediaType.APPLICATION_JSON)
                .body(ApiResponse.error(ErrorCode.INTERNAL_ERROR, null, traceId));
    }

    private static String resolveTraceId(HttpServletRequest request) {
        String traceId = AuthContext.getTraceId();
        if (traceId != null && !traceId.isBlank()) {
            return traceId;
        }
        return SimpleBearerAuthFilter.normalizeUuidTraceId(request.getHeader("X-Trace-Id"));
    }
}
