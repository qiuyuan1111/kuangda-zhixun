package cn.edu.cumt.campus.governance.infrastructure.security;

import cn.edu.cumt.campus.governance.domain.ApiException;
import cn.edu.cumt.campus.governance.domain.ErrorCode;
import cn.edu.cumt.campus.governance.domain.StudentPrincipal;
import cn.edu.cumt.campus.governance.domain.port.StudentAuthenticator;
import cn.edu.cumt.campus.governance.infrastructure.config.GovernanceProperties;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Map;

@Component
public class ConfiguredBearerStudentAuthenticator implements StudentAuthenticator {

    private static final String BEARER_PREFIX = "Bearer ";

    private final GovernanceProperties properties;

    public ConfiguredBearerStudentAuthenticator(GovernanceProperties properties) {
        this.properties = properties;
    }

    @Override
    public StudentPrincipal authenticate(String authorizationHeader) {
        if (authorizationHeader == null || !authorizationHeader.startsWith(BEARER_PREFIX)) {
            throw new ApiException(ErrorCode.UNAUTHENTICATED);
        }
        String token = authorizationHeader.substring(BEARER_PREFIX.length());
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
