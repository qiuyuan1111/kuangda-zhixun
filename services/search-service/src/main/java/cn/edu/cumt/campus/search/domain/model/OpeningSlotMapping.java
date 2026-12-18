package cn.edu.cumt.campus.search.domain.model;

import java.time.LocalTime;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * 模块 A IF-A-11a opening-rules 的时段映射（slotMapping.doubleSlots）：
 * 单节 S1~S12 → 所属双节段 1-2 ~ 9-10（或 A 规则显式定义的其他双节段）。
 * 映射只来自 A 冻结规则，C 不自行扩展（S11/S12 未在规则中定义时拒绝查询）。
 */
public record OpeningSlotMapping(
        Map<String, String> slotToPeriodPair,
        Map<String, SlotWindow> pairWindows
) {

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
        Map<String, SlotWindow> windowCopy = new LinkedHashMap<>();
        if (pairWindows != null) {
            for (Map.Entry<String, SlotWindow> entry : pairWindows.entrySet()) {
                if (entry.getKey() != null && entry.getValue() != null) {
                    windowCopy.put(entry.getKey().trim(), entry.getValue());
                }
            }
        }
        pairWindows = Collections.unmodifiableMap(windowCopy);
    }

    public OpeningSlotMapping(Map<String, String> slotToPeriodPair) {
        this(slotToPeriodPair, Map.of());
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
     * 按到达时刻的本地时刻匹配当前生效双节段：优先落在窗口内的双节段，否则取最近窗口；
     * 单节编号取该双节段在规则中的首个小节（A 按双节段读取整段清单，BR-A-015）。
     */
    public Optional<ArrivalSlot> slotAt(LocalTime localTime) {
        if (localTime == null || slotToPeriodPair.isEmpty()) {
            return Optional.empty();
        }
        Map<String, String> firstSlotByPair = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : slotToPeriodPair.entrySet()) {
            firstSlotByPair.putIfAbsent(entry.getValue(), entry.getKey());
        }
        Map<String, SlotWindow> defaults = SlotWindow.defaultWindows();
        String bestSlot = null;
        String bestPair = null;
        SlotWindow bestWindow = null;
        long bestDistance = Long.MAX_VALUE;
        for (Map.Entry<String, String> pairEntry : firstSlotByPair.entrySet()) {
            String pair = pairEntry.getKey();
            SlotWindow window = pairWindows.get(pair);
            if (window == null) {
                window = defaults.get(pair);
            }
            if (window == null) {
                continue;
            }
            long distance = window.distanceMinutes(localTime);
            if (distance < bestDistance) {
                bestDistance = distance;
                bestSlot = pairEntry.getValue();
                bestPair = pair;
                bestWindow = window;
            }
        }
        if (bestSlot == null) {
            Map.Entry<String, String> first = slotToPeriodPair.entrySet().iterator().next();
            return Optional.of(new ArrivalSlot(first.getKey(), first.getValue(), null));
        }
        return Optional.of(new ArrivalSlot(bestSlot, bestPair, bestWindow));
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
        return new OpeningSlotMapping(map, SlotWindow.defaultWindows());
    }
}