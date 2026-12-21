package cn.edu.cumt.campus.governance.domain;

public record ReportIdempotency(String requestHash, String responseJson) {
}
