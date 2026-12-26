package cn.edu.cumt.campus.governance.domain.port;

import cn.edu.cumt.campus.governance.domain.OutboxEventRow;

import java.time.Instant;
import java.util.List;

/**
 * 事务性发件箱中继持久化端口。
 */
public interface OutboxRelayRepository {

    /**
     * 查询到期待投递或租约已过期的 PENDING 发件箱事件。
     *
     * @param now 当前时刻（UTC）
     * @param limit 批量查询数量上限
     * @return 处理结果或查询结果
     */
    List<OutboxEventRow> findDispatchable(Instant now, int limit);

    /**
     * 以租约令牌 CAS 认领待投递事件。
     *
     * @param eventId 健康事件标识
     * @param expectedStatus 期望的当前状态
     * @param expectedRetryCount 期望的当前重试次数
     * @param expectedLeaseUntil 期望的当前租约截止时间
     * @param leaseUntil 新租约截止时间
     * @param leaseToken 本次认领的租约令牌
     * @param now 当前时刻（UTC）
     * @return 处理结果或查询结果
     */
    boolean claim(
            String eventId,
            String expectedStatus,
            int expectedRetryCount,
            Instant expectedLeaseUntil,
            Instant leaseUntil,
            String leaseToken,
            Instant now
    );

    /**
     * 在租约仍有效时标记事件已发布。
     *
     * @param eventId 健康事件标识
     * @param leaseToken 本次认领的租约令牌
     * @param publishedAt 发布时间
     * @return 处理结果或查询结果
     */
    boolean markPublished(String eventId, String leaseToken, Instant publishedAt);

    /**
     * 在租约仍有效时记录投递失败、重试次数与下次重试时间。
     *
     * @param eventId 健康事件标识
     * @param leaseToken 本次认领的租约令牌
     * @param expectedRetryCount 期望的当前重试次数
     * @param newRetryCount 更新后的重试次数
     * @param newStatus 更新后的状态
     * @param nextRetryAt 下次重试时间
     * @param lastError 脱敏后的最近一次失败原因
     * @return 处理结果或查询结果
     */
    boolean markFailed(
            String eventId,
            String leaseToken,
            int expectedRetryCount,
            int newRetryCount,
            String newStatus,
            Instant nextRetryAt,
            String lastError
    );
}
