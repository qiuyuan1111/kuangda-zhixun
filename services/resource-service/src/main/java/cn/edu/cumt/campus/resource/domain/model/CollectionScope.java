package cn.edu.cumt.campus.resource.domain.model;

import java.util.List;
import java.util.Map;

/**
 * 教务空闲教室查询范围值对象（纯领域模型，无框架依赖）。
 */
public record CollectionScope(
        String term,
        String campus,
        int week,
        int weekday,
        String buildingId,
        String venueCategory,
        List<Integer> periods
) {
    private static final Map<String, List<Integer>> PERIOD_PAIR_MAP = Map.ofEntries(
            Map.entry("1-2", List.of(1, 2)),
            Map.entry("3-4", List.of(3, 4)),
            Map.entry("5-6", List.of(5, 6)),
            Map.entry("7-8", List.of(7, 8)),
            Map.entry("9-10", List.of(9, 10)),
            Map.entry("11-12", List.of(11, 12))
    );

    public static List<Integer> parsePeriodPair(String periodPair) {
        List<Integer> result = PERIOD_PAIR_MAP.get(periodPair);
        if (result == null) {
            throw new IllegalArgumentException("不支持的双节段: " + periodPair);
        }
        return result;
    }

    public String toPeriodPair() {
        if (periods == null || periods.isEmpty()) {
            throw new IllegalArgumentException("periods 不能为空");
        }
        if (periods.size() > 2) {
            throw new IllegalArgumentException("periods 仅支持单节或连续双节段（长度 1~2）: " + periods);
        }
        for (Integer p : periods) {
            if (p == null || p < 1 || p > 12) {
                throw new IllegalArgumentException("periods 节次必须在 1..12 之间: " + periods);
            }
        }
        if (periods.size() == 1) {
            int p = periods.get(0);
            int pairStart = (p % 2 == 1) ? p : p - 1;
            String pair = pairStart + "-" + (pairStart + 1);
            if (!PERIOD_PAIR_MAP.containsKey(pair)) {
                throw new IllegalArgumentException("不支持的节次映射: " + periods);
            }
            return pair;
        }
        int first = periods.get(0);
        int second = periods.get(1);
        if (second != first + 1) {
            throw new IllegalArgumentException("periods 必须为连续双节段: " + periods);
        }
        String pair = first + "-" + second;
        if (!PERIOD_PAIR_MAP.containsKey(pair)) {
            throw new IllegalArgumentException("非法双节段: " + pair);
        }
        return pair;
    }

    public int toZfWeekBitmask() {
        return 1 << (week - 1);
    }

    public int toZfPeriodBitmask() {
        int mask = 0;
        for (int p : periods) {
            mask |= (1 << (p - 1));
        }
        return mask;
    }

    public String toZfYearCode() {
        String[] parts = term.split("-");
        if (parts.length < 3) {
            throw new IllegalArgumentException("非法学年学期格式: " + term);
        }
        return parts[0];
    }

    public String toZfTermCode() {
        String[] parts = term.split("-");
        if (parts.length < 3) {
            throw new IllegalArgumentException("非法学年学期格式: " + term);
        }
        return switch (parts[2]) {
            case "1" -> "3";
            case "2" -> "12";
            case "3" -> "16";
            default -> throw new IllegalArgumentException("未知学期序号: " + parts[2]);
        };
    }
}
