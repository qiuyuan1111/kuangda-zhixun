package cn.edu.cumt.campus.governance.domain;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * 健康事件日志条目视图。
 */
public record HealthEventLogItem(String action, String occurredAt, JsonNode evidence) {
}
