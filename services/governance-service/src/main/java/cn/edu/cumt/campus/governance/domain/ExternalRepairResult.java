package cn.edu.cumt.campus.governance.domain;

/**
 * 外部维修回传结果（故障项编号与接收标记）。
 */
public record ExternalRepairResult(String conditionId, boolean received) {
}
