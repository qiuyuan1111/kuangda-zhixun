package cn.edu.cumt.campus.governance.domain;

import java.time.Instant;

/**
 * 反馈提交结果视图，新建工单状态固定为待处理。
 */
public record FeedbackSubmissionResult(String ticketNo, String status, String createdAt) {

    /**
     * 构造待处理状态的新建反馈结果（UTC ISO-8601 时间）。
     *
     * @param ticketNo 工单号
     * @param createdAt 创建时间
     * @return 处理结果或查询结果
     */
    public static FeedbackSubmissionResult pending(String ticketNo, Instant createdAt) {
        return new FeedbackSubmissionResult(ticketNo, TicketStatus.PENDING.name(),
                java.time.format.DateTimeFormatter.ISO_INSTANT.format(createdAt));
    }
}
