package cn.edu.cumt.campus.search.domain.model;

import java.util.Locale;

/**
 * IF-C-01 sort 枚举（评审项 R-06）。
 */
public enum SortOption {
    FREE_DESC("可推荐空座数降序；并列按教学楼编码、房间号升序；未知置末"),
    LOCATION_ASC("教学楼编码、楼层、房间号升序");

    private final String ruleText;

    SortOption(String ruleText) {
        this.ruleText = ruleText;
    }

    public String ruleText() {
        return ruleText;
    }

    public static boolean isValid(String raw) {
        if (raw == null || raw.isBlank()) {
            return false;
        }
        for (SortOption option : values()) {
            if (option.name().equals(raw.trim())) {
                return true;
            }
        }
        return false;
    }

    public static SortOption parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return FREE_DESC;
        }
        try {
            return SortOption.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("sort 非枚举值: " + raw);
        }
    }
}
