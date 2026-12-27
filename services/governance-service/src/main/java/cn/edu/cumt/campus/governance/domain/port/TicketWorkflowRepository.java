package cn.edu.cumt.campus.governance.domain.port;

import cn.edu.cumt.campus.governance.domain.AdminTicket;
import cn.edu.cumt.campus.governance.domain.AdminTicketPage;
import cn.edu.cumt.campus.governance.domain.RestrictionCaseRow;
import cn.edu.cumt.campus.governance.domain.RestrictionRow;
import cn.edu.cumt.campus.governance.domain.RestrictionSnapshotData;
import cn.edu.cumt.campus.governance.domain.StoredIdempotency;
import cn.edu.cumt.campus.governance.domain.TicketAuditItem;
import cn.edu.cumt.campus.governance.domain.TicketEvidenceItem;
import cn.edu.cumt.campus.governance.domain.TicketTransferRow;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * 工单流转、限制、故障项、移交、发件箱与幂等持久化端口。
 */
public interface TicketWorkflowRepository {

    /**
     * 按工单号查询工单。
     *
     * @param ticketNo 工单号
     * @return 处理结果或查询结果
     */
    Optional<AdminTicket> findTicket(String ticketNo);

    /**
     * 按工单号加锁查询工单以执行状态流转。
     *
     * @param ticketNo 工单号
     * @return 处理结果或查询结果
     */
    Optional<AdminTicket> findTicketForUpdate(String ticketNo);

    /**
     * 按分页与过滤条件查询管理员工单。
     *
     * @param roomId 教室标识
     * @param status 状态过滤条件
     * @param type 问题类型过滤条件
     * @param page 页码（从 1 开始，默认 1）
     * @param pageSize 每页条数（默认 20，最大 100）
     * @return 处理结果或查询结果
     */
    AdminTicketPage searchTickets(String roomId, String status, String type, int page, int pageSize);

    /**
     * 查询工单审计明细。
     *
     * @param ticketNo 工单号
     * @return 处理结果或查询结果
     */
    List<TicketAuditItem> findAudits(String ticketNo);

    /**
     * 查询工单核实证据列表。
     *
     * @param ticketNo 工单号
     * @return 处理结果或查询结果
     */
    List<TicketEvidenceItem> findEvidence(String ticketNo);

    /**
     * 按期望版本乐观更新工单，返回是否更新成功。
     *
     * @param updated 更新后的工单
     * @param expectedVersion 期望的乐观锁版本
     * @return 处理结果或查询结果
     */
    boolean updateTicket(AdminTicket updated, long expectedVersion);

    /**
     * 追加工单审计记录。
     *
     * @param ticketNo 工单号
     * @param operatorId 操作人用户标识
     * @param action 处置动作（CONFIRM/REJECT）
     * @param beforeStatus 变更前状态
     * @param afterStatus 变更后状态
     * @param beforeSnapshot 入参 {@code beforeSnapshot}
     * @param afterSnapshot 入参 {@code afterSnapshot}
     * @param conclusion 处置结论
     * @param occurredAt 事件发生时间（UTC）
     * @param traceId X-Trace-Id 链路追踪标识
     */
    void insertAudit(
            String ticketNo,
            String operatorId,
            String action,
            String beforeStatus,
            String afterStatus,
            String beforeSnapshot,
            String afterSnapshot,
            String conclusion,
            Instant occurredAt,
            String traceId
    );

    /**
     * 写入工单核实证据记录。
     *
     * @param ticketNo 工单号
     * @param evidenceType 入参 {@code evidenceType}
     * @param description 入参 {@code description}
     * @param uploaderId 证据上传人用户标识
     * @param createdAt 创建时间
     */
    void insertEvidence(String ticketNo, String evidenceType, String description, String uploaderId, Instant createdAt);

    /**
     * 按调用方、操作与幂等键查询幂等记录。
     *
     * @param callerId 调用方用户标识
     * @param operation 幂等操作标识
     * @param idempotencyKey Idempotency-Key 幂等键
     * @return 处理结果或查询结果
     */
    Optional<StoredIdempotency> findIdempotency(String callerId, String operation, String idempotencyKey);

    /**
     * 写入幂等记录。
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
     * 查询指定教室/布局/位置的限制聚合记录。
     *
     * @param roomId 教室标识
     * @param layoutVersion 布局版本号
     * @param posId 座位内部位置标识（仅内部使用）
     * @return 处理结果或查询结果
     */
    Optional<RestrictionRow> findRestriction(String roomId, long layoutVersion, String posId);

    /**
     * 加锁查询限制聚合记录。
     *
     * @param roomId 教室标识
     * @param layoutVersion 布局版本号
     * @param posId 座位内部位置标识（仅内部使用）
     * @return 处理结果或查询结果
     */
    Optional<RestrictionRow> findRestrictionForUpdate(String roomId, long layoutVersion, String posId);

    /**
     * 核实影响使用时原子递增限制聚合的故障计数与版本。
     *
     * @param roomId 教室标识
     * @param layoutVersion 布局版本号
     * @param posId 座位内部位置标识（仅内部使用）
     * @param reason 原因说明
     * @param ticketNo 工单号
     * @param now 当前时刻（UTC）
     * @return 处理结果或查询结果
     */
    RestrictionRow incrementRestrictionForVerify(
            String roomId,
            long layoutVersion,
            String posId,
            String reason,
            String ticketNo,
            Instant now
    );

