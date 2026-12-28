package cn.edu.cumt.campus.resource.agent.infrastructure;

import cn.edu.cumt.campus.resource.agent.domain.AgentModels;
import cn.edu.cumt.campus.resource.agent.domain.AgentPlannerPort;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 确定性规则规划引擎（无外部 API Key 时默认引擎 & LLM 超时/故障自动降级兜底引擎）。
 * 负责场景分类、白名单只读工具序列选择，以及中文突发调度与公告文本结构化抽取。
 */
@Component("deterministicRulePlanner")
public class DeterministicRulePlanner implements AgentPlannerPort {

    private static final ZoneId CAMPUS_ZONE = ZoneId.of("Asia/Shanghai");
    private static final Pattern DATE_PATTERN = Pattern.compile("(20\\d{2}-\\d{2}-\\d{2})");
    private static final Pattern PERIOD_PAIR_PATTERN = Pattern.compile("(1-2|3-4|5-6|7-8|9-10|11-12)");
    private static final Pattern BUILDING_PATTERN = Pattern.compile(
            "(?:博学楼\\s*([1-5])\\s*号楼|博\\s*([1-5一二三四五])|(?<![A-Za-z0-9])B([1-5])(?!\\d))"
    );
    private static final Pattern ROOM_TOKEN_PATTERN = Pattern.compile(
            "(?:(?:博学楼\\s*([1-5])\\s*号楼|博\\s*([1-5一二三四五])|(?<![A-Za-z0-9])B([1-5])(?!\\d))"
                    + "\\s*[-—_]?\\s*)?([A-Ea-e]\\d{3})(?:\\s*[(（]?\\s*(\\d{2,3})\\s*座?[)）]?)?"
    );

    @Override
    public AgentModels.PlannerPlan plan(AgentModels.AgentPlanContext context) {
        String resolvedMode = resolveMode(context);
        List<String> tools = switch (resolvedMode) {
            case "DIAGNOSE_NOTICE" -> List.of(
                    "diagnose_notice_anomalies",
                    "analyze_capacity_drift",
                    "preview_publish_impact"
            );
            case "SCHEDULE_PARSE" -> List.of(
                    "resolve_classroom_catalog",
                    "preview_publish_impact"
            );
            case "NOTICE_INGEST" -> List.of(
                    "resolve_classroom_catalog",
                    "analyze_capacity_drift",
                    "preview_publish_impact"
            );
            default -> List.of(
                    "inspect_pending_queue",
                    "inspect_collection_health"
            );
        };

        Map<String, Object> hints = new LinkedHashMap<>();
        if ("SCHEDULE_PARSE".equals(resolvedMode)) {
            hints.put("scheduleActions", extractScheduleActions(context.instruction()));
        } else if ("NOTICE_INGEST".equals(resolvedMode)) {
            hints.put("extractedNotice", extractNoticeDraftFromText(context));
        }

        String notes = switch (resolvedMode) {
            case "DIAGNOSE_NOTICE" -> "规则规划器：按“异常明细诊断 → 容量差核对 → 发布影响预演”三步工具链核查目标公告。";
            case "SCHEDULE_PARSE" -> "规则规划器：抽取突发调度意图，按“台账精确对齐 → 开放资格影响预演”两步生成待确认变更提案。";
            case "NOTICE_INGEST" -> "规则规划器：从非结构化公告文本/图片描述抽取范围与教室清单，经台账与布局容量核对后生成草稿提案。";
            default -> "规则规划器：按“待审与逾期队列扫描 → 采集健康巡检”两步执行全局巡检。";
        };
        return new AgentModels.PlannerPlan(resolvedMode, tools, notes, hints);
    }

    @Override
    public String engineName() {
        return "RULES_DETERMINISTIC";
    }

