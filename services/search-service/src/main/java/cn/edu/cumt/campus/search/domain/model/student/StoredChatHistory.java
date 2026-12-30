package cn.edu.cumt.campus.search.domain.model.student;

/**
 * 学生对话历史快照，messagesJson 为 JSON 数组原文。
 */
public record StoredChatHistory(String anonymousSessionId, String messagesJson) {
}