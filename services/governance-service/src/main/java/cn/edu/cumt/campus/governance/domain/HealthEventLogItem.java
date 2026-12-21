package cn.edu.cumt.campus.governance.domain;

import com.fasterxml.jackson.databind.JsonNode;

public record HealthEventLogItem(String action, String occurredAt, JsonNode evidence) {
}