    private String resolveMode(AgentModels.AgentPlanContext ctx) {
        String req = ctx.requestedMode() == null ? "AUTO" : ctx.requestedMode().trim().toUpperCase(Locale.ROOT);
        if (!req.isBlank() && !"AUTO".equals(req)) {
            return req;
        }
        boolean hasNoticeTextOrImg = (ctx.rawNoticeText() != null && !ctx.rawNoticeText().isBlank())
                || (ctx.imageBase64() != null && !ctx.imageBase64().isBlank());
        if (hasNoticeTextOrImg) {
            return "NOTICE_INGEST";
        }
        if (ctx.noticeId() != null && !ctx.noticeId().isBlank()) {
            return "DIAGNOSE_NOTICE";
        }
        String text = ctx.instruction() == null ? "" : ctx.instruction();
        if (containsAny(text, "临时关闭", "临关", "闭馆", "停用", "封楼", "停电", "恢复开放", "重新启用", "考场")) {
            return "SCHEDULE_PARSE";
        }
        if (containsAny(text, "公众号", "截图", "录入公告", "转草稿", "解析公告文本")) {
            return "NOTICE_INGEST";
        }
        if (containsAny(text, "诊断", "异常行", "错楼", "驳回", "容量差")) {
            return "DIAGNOSE_NOTICE";
        }
        return "PATROL";
    }

    /**
     * 从中文自然语言调度指令中抽取教室临关/恢复与楼栋停用/启用子意图。
     */
    public List<Map<String, Object>> extractScheduleActions(String instruction) {
        if (instruction == null || instruction.isBlank()) {
            return List.of();
        }
        List<Map<String, Object>> actions = new ArrayList<>();
        String[] clauses = instruction.split("[，,。；;\\n]+");
        String inheritedBuilding = null;

        for (String rawClause : clauses) {
            String clause = rawClause.trim();
            if (clause.isEmpty()) {
                continue;
            }
            String clauseBuilding = findFirstBuildingId(clause);
            if (clauseBuilding != null) {
                inheritedBuilding = clauseBuilding;
            }
            boolean isRestore = containsAny(clause, "恢复", "解除关闭", "重新开放", "重新启用", "启用");
            boolean isBuildingWide = containsAny(clause, "全楼", "整栋", "整楼", "教学楼停用", "楼栋停用")
                    || (containsAny(clause, "停用", "启用") && !ROOM_TOKEN_PATTERN.matcher(clause).find());

            String reason = extractReason(clause, isRestore ? "管理员通过智能助手恢复开放" : "管理员通过智能助手临时调度关闭");

            if (isBuildingWide && (clauseBuilding != null || inheritedBuilding != null)) {
                String bId = clauseBuilding != null ? clauseBuilding : inheritedBuilding;
                Map<String, Object> act = new LinkedHashMap<>();
                act.put("targetType", "BUILDING");
                act.put("buildingId", bId);
                act.put("enabled", isRestore);
                act.put("reason", reason);
                actions.add(act);
                continue;
            }

            Matcher m = ROOM_TOKEN_PATTERN.matcher(clause);
            Set<String> roomTokens = new LinkedHashSet<>();
            String lastB = clauseBuilding != null ? clauseBuilding : inheritedBuilding;
            while (m.find()) {
                String b = normalizeBuildingGroup(m.group(1), m.group(2), m.group(3));
                if (b != null) {
                    lastB = b;
                }
                String roomNo = m.group(4).toUpperCase(Locale.ROOT);
                if (lastB != null) {
                    roomTokens.add(lastB + "-" + roomNo);
                } else {
                    roomTokens.add(roomNo);
                }
            }
            if (!roomTokens.isEmpty()) {
                for (String token : roomTokens) {
                    Map<String, Object> act = new LinkedHashMap<>();
                    act.put("targetType", "CLASSROOM");
                    act.put("roomToken", token);
                    act.put("temporarilyClosed", !isRestore);
                    act.put("closeReason", isRestore ? null : reason);
                    actions.add(act);
                }
            }
        }
        return actions;
    }

