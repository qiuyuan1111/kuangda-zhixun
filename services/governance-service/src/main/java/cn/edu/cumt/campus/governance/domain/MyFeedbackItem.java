package cn.edu.cumt.campus.governance.domain;

public record MyFeedbackItem(
        String ticketNo,
        String status,
        String type,
        String description,
        String createdAt,
        String updatedAt
) {
}
