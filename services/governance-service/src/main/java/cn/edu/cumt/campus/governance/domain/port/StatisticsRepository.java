package cn.edu.cumt.campus.governance.domain.port;

import java.time.Instant;
import java.util.Map;

/**
 * 工单分类统计持久化端口。
 */
public interface StatisticsRepository {

    /**
     * 按指定列分组统计工单数量。
     *
     * @param column 入参 {@code column}
     * @param roomId 教室标识
     * @param from 范围起始时间（UTC）
     * @param to 范围结束时间（UTC）
     * @return 处理结果或查询结果
     */
    Map<String, Long> countTicketsGroupedBy(String column, String roomId, Instant from, Instant to);

    /**
     * 统计范围内工单总数。
     *
     * @param roomId 教室标识
     * @param from 范围起始时间（UTC）
     * @param to 范围结束时间（UTC）
     * @return 处理结果或查询结果
     */
    long countTickets(String roomId, Instant from, Instant to);
}
