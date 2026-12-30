package cn.edu.cumt.campus.search.api.dto;

import cn.edu.cumt.campus.search.application.StudentChatHistoryView;
import com.fasterxml.jackson.databind.JsonNode;

/**
 * 学生服务端对话历史响应。
 */
public record StudentChatHistoryDataDto(
        JsonNode messages,
        String anonymousSessionId
) {
    public static StudentChatHistoryDataDto from(StudentChatHistoryView view) {
        return new StudentChatHistoryDataDto(view.messages(), view.anonymousSessionId());
    }
}