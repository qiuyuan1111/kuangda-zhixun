package cn.edu.cumt.campus.governance.domain;

/**
 * 运营报告任务状态：PENDING 待处理、RUNNING 生成中、SUCCESS 成功、FAILED 失败。
 */
public enum ReportStatus {
    PENDING,
    RUNNING,
    SUCCESS,
    FAILED
}
