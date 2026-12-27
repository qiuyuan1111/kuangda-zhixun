package cn.edu.cumt.campus.governance.domain;

import java.time.Instant;
import java.time.format.DateTimeFormatter;

/**
 * Agent 报告范围解析工具返回的只读范围视图（规范化 UTC 时间文本、教室与原始提示）。
 */
public record AgentReportScopeView(String from, String to, String roomId, String prompt) {

    /**
     * 将报告统计范围转换为只读视图。
     *
     * @param scope 报告统计范围
     * @return 只读报告范围视图
     */
    public static AgentReportScopeView from(ReportScope scope) {
        return new AgentReportScopeView(
                format(scope.from()),
                format(scope.to()),
                scope.roomId(),
                scope.prompt());
    }

    private static String format(Instant instant) {
        return instant == null ? null : DateTimeFormatter.ISO_INSTANT.format(instant);
    }
}
