package cn.edu.cumt.campus.search.domain.model.agent;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.Set;

/**
 * 槽位解析结果：仅解析自然语言中的槽位，不生成、不修改任何数值。
 * ambiguousSlots 表示槽位存在歧义（需澄清，不写入）；invalidSlots 表示值非法（按 PARSE_FAILED 回退）。
 *
 * <p>intent 区分普通寻座与只读信息查询（开放规则 / 楼栋教室清单 / 单间教室状态）；
 * roomNo 仅在查询单间教室状态时由解析器抽取，作为 C 内部字段，不新增契约冻结的槽位枚举。</p>
 */
public record ParsedIntent(
        LocalDate date,
        String slot,
        String building,
        Integer minFree,
        String startPlace,
        OffsetDateTime arriveAt,
        Boolean sameBuildingOnly,
        Integer walkLimit,
        boolean tide,
        Set<SlotName> ambiguousSlots,
        Set<SlotName> invalidSlots,
        AgentIntent intent,
        String roomNo
) {

    public ParsedIntent {
        ambiguousSlots = ambiguousSlots == null ? Set.of() : Set.copyOf(ambiguousSlots);
        invalidSlots = invalidSlots == null ? Set.of() : Set.copyOf(invalidSlots);
        intent = intent == null ? AgentIntent.SEARCH : intent;
        roomNo = roomNo == null || roomNo.isBlank() ? null : roomNo.trim();
    }

    /**
     * 兼容既有 11 参构造（原寻座解析器与测试）：默认普通寻座、无房间号。
     */
    public ParsedIntent(LocalDate date,
                        String slot,
                        String building,
                        Integer minFree,
                        String startPlace,
                        OffsetDateTime arriveAt,
                        Boolean sameBuildingOnly,
                        Integer walkLimit,
                        boolean tide,
                        Set<SlotName> ambiguousSlots,
                        Set<SlotName> invalidSlots) {
        this(date, slot, building, minFree, startPlace, arriveAt, sameBuildingOnly, walkLimit,
                tide, ambiguousSlots, invalidSlots, AgentIntent.SEARCH, null);
    }

    public boolean isInfoIntent() {
        return intent != AgentIntent.SEARCH;
    }

    public static ParsedIntent empty() {
        return new ParsedIntent(null, null, null, null, null, null, null, null,
                false, Set.of(), Set.of(), AgentIntent.SEARCH, null);
    }
}