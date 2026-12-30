package cn.edu.cumt.campus.governance.application.agent;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 确定性规则意图与槽位解析器（LLM 关闭或降级时使用）。
 */
public final class AgentIntentParser {

    /** 意图常量。 */
    public static final String INTENT_TICKET_LIST = "TICKET_LIST";
    /** 工单详情意图。 */
    public static final String INTENT_TICKET_DETAIL = "TICKET_DETAIL";
    /** 分类统计意图。 */
    public static final String INTENT_TICKET_STATS = "TICKET_STATS";
    /** 健康事件意图。 */
    public static final String INTENT_HEALTH_EVENTS = "HEALTH_EVENTS";
    /** 重复反馈关联候选意图。 */
    public static final String INTENT_RELATION_CANDIDATES = "RELATION_CANDIDATES";
    /** 报告状态意图。 */
    public static final String INTENT_REPORT_STATUS = "REPORT_STATUS";
    /** 创建运营报告意图。 */
    public static final String INTENT_CREATE_REPORT = "CREATE_REPORT";
    /** 处置动作提案意图。 */
    public static final String INTENT_ACTION = "ACTION";
    /** 效能摘要意图。 */
    public static final String INTENT_EFFICIENCY = "EFFICIENCY";
    /** 帮助意图。 */
    public static final String INTENT_HELP = "HELP";

    private static final Pattern TICKET_NO = Pattern.compile("FB-\\d{8}-[0-9A-Fa-f]{16}");
    private static final Pattern REPORT_ID = Pattern.compile("RPT-\\d{8}-[0-9A-Fa-f]{16}");
    private static final Pattern DATE = Pattern.compile("\\d{4}-\\d{2}-\\d{2}");
    private static final Pattern ROOM_ID = Pattern.compile(
            "(?:教室\\s*[:：]?\\s*|roomId=\\s*)([A-Za-z0-9_-]{1,64})|([A-Z]\\d-[A-Z]\\d{3})");
    private static final Pattern KV = Pattern.compile("([A-Za-z][A-Za-z0-9_]*)=([^\\s,，]+)");

    private AgentIntentParser() {
    }

    /**
     * 解析自然语言消息为意图与槽位。
     *
     * @param message 管理员消息
     * @return 意图对象
     */
    public static AgentIntent parse(String message) {
        String text = message == null ? "" : message.trim();
        String ticketNo = firstGroup(TICKET_NO, text);
        String reportId = firstGroup(REPORT_ID, text);
        String roomId = roomId(text);
        String date = firstGroup(DATE, text);
        String status = status(text);
        String type = type(text);
        String groupBy = groupBy(text);
        String action = action(text);
        Map<String, String> params = params(text);

        if (ticketNo != null && action != null) {
            return new AgentIntent(INTENT_ACTION, ticketNo, roomId, status, type, groupBy, date, reportId,
                    action, params);
        }
        if (ticketNo != null && (text.contains("关联") || text.contains("重复"))) {
            return new AgentIntent(INTENT_RELATION_CANDIDATES, ticketNo, roomId, status, type, groupBy,
                    date, reportId, null, params);
        }
        if (ticketNo != null) {
            return new AgentIntent(INTENT_TICKET_DETAIL, ticketNo, roomId, status, type, groupBy,
                    date, reportId, null, params);
        }
        if (reportId != null) {
            return new AgentIntent(INTENT_REPORT_STATUS, null, roomId, status, type, groupBy, date, reportId,
                    null, params);
        }
        if (text.contains("报告") || text.contains("导出")) {
            return new AgentIntent(INTENT_CREATE_REPORT, null, roomId, status, type, groupBy, date, reportId,
                    "CREATE_REPORT", params);
        }
        if (text.contains("健康") || text.toLowerCase().contains("health") || text.contains("巡检")) {
            return new AgentIntent(INTENT_HEALTH_EVENTS, null, roomId, status, type, groupBy, date, reportId,
                    null, params);
        }
        if (text.contains("统计") || text.contains("汇总") || text.contains("分布")) {
            return new AgentIntent(INTENT_TICKET_STATS, null, roomId, status, type, groupBy, date, reportId,
                    null, params);
        }
        if (text.contains("效能") || text.contains("效率") || text.contains("绩效")) {
            return new AgentIntent(INTENT_EFFICIENCY, null, roomId, status, type, groupBy, date, reportId,
                    null, params);
        }
        if (text.contains("积压") || text.contains("超时") || text.contains("工单") || text.contains("列表")
                || text.contains("哪些") || status != null) {
            return new AgentIntent(INTENT_TICKET_LIST, null, roomId, status, type, groupBy, date, reportId,
                    null, params);
        }
        return AgentIntent.of(INTENT_HELP, null, roomId, status, type, groupBy, date, reportId, null);
    }

    private static String firstGroup(Pattern pattern, String text) {
        Matcher matcher = pattern.matcher(text);
        return matcher.find() ? matcher.group() : null;
    }

    private static String roomId(String text) {
        Matcher matcher = ROOM_ID.matcher(text);
        if (!matcher.find()) {
            return null;
        }
        return matcher.group(1) != null ? matcher.group(1) : matcher.group(2);
    }

    private static String status(String text) {
        if (text.contains("待受理") || text.contains("待处理")) {
            return "PENDING";
        }
        if (text.contains("处理中")) {
            return "PROCESSING";
        }
        if (text.contains("人工复核")) {
            return "MANUAL_REVIEW";
        }
        if (text.contains("已修复")) {
            return "REPAIRED";
        }
        if (text.contains("已关闭")) {
            return "CLOSED";
        }
        return null;
    }

    private static String type(String text) {
        if (text.contains("座位损坏") || text.toUpperCase().contains("DAMAGED")) {
            return "DAMAGED";
        }
        if (text.contains("公共设施") || text.toUpperCase().contains("FACILITY")) {
            return "FACILITY";
        }
        if (text.contains("状态不符") || text.contains("显示状态") || text.toUpperCase().contains("STATE_MISMATCH")) {
            return "STATE_MISMATCH";
        }
        return null;
    }

    private static String groupBy(String text) {
        if (text.contains("按状态") || text.contains("状态分布")) {
            return "status";
        }
        if (text.contains("按教室") || text.contains("教室分布")) {
            return "roomId";
        }
        if (text.contains("按类型") || text.contains("类型分布") || text.contains("分类统计")) {
            return "type";
        }
        return "type";
    }

    private static String action(String text) {
        if (text.contains("确认关联") || text.contains("确认归并")) {
            return "RELATION_CONFIRM";
        }
        if (text.contains("拒绝关联") || text.contains("拒绝归并")) {
            return "RELATION_REJECT";
        }
        if (Pattern.compile("(?<!待)受理").matcher(text).find()) {
            return "ACCEPT";
        }
        if (text.contains("核实")) {
            return "VERIFY";
        }
        if (Pattern.compile("(?<!已)修复").matcher(text).find()) {
            return "REPAIR";
        }
        if (Pattern.compile("(?<!已)关闭").matcher(text).find()) {
            return "CLOSE";
        }
        if (text.contains("移交")) {
            return "HANDOVER";
        }
        return null;
    }

    private static Map<String, String> params(String text) {
        Map<String, String> map = new LinkedHashMap<>();
        Matcher matcher = KV.matcher(text);
        while (matcher.find()) {
            map.put(matcher.group(1), matcher.group(2));
        }
        return map;
    }
}
