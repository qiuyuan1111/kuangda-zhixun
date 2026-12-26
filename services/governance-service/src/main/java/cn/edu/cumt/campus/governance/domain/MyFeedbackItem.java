package cn.edu.cumt.campus.governance.domain;

/**
 * 学生本人反馈列表项视图。
 */
public record MyFeedbackItem(
        String ticketNo,
        String status,
        String type,
        String description,
        String createdAt,
        String updatedAt
) {
}
