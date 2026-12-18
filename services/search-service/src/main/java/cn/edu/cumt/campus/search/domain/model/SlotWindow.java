package cn.edu.cumt.campus.search.domain.model;

import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 教学时段起止时刻窗口（HH:mm，Asia/Shanghai）。来自 A IF-A-11a slotMapping.doubleSlots。
 */
public record SlotWindow(LocalTime start, LocalTime end) {

    private static final DateTimeFormatter FORMATTER = DateTimeFormatter.ofPattern("HH:mm");

    public SlotWindow {
        if (start == null || end == null) {
            throw new IllegalArgumentException("时段起止时刻不能为空");
        }
        if (end.isBefore(start)) {
            throw new IllegalArgumentException("时段结束时刻不能早于开始时刻");
        }
    }

    public static SlotWindow parse(String start, String end) {
        if (start == null || end == null || start.isBlank() || end.isBlank()) {
            return null;
        }
        try {
            return new SlotWindow(LocalTime.parse(start.trim(), FORMATTER),
                    LocalTime.parse(end.trim(), FORMATTER));
        } catch (DateTimeParseException ex) {
            return null;
        }
    }

    public boolean contains(LocalTime time) {
        return time != null && !time.isBefore(start) && !time.isAfter(end);
    }

    public long distanceMinutes(LocalTime time) {
        if (contains(time)) {
            return 0L;
        }
        if (time.isBefore(start)) {
            return java.time.Duration.between(time, start).toMinutes();
        }
        return java.time.Duration.between(end, time).toMinutes();
    }

    /**
     * A IF-A-11a 冻结示例 / 默认五段教学作息（Asia/Shanghai），仅当规则未声明双节段起止时兜底。
     */
    public static Map<String, SlotWindow> defaultWindows() {
        Map<String, SlotWindow> windows = new LinkedHashMap<>();
        windows.put("1-2", new SlotWindow(LocalTime.of(8, 0), LocalTime.of(9, 40)));
        windows.put("3-4", new SlotWindow(LocalTime.of(10, 10), LocalTime.of(12, 0)));
        windows.put("5-6", new SlotWindow(LocalTime.of(14, 0), LocalTime.of(15, 40)));
        windows.put("7-8", new SlotWindow(LocalTime.of(16, 10), LocalTime.of(18, 0)));
        windows.put("9-10", new SlotWindow(LocalTime.of(19, 0), LocalTime.of(20, 40)));
        return windows;
    }
}