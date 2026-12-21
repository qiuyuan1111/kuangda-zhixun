package cn.edu.cumt.campus.search.infrastructure.security;

/**
 * 请求级鉴权上下文（由 SimpleBearerAuthFilter 写入，请求结束清理）。
 */
public final class AuthContext {

    public record Principal(String operatorId, String role, String traceId, String clientIp) {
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
