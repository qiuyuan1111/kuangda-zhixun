package cn.edu.cumt.campus.search.domain.model.agent;

import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;

/**
 * Agent 澄清会话槽位与已解析值。缺省规则来自 TASK-71302945 设计规范：
 * - minFree 未提及 → 澄清 MIN_FREE（"有座就行" → 1）
 * - sameBuildingOnly 默认 false（不澄清）；walkLimit 未提及不过滤不澄清
 * - date/slot/building 必须唯一，不唯一或缺失澄清
 */
public final class AgentSlots {

    private final Map<SlotName, Object> values = new EnumMap<>(SlotName.class);

    public AgentSlots put(SlotName name, Object value) {
        if (name != null && value != null) {
            values.put(name, value);
        }
        return this;
    }

    public Object get(SlotName name) {
        return values.get(name);
    }

    public AgentSlots remove(SlotName name) {
        if (name != null) {
            values.remove(name);
        }
        return this;
    }

    public boolean has(SlotName name) {
        Object v = values.get(name);
        return v != null && !(v instanceof String s && s.isBlank());
    }

    public Map<SlotName, Object> asMap() {
        return Collections.unmodifiableMap(values);
    }

    public AgentSlots copy() {
        AgentSlots copy = new AgentSlots();
        copy.values.putAll(values);
        return copy;
    }

    public String stringValue(SlotName name) {
        Object v = values.get(name);
        return v == null ? null : String.valueOf(v);
    }

    @SuppressWarnings("unchecked")
    public <T> T value(SlotName name, Class<T> type) {
        Object v = values.get(name);
        return type.isInstance(v) ? (T) v : null;
    }
}