    /**
     * 按期望版本乐观更新限制聚合记录。
     *
     * @param row 领域/持久化记录
     * @param expectedVersion 期望的乐观锁版本
     * @return 处理结果或查询结果
     */
    boolean updateRestriction(RestrictionRow row, long expectedVersion);

    /**
     * 按故障项编号查询故障项记录。
     *
     * @param conditionId 故障项编号
     * @return 处理结果或查询结果
     */
    Optional<RestrictionCaseRow> findCase(String conditionId);

    /**
     * 写入座位故障项记录。
     *
     * @param row 领域/持久化记录
     */
    void insertCase(RestrictionCaseRow row);

    /**
     * 将故障项标记为已修复并记录修复人与时间。
     *
     * @param conditionId 故障项编号
     * @param repairedBy 修复操作人用户标识
     * @param repairedAt 修复时间
     */
    void markCaseRepaired(String conditionId, String repairedBy, Instant repairedAt);

    /**
     * 统计指定座位当前活动故障项数量。
     *
     * @param roomId 教室标识
     * @param layoutVersion 布局版本号
     * @param posId 座位内部位置标识（仅内部使用）
     * @return 处理结果或查询结果
     */
    int countActiveCases(String roomId, long layoutVersion, String posId);

    /**
     * 统计指定工单当前活动故障项数量。
     *
     * @param ticketNo 工单号
     * @return 处理结果或查询结果
     */
    int countActiveCasesForTicket(String ticketNo);

    /**
     * 原子递增并返回指定教室/布局的限制快照水位。
     *
     * @param roomId 教室标识
     * @param layoutVersion 布局版本号
     * @param now 当前时刻（UTC）
     * @return 处理结果或查询结果
     */
    long nextSnapshotVersion(String roomId, long layoutVersion, Instant now);

    /**
     * 查询指定教室/布局的限制快照水位与生效限制项。
     *
     * @param roomId 教室标识
     * @param layoutVersion 布局版本号
     * @return 处理结果或查询结果
     */
    Optional<RestrictionSnapshotData> findRestrictionSnapshot(String roomId, long layoutVersion);

    /**
     * 写入事务性发件箱事件记录。
     *
     * @param eventId 健康事件标识
     * @param eventType 事件类型
     * @param aggregateKey 事件聚合键
     * @param aggregateVersion 事件聚合版本
     * @param topic Kafka topic
     * @param payload 事件载荷 JSON
     * @param createdAt 创建时间
     * @param traceId X-Trace-Id 链路追踪标识
     */
    void insertOutbox(
            String eventId,
            String eventType,
            String aggregateKey,
            long aggregateVersion,
            String topic,
            String payload,
            Instant createdAt,
            String traceId
    );

    /**
     * 判断工单是否存在指定新布局版本的映射记录。
     *
     * @param ticketNo 工单号
     * @param newLayoutVersion 映射后的新布局版本
     * @return 处理结果或查询结果
     */
    boolean mappingExists(String ticketNo, long newLayoutVersion);

    /**
     * 写入工单布局映射记录。
     *
     * @param ticketNo 工单号
     * @param roomId 教室标识
     * @param oldLayoutVersion 入参 {@code oldLayoutVersion}
     * @param oldPosId 入参 {@code oldPosId}
     * @param newLayoutVersion 映射后的新布局版本
     * @param newPosId 映射后的新位置标识
     * @param mappingStatus 入参 {@code mappingStatus}
     * @param mappingBasis 入参 {@code mappingBasis}
     * @param reviewerId 入参 {@code reviewerId}
     * @param createdAt 创建时间
     * @param reviewedAt 入参 {@code reviewedAt}
     */
    void insertMapping(
            String ticketNo,
            String roomId,
            long oldLayoutVersion,
            String oldPosId,
            long newLayoutVersion,
            String newPosId,
            String mappingStatus,
            String mappingBasis,
            String reviewerId,
            Instant createdAt,
            Instant reviewedAt
    );

    /**
     * 按工单号查询公告错误移交记录。
     *
     * @param ticketNo 工单号
     * @return 处理结果或查询结果
     */
    Optional<TicketTransferRow> findTransfer(String ticketNo);

    /**
     * 按工单号加锁查询移交记录。
     *
     * @param ticketNo 工单号
     * @return 处理结果或查询结果
     */
    Optional<TicketTransferRow> findTransferForUpdate(String ticketNo);

    /**
     * 写入公告错误移交记录。
     *
     * @param row 领域/持久化记录
     */
    void insertTransfer(TicketTransferRow row);

    /**
     * 按期望版本乐观更新移交记录。
     *
     * @param row 领域/持久化记录
     * @param expectedVersion 期望的乐观锁版本
     * @return 处理结果或查询结果
     */
    boolean updateTransfer(TicketTransferRow row, long expectedVersion);

    /**
     * 以移交与工单期望版本 CAS 完成移交回执。
     *
     * @param transferId 移交记录编号
     * @param receiverId 移交回执接收人用户标识
     * @param receivedAt 回执接收时间
     * @param conclusion 处置结论
     * @param newNoticeVersion 更正后的新公告版本号
     * @param completedAt 移交完成时间
     * @param expectedTransferVersion 期望的移交记录版本
     * @param expectedTicketVersion 期望的工单版本
     * @return 处理结果或查询结果
     */
    boolean completeTransfer(
            Long transferId,
            String receiverId,
            Instant receivedAt,
            String conclusion,
            String newNoticeVersion,
            Instant completedAt,
            long expectedTransferVersion,
            long expectedTicketVersion
    );
}
