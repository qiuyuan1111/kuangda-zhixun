package cn.edu.cumt.campus.governance.domain;

/**
 * 反馈提交幂等记录。
 */
public record IdempotencyRecord(
        String callerId,
        String operation,
        String idempotencyKey,
        String requestHash,
        FeedbackSubmissionResult response
) {
}
