package cn.edu.cumt.campus.search.infrastructure.agent;

import cn.edu.cumt.campus.search.domain.model.BuildingBrief;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * C 模块对话输入中的楼栋简称归一：
 * 博学楼N号楼 ←→ 博N / 博中文数字；梅苑学生公寓 ←→ 梅 / 梅一 / 梅二 等“苑”级统称。
 * 仅用于槽位解析，不改写用户原话，也不改变 A 模块的楼栋主数据。
 */
final class BuildingAliasResolver {

    private static final Pattern BO_XUE_BUILDING = Pattern.compile("^博学楼\\s*(\\d+)\\s*号楼$");
    private static final String[] CHINESE_DIGITS = {"零", "一", "二", "三", "四", "五", "六", "七", "八", "九"};
    private static final String TARGET_TYPE = "TEACHING";

    private BuildingAliasResolver() {
    }

    static String targetType() {
        return TARGET_TYPE;
    }

    static boolean isDorm(BuildingBrief building) {
        return building != null && "DORM".equalsIgnoreCase(safe(building.buildingType()));
    }

    static boolean isTeaching(BuildingBrief building) {
        return building != null && TARGET_TYPE.equalsIgnoreCase(safe(building.buildingType()));
    }

    /**
     * 生成某栋楼在输入文本中的全部可识别叫法：原始 ID、完整名称、去掉后缀的简称、
     * 博学楼 N 号楼的“博N/博中文数字”别名、宿舍“某苑”的单字前缀。
     */
    static Set<String> tokens(BuildingBrief building) {
        Set<String> tokens = new LinkedHashSet<>();
        if (building == null) {
            return tokens;
        }
        String id = safe(building.buildingId());
        String name = safe(building.buildingName());
        if (!id.isEmpty()) {
            tokens.add(id);
        }
        if (!name.isEmpty()) {
            tokens.add(name);
            String withoutSuffix = name.replace("号楼", "").replace("号教学楼", "");
            tokens.add(withoutSuffix);
            String simple = withoutSuffix
                    .replace("学生公寓", "")
                    .replace("公寓", "")
                    .replace("食堂", "")
                    .replace("楼", "");
            if (simple.length() >= 2) {
                tokens.add(simple);
            }
            Matcher boXue = BO_XUE_BUILDING.matcher(name.replaceAll("\\s+", ""));
            if (boXue.matches()) {
                int number = Integer.parseInt(boXue.group(1));
                String chinese = chineseNumber(number);
                if (chinese != null) {
                    tokens.add("博" + chinese);
                    tokens.add("博" + number);
                    tokens.add("博" + chinese + "楼");
                    tokens.add("博" + number + "楼");
                }
            }
            if (isDorm(building) && simple.length() >= 2 && simple.endsWith("苑")) {
                // 学生口语里“梅一/梅二/梅”都指梅苑学生公寓，不拆成独立楼栋。
                tokens.add(simple.substring(0, 1));
            }
        }
        // “宿舍”只是泛称，不能映射到具体宿舍楼。
        tokens.remove("宿舍");
        tokens.removeIf(token -> token == null || token.isBlank());
        return tokens;
    }

    /**
     * 文本中是否出现该楼栋的任一叫法；含英文/数字的编号做边界保护，避免 B1 误匹配 B10。
     */
    static boolean matchesText(String text, BuildingBrief building) {
        if (text == null || text.isEmpty() || building == null) {
            return false;
        }
        for (String token : tokens(building)) {
            if (containsToken(text, token)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 模型返回的楼栋编号/名称/简称归一为 A 模块的 buildingId。
     *
     * @param allowedType 非空时只接受该 buildingType（目标教学楼只接受 TEACHING）
     */
    static String resolveExact(String value, List<BuildingBrief> buildings, String allowedType) {
        if (value == null || value.isBlank() || buildings == null) {
            return null;
        }
        String trimmed = value.trim();
        for (BuildingBrief building : buildings) {
            if (!allowed(building, allowedType)) {
                continue;
            }
            if (building.buildingId() != null && building.buildingId().trim().equalsIgnoreCase(trimmed)) {
                return building.buildingId();
            }
        }
        for (BuildingBrief building : buildings) {
            if (!allowed(building, allowedType)) {
                continue;
            }
            if (building.buildingName() != null && building.buildingName().trim().equals(trimmed)) {
                return building.buildingId();
            }
        }
        for (BuildingBrief building : buildings) {
            if (!allowed(building, allowedType)) {
                continue;
            }
            for (String token : tokens(building)) {
                if (token.equalsIgnoreCase(trimmed)) {
                    return building.buildingId();
                }
            }
        }
        // 模型可能返回“梅二”这类“苑”级细分口语，或带口语化前后缀的名称；按包含关系兜底。
        Set<String> matched = new LinkedHashSet<>();
        for (BuildingBrief building : buildings) {
            if (allowed(building, allowedType) && matchesText(trimmed, building)) {
                matched.add(building.buildingId());
            }
        }
        return matched.size() == 1 ? matched.iterator().next() : null;
    }

    private static boolean allowed(BuildingBrief building, String allowedType) {
        if (building == null || building.buildingId() == null || building.buildingId().isBlank()) {
            return false;
        }
        return allowedType == null || allowedType.equalsIgnoreCase(safe(building.buildingType()));
    }

    private static boolean containsToken(String text, String token) {
        if (token.matches(".*[A-Za-z0-9].*")) {
            Pattern pattern = Pattern.compile(
                    "(?i)(?<![A-Za-z0-9])" + Pattern.quote(token) + "(?![A-Za-z0-9])");
            return pattern.matcher(text).find();
        }
        return text.contains(token);
    }

    private static String chineseNumber(int number) {
        if (number < 1 || number > 9) {
            return null;
        }
        return CHINESE_DIGITS[number];
    }

    private static String safe(String value) {
        return value == null ? "" : value.trim();
    }
}