package cn.edu.cumt.campus.search.domain.model.agent;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;

import java.util.Locale;

/**
 * Agent 对话支持的意图类别（C 模块内部模型，不改变对外 SSE 事件契约）。
 *
 * <p>SEARCH 覆盖原有普通寻座与潮汐寻座；其余三类为统一业务 Agent 的只读信息查询：
 * OPEN_RULE（开放规则/作息时间）、ROOM_INFO（楼栋与教室清单）、ROOM_STATUS（单间教室实时状态）。</p>
 */
public enum AgentIntent {

    SEARCH,
    OPEN_RULE,
    ROOM_INFO,
    ROOM_STATUS;

    /**
     * 容错解析：缺失或无法识别的值一律回落为普通寻座，避免外部模型输出脏值打断主流程。
     */
    @JsonCreator
    public static AgentIntent from(String value) {
        if (value == null || value.isBlank()) {
            return SEARCH;
        }
        try {
            return valueOf(value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return SEARCH;
        }
    }

    @JsonValue
    public String jsonValue() {
        return name();
    }
}