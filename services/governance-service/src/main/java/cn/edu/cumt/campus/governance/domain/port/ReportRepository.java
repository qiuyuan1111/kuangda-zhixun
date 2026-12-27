package cn.edu.cumt.campus.governance.domain.port;

import cn.edu.cumt.campus.governance.domain.ReportIdempotency;
import cn.edu.cumt.campus.governance.domain.ReportTask;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 报告任务、快照、幂等与统计持久化端口。
 */
public interface ReportRepository {

    /**
     * 按业务标识查询记录。
     *
     * @param reportId 报告编号
     * @return 处理结果或查询结果
     */
    Optional<ReportTask> findById(String reportId);

    /**
     * 写入报告任务记录。
     *
     * @param task 报告任务记录
     */
    void insertTask(ReportTask task);

    /**
     * 写入报告统计快照记录。
     *
     * @param reportId 报告编号
     * @param snapshotAt 报告统计快照时间
     * @param statisticsJson 统计结果 JSON
     * @param sourceRecordsJson 来源记录 JSON
     * @param missingDataNotesJson 缺失数据说明 JSON
     * @param snapshotHash 快照内容 SHA-256 摘要
     * @param createdAt 创建时间
     */
    void insertSnapshot(
            String reportId,
            Instant snapshotAt,
            String statisticsJson,
            String sourceRecordsJson,
            String missingDataNotesJson,
            String snapshotHash,
            Instant createdAt
    );

    /**
     * 将 PENDING 报告任务 CAS 领取为 RUNNING。
     *
     * @param reportId 报告编号
     * @param startedAt 任务开始时间
     * @return 处理结果或查询结果
     */
    boolean claimPending(String reportId, Instant startedAt);

    /**
     * 将 RUNNING 报告任务更新为 SUCCESS 并记录产物信息。
     *
     * @param reportId 报告编号
     * @param snapshotAt 报告统计快照时间
     * @param objectKey 私有存储对象键
     * @param fileHash 报告文件 SHA-256 摘要
     * @param finishedAt 完成时间
     * @return 处理结果或查询结果
     */
    boolean completeSuccess(String reportId, Instant snapshotAt, String objectKey, String fileHash, Instant finishedAt);

    /**
     * 将 RUNNING 报告任务更新为 FAILED 并记录脱敏错误信息。
     *
     * @param reportId 报告编号
     * @param errorMessage 脱敏后的失败原因
     * @param finishedAt 完成时间
     * @return 处理结果或查询结果
     */
    boolean completeFailed(String reportId, String errorMessage, Instant finishedAt);

    /**
     * 回收超过时限的 RUNNING 任务并重置为 PENDING。
     *
     * @param startedBefore 超时判定截止时间
     * @return 处理结果或查询结果
     */
    int resetStaleRunning(Instant startedBefore);

    /**
     * 批量查询待处理报告任务编号。
     *
     * @param limit 批量查询数量上限
     * @return 处理结果或查询结果
     */
    List<String> findPendingIds(int limit);

    /**
     * 判断报告快照是否已存在。
     *
     * @param reportId 报告编号
     * @return 处理结果或查询结果
     */
    boolean hasSnapshot(String reportId);

    /**
     * 按调用方、操作与幂等键查询幂等记录。
     *
     * @param callerId 调用方用户标识
     * @param operation 幂等操作标识
     * @param idempotencyKey Idempotency-Key 幂等键
     * @return 处理结果或查询结果
     */
    Optional<ReportIdempotency> findIdempotency(String callerId, String operation, String idempotencyKey);

    /**
     * 写入报告幂等记录。
     *
     * @param callerId 调用方用户标识
     * @param operation 幂等操作标识
     * @param idempotencyKey Idempotency-Key 幂等键
     * @param requestHash 请求摘要（SHA-256）
     * @param responseJson 已保存的响应 JSON
     * @param createdAt 创建时间
     */
    void insertIdempotency(
            String callerId,
            String operation,
            String idempotencyKey,
            String requestHash,
            String responseJson,
            Instant createdAt
    );

    /**
     * 统计范围内工单总数。
     *
     * @param from 范围起始时间（UTC）
     * @param to 范围结束时间（UTC）
     * @param roomId 教室标识
     * @return 处理结果或查询结果
     */
    long countTickets(Instant from, Instant to, String roomId);

    /**
     * 按指定列分组统计范围内工单数量。
     *
     * @param column 入参 {@code column}
     * @param from 范围起始时间（UTC）
     * @param to 范围结束时间（UTC）
     * @param roomId 教室标识
     * @return 处理结果或查询结果
     */
    Map<String, Long> countTicketsBy(String column, Instant from, Instant to, String roomId);

    /**
     * 查询范围内全部工单号。
     *
     * @param from 范围起始时间（UTC）
     * @param to 范围结束时间（UTC）
     * @param roomId 教室标识
     * @return 处理结果或查询结果
     */
    List<String> findTicketNumbers(Instant from, Instant to, String roomId);

    /**
     * 统计范围内健康事件总数。
     *
     * @param from 范围起始时间（UTC）
     * @param to 范围结束时间（UTC）
     * @param roomId 教室标识
     * @return 处理结果或查询结果
     */
    long countHealthEvents(Instant from, Instant to, String roomId);

    /**
     * 按指定列分组统计范围内健康事件数量。
     *
     * @param column 入参 {@code column}
     * @param from 范围起始时间（UTC）
     * @param to 范围结束时间（UTC）
     * @param roomId 教室标识
     * @return 处理结果或查询结果
     */
    Map<String, Long> countHealthEventsBy(String column, Instant from, Instant to, String roomId);

    /**
     * 查询范围内全部健康事件编号。
     *
     * @param from 范围起始时间（UTC）
     * @param to 范围结束时间（UTC）
     * @param roomId 教室标识
     * @return 处理结果或查询结果
     */
    List<String> findHealthEventIds(Instant from, Instant to, String roomId);
}
