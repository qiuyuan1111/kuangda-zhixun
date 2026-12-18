package cn.edu.cumt.campus.search.domain.model;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * 模块 A IF-A-11a opening-rules 的时段映射（slotMapping.doubleSlots）：
 * 单节 S1~S12 → 所属双节段 1-2 ~ 9-10（或 A 规则显式定义的其他双节段）。
 * 映射只来自 A 冻结规则，C 不自行扩展（S11/S12 未在规则中定义时拒绝查询）。
 */
public record OpeningSlotMapping(Map<String, String> slotToPeriodPair) {

    public OpeningSlotMapping {
        Map<String, String> copy = new LinkedHashMap<>();
        if (slotToPeriodPair != null) {
            for (Map.Entry<String, String> entry : slotToPeriodPair.entrySet()) {
                if (entry.getKey() != null && entry.getValue() != null) {
                    copy.put(entry.getKey().trim().toUpperCase(Locale.ROOT), entry.getValue().trim());
                }
            }
        }
        slotToPeriodPair = Collections.unmodifiableMap(copy);
    }

    /**
     * 返回该单节所属双节段；未在规则中定义时返回 null（由调用方映射 40001）。
     */
    public String periodPairFor(String slot) {
        if (slot == null) {
            return null;
        }
        String pair = slotToPeriodPair.get(slot.trim().toUpperCase(Locale.ROOT));
        return pair == null || pair.isBlank() ? null : pair;
    }

    public boolean isEmpty() {
        return slotToPeriodPair.isEmpty();
    }

    /**
     * A 规则未返回 doubleSlots 时的保守默认口径：仅 S1~S10 五段（A IF-A-01 冻结口径 1-2 ~ 9-10）。
     */
    public static OpeningSlotMapping defaults() {
        Map<String, String> map = new LinkedHashMap<>();
        map.put("S1", "1-2");
        map.put("S2", "1-2");
        map.put("S3", "3-4");
        map.put("S4", "3-4");
        map.put("S5", "5-6");
        map.put("S6", "5-6");
        map.put("S7", "7-8");
        map.put("S8", "7-8");
        map.put("S9", "9-10");
        map.put("S10", "9-10");
        return new OpeningSlotMapping(map);
    }
}
