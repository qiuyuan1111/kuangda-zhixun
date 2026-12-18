package cn.edu.cumt.campus.search.domain.model.agent;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.Set;

/**
 * 槽位解析结果：仅解析自然语言中的槽位，不生成、不修改任何数值。
 * ambiguousSlots 表示槽位存在歧义（需澄清，不写入）；invalidSlots 表示值非法（按 PARSE_FAILED 回退）。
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
        Set<SlotName> invalidSlots
) {

    public ParsedIntent {
        ambiguousSlots = ambiguousSlots == null ? Set.of() : Set.copyOf(ambiguousSlots);
        invalidSlots = invalidSlots == null ? Set.of() : Set.copyOf(invalidSlots);
    }

    public static ParsedIntent empty() {
        return new ParsedIntent(null, null, null, null, null, null, null, null,
                false, Set.of(), Set.of());
    }
}
