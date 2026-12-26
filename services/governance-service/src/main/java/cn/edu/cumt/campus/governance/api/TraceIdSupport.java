package cn.edu.cumt.campus.governance.api;

import jakarta.servlet.http.HttpServletRequest;

import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * X-Trace-Id 解析与校验工具，保证链路追踪标识为合法 UUID。
 */
public final class TraceIdSupport {

    public static final String HEADER = "X-Trace-Id";
    public static final String REQUEST_ATTRIBUTE = TraceIdSupport.class.getName() + ".traceId";
    private static final Pattern UUID_PATTERN = Pattern.compile(
            "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");

    private TraceIdSupport() {
    }

    /**
     * 解析请求头中的链路追踪标识，非法值重新生成合法 UUID。
     *
     * @param headerValue 请求头原始值
     * @return 处理结果或查询结果
     */
    public static String resolve(String headerValue) {
        if (headerValue != null && UUID_PATTERN.matcher(headerValue).matches()) {
            return headerValue.toLowerCase(Locale.ROOT);
        }
        return UUID.randomUUID().toString();
    }

    /**
     * 解析请求头中的链路追踪标识，非法值重新生成合法 UUID。
     *
     * @param request 请求 DTO
     * @return 处理结果或查询结果
     */
    public static String resolve(HttpServletRequest request) {
        Object existing = request.getAttribute(REQUEST_ATTRIBUTE);
        if (existing instanceof String traceId) {
            return traceId;
        }
        String traceId = resolve(request.getHeader(HEADER));
        request.setAttribute(REQUEST_ATTRIBUTE, traceId);
        return traceId;
    }
}
