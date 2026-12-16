package cn.edu.cumt.campus.resource.api;

import cn.edu.cumt.campus.resource.api.dto.ApiResponse;
import cn.edu.cumt.campus.resource.domain.exception.BizException;
import cn.edu.cumt.campus.resource.domain.exception.ErrorCode;
import cn.edu.cumt.campus.resource.infrastructure.security.AuthContext;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.multipart.support.MissingServletRequestPartException;

import java.util.UUID;

@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(BizException.class)
    public ResponseEntity<ApiResponse<Void>> handleBiz(BizException ex, HttpServletRequest request) {
        String traceId = resolveTraceId(request);
        return ResponseEntity
                .status(org.springframework.http.HttpStatus.valueOf(ex.getErrorCode().getHttpStatus()))
                .body(ApiResponse.error(ex.getErrorCode(), ex.getMessage(), traceId));
    }

    @ExceptionHandler({MissingServletRequestParameterException.class, MissingServletRequestPartException.class, IllegalArgumentException.class})
    public ResponseEntity<ApiResponse<Void>> handleBadRequest(Exception ex, HttpServletRequest request) {
        String traceId = resolveTraceId(request);
        return ResponseEntity
                .status(org.springframework.http.HttpStatus.valueOf(ErrorCode.BAD_REQUEST.getHttpStatus()))
                .body(ApiResponse.error(ErrorCode.BAD_REQUEST, ex.getMessage(), traceId));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiResponse<Void>> handleUnexpected(Exception ex, HttpServletRequest request) {
        String traceId = resolveTraceId(request);
        log.error("Unexpected error traceId={}", traceId, ex);
        return ResponseEntity
                .status(org.springframework.http.HttpStatus.valueOf(ErrorCode.INTERNAL_ERROR.getHttpStatus()))
                .body(ApiResponse.error(ErrorCode.INTERNAL_ERROR, "服务内部错误", traceId));
    }

    private String resolveTraceId(HttpServletRequest request) {
        String traceId = AuthContext.getTraceId();
        if (traceId != null && !traceId.isBlank()) {
            return traceId;
        }
        String header = request.getHeader("X-Trace-Id");
        return (header != null && !header.isBlank()) ? header : UUID.randomUUID().toString();
    }
}
