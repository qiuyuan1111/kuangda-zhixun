package cn.edu.cumt.campus.resource.infrastructure.security;

import java.util.Set;

/**
 * 请求线程安全上下文，保存已认证主体、角色集合、全链路 traceId 与客户端 IP。
 */
public final class AuthContext {

    public record Principal(String operatorId, String role, Set<String> roles, String traceId, String clientIp) {
        public Principal(String operatorId, String role, String traceId, String clientIp) {
            this(operatorId, role, role == null || role.isBlank() ? Set.of() : Set.of(role), traceId, clientIp);
        }

        public boolean hasRole(String target) {
            return target != null && (target.equals(role) || (roles != null && roles.contains(target)));
        }

        public boolean hasAnyRole(Set<String> allowed) {
            if (allowed == null || allowed.isEmpty()) {
                return false;
            }
            if (role != null && allowed.contains(role)) {
                return true;
            }
            return roles != null && roles.stream().anyMatch(allowed::contains);
        }
    }

    private static final ThreadLocal<Principal> HOLDER = new ThreadLocal<>();

    private AuthContext() {
    }

    public static void set(Principal principal) {
        HOLDER.set(principal);
    }

    public static Principal get() {
        return HOLDER.get();
    }

    public static String getTraceId() {
        Principal p = HOLDER.get();
        return p != null ? p.traceId() : null;
    }

    public static void clear() {
        HOLDER.remove();
    }
}
