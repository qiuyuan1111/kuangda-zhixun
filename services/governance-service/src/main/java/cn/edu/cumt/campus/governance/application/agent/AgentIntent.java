package cn.edu.cumt.campus.governance.application.agent;

import java.util.Map;

/**
 * 治理效能 Agent 解析后的意图与槽位。
 */
public record AgentIntent(
        String intent,
        String ticketNo,
        String roomId,
        String status,
        String type,
        String groupBy,
        String date,
        String reportId,
        String action,
        Map<String, String> params
) {

    /**
     * 构造无附加参数的意图。
     *
     * @param intent   意图名
     * @param ticketNo 工单号
     * @param roomId   教室标识
     * @param status   工单状态
     * @param type     问题类型
     * @param groupBy  统计分组维度
     * @param date     日期
     * @param reportId 报告编号
     * @param action   动作
     * @return 意图对象
     */
    public static AgentIntent of(String intent, String ticketNo, String roomId, String status,
                                 String type, String groupBy, String date, String reportId, String action) {
        return new AgentIntent(intent, ticketNo, roomId, status, type, groupBy, date, reportId, action, Map.of());
    }

    /**
     * 附加 key=value 参数。
     *
     * @param extra 附加参数
     * @return 新意图对象
     */
    public AgentIntent withParams(Map<String, String> extra) {
        return new AgentIntent(intent, ticketNo, roomId, status, type, groupBy, date, reportId, action,
                extra == null ? Map.of() : Map.copyOf(extra));
    }
}
