package cn.edu.cumt.campus.governance.domain;

/**
 * 核实流转结果（含可选故障项编号）。
 */
public record VerifyTransitionResult(String ticketNo, String status, long version, String conditionId) {
}
