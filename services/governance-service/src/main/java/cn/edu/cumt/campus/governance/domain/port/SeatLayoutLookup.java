package cn.edu.cumt.campus.governance.domain.port;

import java.util.Map;

/**
 * 座位标签查询端口（通过 A 布局映射行/列）。
 */
public interface SeatLayoutLookup {

    /**
     * 查询指定教室/布局版本下 posId 到行列标签的映射。
     *
     * @param roomId 教室标识
     * @param layoutVersion 布局版本号
     * @param traceId X-Trace-Id 链路追踪标识
     * @return 处理结果或查询结果
     */
    Map<String, String> seatLabels(String roomId, long layoutVersion, String traceId);
}
