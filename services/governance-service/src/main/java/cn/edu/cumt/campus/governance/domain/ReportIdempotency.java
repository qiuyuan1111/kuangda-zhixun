package cn.edu.cumt.campus.governance.domain;

/**
 * 报告创建幂等记录。
 */
public record ReportIdempotency(String requestHash, String responseJson) {
}
