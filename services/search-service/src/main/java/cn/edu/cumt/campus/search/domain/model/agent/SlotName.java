package cn.edu.cumt.campus.search.domain.model.agent;

import com.fasterxml.jackson.annotation.JsonValue;

/**
 * IF-C-02 SseClarifyEvent.missingSlots 槽位枚举（契约冻结 8 项，顺序与契约一致）。
 */
public enum SlotName {
    DATE,
    SLOT,
    BUILDING,
    MIN_FREE,
    START_PLACE,
    ARRIVE_AT,
    SAME_BUILDING_ONLY,
    WALK_LIMIT;

    @JsonValue
    public String jsonValue() {
        return name();
    }
}
