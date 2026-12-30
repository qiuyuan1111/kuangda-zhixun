package cn.edu.cumt.campus.search.application;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * 学生服务端对话记录视图。
 */
public record StudentChatHistoryView(JsonNode messages, String anonymousSessionId) {
}