    /**
     * 从非结构化公告文本或指令中抽取目标日期、楼栋、双节段与教室清单。
     */
    public Map<String, Object> extractNoticeDraftFromText(AgentModels.AgentPlanContext ctx) {
        String combined = ((ctx.rawNoticeText() == null ? "" : ctx.rawNoticeText()) + "\n"
                + (ctx.instruction() == null ? "" : ctx.instruction())).trim();

        LocalDate date = ctx.targetDate();
        if (date == null) {
            Matcher dm = DATE_PATTERN.matcher(combined);
            if (dm.find()) {
                date = LocalDate.parse(dm.group(1));
            } else if (combined.contains("明天")) {
                date = LocalDate.now(CAMPUS_ZONE).plusDays(1);
            } else {
                date = LocalDate.now(CAMPUS_ZONE);
            }
        }

        String periodPair = ctx.periodPair();
        if (periodPair == null || periodPair.isBlank()) {
            Matcher pm = PERIOD_PAIR_PATTERN.matcher(combined);
            if (pm.find()) {
                periodPair = pm.group(1);
            } else if (combined.contains("早一二") || combined.contains("一二节")) {
                periodPair = "1-2";
            } else if (combined.contains("三四节")) {
                periodPair = "3-4";
            } else if (combined.contains("五六节") || combined.contains("下午")) {
                periodPair = "5-6";
            } else if (combined.contains("七八节")) {
                periodPair = "7-8";
            } else if (combined.contains("晚") || combined.contains("九十节")) {
                periodPair = "9-10";
            } else {
                periodPair = "3-4";
            }
        }

        String buildingId = ctx.buildingId();
        if (buildingId == null || buildingId.isBlank()) {
            buildingId = findFirstBuildingId(combined);
        }

        List<Map<String, Object>> extractedRooms = new ArrayList<>();
        Set<String> dedup = new LinkedHashSet<>();
        Matcher rm = ROOM_TOKEN_PATTERN.matcher(combined);
        String currentBuilding = buildingId;
        while (rm.find()) {
            String b = normalizeBuildingGroup(rm.group(1), rm.group(2), rm.group(3));
            if (b != null) {
                currentBuilding = b;
                if (buildingId == null) {
                    buildingId = b;
                }
            }
            String roomNo = rm.group(4).toUpperCase(Locale.ROOT);
            String token = currentBuilding != null ? currentBuilding + "-" + roomNo : roomNo;
            if (!dedup.add(token)) {
                continue;
            }
            Integer seatCount = rm.group(5) != null ? Integer.parseInt(rm.group(5)) : null;
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("rawToken", token);
            item.put("buildingHint", currentBuilding);
            item.put("roomNo", roomNo);
            item.put("seatCount", seatCount);
            extractedRooms.add(item);
        }

        Map<String, Object> draft = new LinkedHashMap<>();
        draft.put("targetDate", date.toString());
        draft.put("buildingId", buildingId != null ? buildingId : "B2");
        draft.put("periodPair", periodPair);
        draft.put("venueCategory", "公用多媒体");
        draft.put("hasImageAttachment", ctx.imageBase64() != null && !ctx.imageBase64().isBlank());
        draft.put("extractedRooms", extractedRooms);
        return draft;
    }

    private static String findFirstBuildingId(String text) {
        Matcher bm = BUILDING_PATTERN.matcher(text);
        if (bm.find()) {
            return normalizeBuildingGroup(bm.group(1), bm.group(2), bm.group(3));
        }
        return null;
    }

    private static String normalizeBuildingGroup(String g1, String g2, String g3) {
        String raw = g1 != null ? g1 : (g2 != null ? g2 : g3);
        if (raw == null) {
            return null;
        }
        return switch (raw) {
            case "1", "一" -> "B1";
            case "2", "二" -> "B2";
            case "3", "三" -> "B3";
            case "4", "四" -> "B4";
            case "5", "五" -> "B5";
            default -> null;
        };
    }

    private static String extractReason(String clause, String defaultReason) {
        int idx = clause.indexOf("因");
        if (idx >= 0 && idx + 1 < clause.length()) {
            String sub = clause.substring(idx + 1).trim();
            if (sub.length() > 80) {
                sub = sub.substring(0, 80);
            }
            if (!sub.isEmpty()) {
                return sub;
            }
        }
        return defaultReason;
    }

    private static boolean containsAny(String text, String... keywords) {
        if (text == null) {
            return false;
        }
        for (String kw : keywords) {
            if (text.contains(kw)) {
                return true;
            }
        }
        return false;
    }
}
