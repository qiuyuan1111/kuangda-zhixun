package cn.edu.cumt.campus.governance.api;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerMapping;

import java.io.IOException;

/**
 * HTTP 请求耗时日志过滤器：为每个治理服务请求记录 route、status、durationMs 与 outcome，
 * 日志字段遵循 contracts/common/log_fields.csv，慢请求与失败请求可用于后续性能分析与优化。
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 1)
public class RequestTimingFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(RequestTimingFilter.class);
    private static final int STATUS_BAD_REQUEST = 400;
    private static final int STATUS_UNAUTHORIZED = 401;
    private static final int STATUS_FORBIDDEN = 403;
    private static final int NANOS_PER_MILLI = 1_000_000;

    /**
     * 记录请求处理耗时并输出结构化日志（不记录查询串、请求体和敏感头）。
     *
     * @param request     HTTP 请求
     * @param response    HTTP 响应
     * @param filterChain 过滤器链
     * @throws ServletException 过滤器链异常
     * @throws IOException      过滤器链 I/O 异常
     */
    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain
    ) throws ServletException, IOException {
        long startedAt = System.nanoTime();
        try {
            filterChain.doFilter(request, response);
        } finally {
            long durationMs = (System.nanoTime() - startedAt) / NANOS_PER_MILLI;
            String route = resolveRoute(request);
            String traceId = TraceIdSupport.resolve(request);
            int status = response.getStatus();
            String outcome = outcome(status);
            log.info("event=request_timing method={} route={} traceId={} status={} durationMs={} outcome={}",
                    request.getMethod(), route, traceId, status, durationMs, outcome);
        }
    }

    private static String resolveRoute(HttpServletRequest request) {
        Object pattern = request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
        return pattern == null ? request.getRequestURI() : pattern.toString();
    }

    private static String outcome(int status) {
        if (status < STATUS_BAD_REQUEST) {
            return "SUCCESS";
        }
        if (status == STATUS_UNAUTHORIZED || status == STATUS_FORBIDDEN) {
            return "DENIED";
        }
        return "FAILURE";
    }
}
