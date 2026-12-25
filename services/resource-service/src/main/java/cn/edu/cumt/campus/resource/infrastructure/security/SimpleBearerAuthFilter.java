package cn.edu.cumt.campus.resource.infrastructure.security;

import cn.edu.cumt.campus.resource.api.dto.ApiResponse;
import cn.edu.cumt.campus.resource.domain.exception.ErrorCode;
import cn.edu.cumt.campus.resource.infrastructure.config.ResourceProperties;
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
import java.util.Optional;
import java.util.UUID;

/**
 * Bearer 认证过滤器：启用 JWKS 时互斥走 RS256 JWT 验签，未启用时仅允许测试配置令牌。
 */
@Component
public class SimpleBearerAuthFilter extends OncePerRequestFilter {

    private final ResourceProperties properties;
    private final JwtJwksVerifier jwksVerifier;
    private final ObjectMapper objectMapper;

    public SimpleBearerAuthFilter(ResourceProperties properties,
                                  JwtJwksVerifier jwksVerifier,
                                  ObjectMapper objectMapper) {
        this.properties = properties;
        this.jwksVerifier = jwksVerifier;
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
        String rawTraceId = request.getHeader("X-Trace-Id");
        String traceId = normalizeUuidTraceId(rawTraceId);
        response.setHeader("X-Trace-Id", traceId);

        String authHeader = request.getHeader("Authorization");
        if (authHeader == null || !authHeader.startsWith("Bearer ")) {
            writeUnauthorized(response, traceId, "缺少有效的 Bearer 令牌");
            return;
        }
        String token = authHeader.substring("Bearer ".length()).trim();

        String operatorId = null;
        String role = null;
        java.util.Set<String> roles = java.util.Set.of();

        // 1. 启用 JWKS 时互斥走统一认证中心 JWT 验签，严禁回退到静态令牌表（防静态凭据旁路）
        if (jwksVerifier.isEnabled()) {
            Optional<JwtJwksVerifier.VerifiedClaims> verified = jwksVerifier.verify(token);
            if (verified.isPresent()) {
                operatorId = verified.get().operatorId();
                role = verified.get().role();
                roles = verified.get().roles();
            }
        } else {
            // 2. 仅未启用 JWKS 的测试 profile 允许使用测试令牌映射（主配置 tokens 为空）
            ResourceProperties.TokenPrincipal configured = properties.getAuth().getTokens().get(token);
            if (configured != null) {
                operatorId = configured.getOperatorId();
                role = configured.getRole();
                roles = role != null && !role.isBlank() ? java.util.Set.of(role) : java.util.Set.of();
            }
        }

        if (operatorId == null || role == null) {
            writeUnauthorized(response, traceId, "令牌无效或已过期");
            return;
        }

        AuthContext.set(new AuthContext.Principal(
                operatorId,
                role,
                roles,
                traceId,
                request.getRemoteAddr()
        ));
        try {
            filterChain.doFilter(request, response);
        } finally {
            AuthContext.clear();
        }
    }

    private static String normalizeUuidTraceId(String raw) {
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
