package cn.edu.cumt.campus.governance.application;

/**
 * 反馈提交用例入参命令对象，解耦 Controller 与领域模型。
 */
public record FeedbackSubmissionCommand(String ctx, String type, String description) {
}
