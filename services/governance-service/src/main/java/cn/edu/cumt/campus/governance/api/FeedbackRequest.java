package cn.edu.cumt.campus.governance.api;

/**
 * 反馈提交请求体 DTO，字段与 IF-E-01 契约保持一致。
 */
public record FeedbackRequest(String ctx, String type, String description) {
}
