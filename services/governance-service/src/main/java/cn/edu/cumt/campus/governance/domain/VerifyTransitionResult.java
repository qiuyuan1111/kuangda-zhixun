package cn.edu.cumt.campus.governance.domain;

public record VerifyTransitionResult(String ticketNo, String status, long version, String conditionId) {
}
