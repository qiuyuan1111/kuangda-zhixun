package cn.edu.cumt.campus.search.infrastructure.security;

import cn.edu.cumt.campus.search.api.dto.ApiResponse;
import cn.edu.cumt.campus.search.domain.exception.ErrorCode;
import cn.edu.cumt.campus.search.infrastructure.config.SearchProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

/**
 * Bearer 令牌鉴权（X-Trace-Id 归一化为 UUID 并回传响应头）；令牌映射来自外部配置，禁止内置静态凭据。
 */
@Component
public class SimpleBearerAuthFilter extends OncePerRequestFilter {

    private final SearchProperties properties;
    private final ObjectMapper objectMapper;

    public SimpleBearerAuthFilter(SearchProperties properties, ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI();
        return path.startsWith("/actuator/") || path.equals("/health");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        String traceId = normalizeUuidTraceId(request.getHeader("X-Trace-Id"));
        response.setHeader("X-Trace-Id", traceId);

        String authHeader = request.getHeader("Authorization");
        if (authHeader == null || !authHeader.startsWith("Bearer ")) {
            writeUnauthorized(response, traceId, "缺少有效的 Bearer 令牌");
            return;
        }
        String token = authHeader.substring("Bearer ".length()).trim();
        SearchProperties.TokenPrincipal configured = token == null || token.isEmpty()
                ? null
                : properties.getAuth().getTokens().get(token);
        if (configured == null) {
            writeUnauthorized(response, traceId, "令牌无效或已过期");
            return;
        }

        AuthContext.set(new AuthContext.Principal(
                configured.getOperatorId(),
                configured.getRole(),
                traceId,
                request.getRemoteAddr()
        ));
        try {
            filterChain.doFilter(request, response);
        } finally {
            AuthContext.clear();
        }
    }

    public static String normalizeUuidTraceId(String raw) {
        if (raw == null || raw.isBlank()) {
            return UUID.randomUUID().toString();
        }
        try {
            return UUID.fromString(raw.trim()).toString();
        } catch (IllegalArgumentException ex) {
            return UUID.randomUUID().toString();
        }
    }

    private void writeUnauthorized(HttpServletResponse response, String traceId, String msg) throws IOException {
        response.setStatus(ErrorCode.UNAUTHORIZED.getHttpStatus());
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.getWriter().write(objectMapper.writeValueAsString(
                ApiResponse.error(ErrorCode.UNAUTHORIZED, msg, traceId)
        ));
    }
}
