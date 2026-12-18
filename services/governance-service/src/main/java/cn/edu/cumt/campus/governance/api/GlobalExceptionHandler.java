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

@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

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
    public ResponseEntity<ApiResponse<Void>> handleBadRequest(Exception exception, HttpServletRequest request) {
        return errorResponse(ErrorCode.BAD_REQUEST, request);
    }

    @ExceptionHandler({NoResourceFoundException.class, HttpRequestMethodNotSupportedException.class})
    public ResponseEntity<ApiResponse<Void>> handleNotFound(Exception exception, HttpServletRequest request) {
        return errorResponse(ErrorCode.NOT_FOUND, request);
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiResponse<Void>> handleUnexpected(Exception exception, HttpServletRequest request) {
        String traceId = TraceIdSupport.resolve(request);
        log.error("event=request_failed route={} traceId={} status=500 code={} outcome=FAILED errorClass={}",
                request.getRequestURI(), traceId, ErrorCode.INTERNAL_ERROR.code(), exception.getClass().getName());
        return ResponseEntity.status(ErrorCode.INTERNAL_ERROR.httpStatus())
                .header(TraceIdSupport.HEADER, traceId)
                .body(new ApiResponse<>(
                        ErrorCode.INTERNAL_ERROR.code(), ErrorCode.INTERNAL_ERROR.message(), traceId, null));
    }

    private ResponseEntity<ApiResponse<Void>> errorResponse(ErrorCode errorCode, HttpServletRequest request) {
        String traceId = TraceIdSupport.resolve(request);
        log.warn("event=request_failed route={} traceId={} status={} code={} outcome=FAILED",
                request.getRequestURI(), traceId, errorCode.httpStatus(), errorCode.code());
        return ResponseEntity.status(errorCode.httpStatus())
                .header(TraceIdSupport.HEADER, traceId)
                .body(new ApiResponse<>(errorCode.code(), errorCode.message(), traceId, null));
    }
}
