package cn.edu.cumt.campus.search.domain.policy;

import java.util.regex.Pattern;

/**
 * IF-C-01 slot 与双节段/公告时段口径（BR-A-015：单节查询按其所属双节段读取整段清单）。
 */
public final class SlotPolicy {

    private static final Pattern SLOT_PATTERN = Pattern.compile("^S([1-9]|1[0-2])$");

    private SlotPolicy() {
    }

    /**
     * 校验并返回单节编号（1~12）；非法返回 null。
     */
    public static Integer parseSlotNo(String slot) {
        if (slot == null) {
            return null;
        }
        var matcher = SLOT_PATTERN.matcher(slot.trim());
        if (!matcher.matches()) {
            return null;
        }
        return Integer.parseInt(matcher.group(1));
    }

    /**
     * 单节编号映射到所属双节段（A 口径 1-2 ~ 9-10；S11/S12 按 11-12 处理，待组长确认，见 PR）。
     */
    public static String toPeriodPair(int slotNo) {
        int pairStart = switch (slotNo) {
            case 1, 2 -> 1;
            case 3, 4 -> 3;
            case 5, 6 -> 5;
            case 7, 8 -> 7;
            case 9, 10 -> 9;
            case 11, 12 -> 11;
            default -> throw new IllegalArgumentException("slot 超出范围: " + slotNo);
        };
        return pairStart + "-" + (pairStart + 1);
    }

    /**
     * 公告适用时段展示口径：双节段 3-4 -> S3-S4（见 module-c.yaml 响应示例）。
     */
    public static String toNoticeSlot(String periodPair) {
        if (periodPair == null || periodPair.isBlank()) {
            return null;
        }
        String[] parts = periodPair.trim().split("-");
        if (parts.length != 2) {
            return periodPair.trim();
        }
        return "S" + parts[0] + "-S" + parts[1];
    }
}
