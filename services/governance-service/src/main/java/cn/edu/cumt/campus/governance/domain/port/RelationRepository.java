package cn.edu.cumt.campus.governance.domain.port;

import cn.edu.cumt.campus.governance.domain.TicketRelation;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * 工单关联持久化端口。
 */
public interface RelationRepository {

    /**
     * 查询满足同教室、同布局、同位置、同类型且时间窗内的候选工单。
     *
     * @param ticketNo 工单号
     * @param roomId 教室标识
     * @param layoutVersion 布局版本号
     * @param posId 座位内部位置标识（仅内部使用）
     * @param problemType 入参 {@code problemType}
     * @param from 范围起始时间（UTC）
     * @param to 范围结束时间（UTC）
     * @return 处理结果或查询结果
     */
    List<String> findCandidateTicketNos(
            String ticketNo,
            String roomId,
            long layoutVersion,
            String posId,
            String problemType,
            Instant from,
            Instant to
    );

    /**
     * 幂等写入待处置的工单关联记录。
     *
     * @param ticketNo 工单号
     * @param relatedTicketNo 入参 {@code relatedTicketNo}
     * @param relationType 入参 {@code relationType}
     * @param reason 原因说明
     * @param createdAt 创建时间
     */
    void insertPendingIfAbsent(
            String ticketNo,
            String relatedTicketNo,
            String relationType,
            String reason,
            Instant createdAt
    );

    /**
     * 查询指定工单的全部关联记录。
     *
     * @param ticketNo 工单号
     * @return 处理结果或查询结果
     */
    List<TicketRelation> findRelationsForTicket(String ticketNo);

    /**
     * 加锁查询指定关联记录以执行处置。
     *
     * @param relationId 关联记录编号
     * @return 处理结果或查询结果
     */
    Optional<TicketRelation> findRelationForUpdate(long relationId);

    /**
     * 按待处置条件更新关联状态并记录处置人。
     *
     * @param relationId 关联记录编号
     * @param status 状态过滤条件
     * @param operatorId 操作人用户标识
     * @param confirmedAt 入参 {@code confirmedAt}
     * @return 处理结果或查询结果
     */
    boolean decideRelation(long relationId, String status, String operatorId, Instant confirmedAt);
}
