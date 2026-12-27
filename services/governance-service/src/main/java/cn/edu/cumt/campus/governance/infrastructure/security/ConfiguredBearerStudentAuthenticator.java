package cn.edu.cumt.campus.governance.infrastructure.security;

import cn.edu.cumt.campus.governance.domain.ApiException;
import cn.edu.cumt.campus.governance.domain.ErrorCode;
import cn.edu.cumt.campus.governance.domain.GovernanceConstants;
import cn.edu.cumt.campus.governance.domain.StudentPrincipal;
import cn.edu.cumt.campus.governance.domain.port.StudentAuthenticator;
import cn.edu.cumt.campus.governance.infrastructure.config.GovernanceProperties;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Map;

/**
 * 基于配置令牌表的 Bearer 认证适配器（本地/测试占位实现，生产需替换为统一认证解析）。
 */
@Component
public class ConfiguredBearerStudentAuthenticator implements StudentAuthenticator {

    private final GovernanceProperties properties;

    /**
     * 创建 {@link ConfiguredBearerStudentAuthenticator} 实例并注入所需依赖。
     *
     * @param properties 入参 {@code properties}
     */
    public ConfiguredBearerStudentAuthenticator(GovernanceProperties properties) {
        this.properties = properties;
    }

    /**
     * 校验 Bearer 令牌并映射为配置主体，失败返回 40101。
     *
     * @param authorizationHeader Authorization 请求头（Bearer 令牌）
     * @return 处理结果或查询结果
     * @throws ApiException 业务校验、鉴权或状态冲突失败时抛出
     */
    @Override
    public StudentPrincipal authenticate(String authorizationHeader) {
        String bearerPrefix = GovernanceConstants.BEARER_PREFIX;
        if (authorizationHeader == null || !authorizationHeader.startsWith(bearerPrefix)) {
            throw new ApiException(ErrorCode.UNAUTHENTICATED);
        }
        String token = authorizationHeader.substring(bearerPrefix.length());
        if (token.isEmpty() || token.chars().anyMatch(Character::isWhitespace)) {
            throw new ApiException(ErrorCode.UNAUTHENTICATED);
        }
        Map<String, GovernanceProperties.Identity> tokens = properties.getAuth().getTokens();
        if (tokens == null || tokens.isEmpty()) {
            throw new ApiException(ErrorCode.UNAUTHENTICATED);
        }
        for (Map.Entry<String, GovernanceProperties.Identity> entry : tokens.entrySet()) {
            if (entry.getKey() == null || entry.getValue() == null) {
                continue;
            }
            boolean matches = MessageDigest.isEqual(
                    entry.getKey().getBytes(StandardCharsets.UTF_8),
                    token.getBytes(StandardCharsets.UTF_8));
            if (matches) {
                GovernanceProperties.Identity identity = entry.getValue();
                String userId = identity.getUserId();
                String role = identity.getRole();
                if (userId == null || userId.isBlank() || role == null || role.isBlank()) {
                    throw new ApiException(ErrorCode.UNAUTHENTICATED);
                }
                return new StudentPrincipal(userId, role, identity.getAllowedRooms());
            }
        }
        throw new ApiException(ErrorCode.UNAUTHENTICATED);
    }
}
