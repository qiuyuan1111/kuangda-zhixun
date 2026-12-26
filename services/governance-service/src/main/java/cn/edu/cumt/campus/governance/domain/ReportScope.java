package cn.edu.cumt.campus.governance.domain;

import java.time.Instant;

/**
 * 报告统计范围（时间区间、教室与自然语言提示）。
 */
public record ReportScope(Instant from, Instant to, String roomId, String prompt) {
}
