package cn.edu.cumt.campus.governance.domain.port;

import cn.edu.cumt.campus.governance.domain.HealthEvent;
import cn.edu.cumt.campus.governance.domain.HealthEventLogItem;
import cn.edu.cumt.campus.governance.domain.HealthEventPage;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * 健康事件与日志持久化端口。
 */
public interface HealthEventRepository {

    /**
     * 按业务标识查询记录。
     *
     * @param eventId 健康事件标识
     * @return 处理结果或查询结果
     */
    Optional<HealthEvent> findById(String eventId);

    /**
     * 查询指定来源、故障类型与作用域键下状态为 OPEN 的事件。
     *
     * @param sourceModule 来源模块编码（A/B/E）
     * @param healthType 健康故障类型
     * @param scopeKey 作用域键
     * @return 处理结果或查询结果
     */
    Optional<HealthEvent> findActive(String sourceModule, String healthType, String scopeKey);

    /**
     * 查询指定来源与作用域键下全部状态为 OPEN 的事件。
     *
     * @param sourceModule 来源模块编码（A/B/E）
     * @param scopeKey 作用域键
     * @return 处理结果或查询结果
     */
    List<HealthEvent> findActiveByScope(String sourceModule, String scopeKey);

    /**
     * 写入新的健康事件记录。
     *
     * @param event 健康事件领域记录
     */
    void insertEvent(HealthEvent event);

    /**
     * 按版本条件更新健康事件，返回是否更新成功。
     *
     * @param event 健康事件领域记录
     * @return 处理结果或查询结果
     */
    boolean updateEvent(HealthEvent event);

    /**
     * 追加健康事件日志。
     *
     * @param eventId 健康事件标识
     * @param action 处置动作（CONFIRM/REJECT）
     * @param operatorId 操作人用户标识
     * @param evidenceJson 证据 JSON 字符串
     * @param beforeStatus 变更前状态
     * @param afterStatus 变更后状态
     * @param occurredAt 事件发生时间（UTC）
     * @param traceId X-Trace-Id 链路追踪标识
     */
    void insertLog(
            String eventId,
            String action,
            String operatorId,
            String evidenceJson,
            String beforeStatus,
            String afterStatus,
            Instant occurredAt,
            String traceId
    );

    /**
     * 查询健康事件日志轨迹。
     *
     * @param eventId 健康事件标识
     * @return 处理结果或查询结果
     */
    List<HealthEventLogItem> findLogs(String eventId);

    /**
     * 按分页与过滤条件检索记录。
     *
     * @param roomId 教室标识
     * @param status 状态过滤条件
     * @param page 页码（从 1 开始，默认 1）
     * @param pageSize 每页条数（默认 20，最大 100）
     * @return 处理结果或查询结果
     */
    HealthEventPage search(String roomId, String status, int page, int pageSize);
}
