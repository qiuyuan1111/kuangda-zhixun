package cn.edu.cumt.campus.governance.api;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * Servlet 过滤器，为请求解析或生成 X-Trace-Id 并写回响应头。
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class TraceIdFilter extends OncePerRequestFilter {

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain
    ) throws ServletException, IOException {
        String traceId = TraceIdSupport.resolve(request.getHeader(TraceIdSupport.HEADER));
        request.setAttribute(TraceIdSupport.REQUEST_ATTRIBUTE, traceId);
        response.setHeader(TraceIdSupport.HEADER, traceId);
        filterChain.doFilter(request, response);
    }
}
