package cn.edu.cumt.campus.governance.domain;

import java.time.Instant;

/**
 * 管理员工单领域记录，封装受理、核实、修复、映射与关闭状态迁移。
 */
public record AdminTicket(
        String ticketNo,
        String studentId,
        String roomId,
        long layoutVersion,
        String posId,
        String problemType,
        String description,
        String status,
        Instant observedAt,
        String source,
        String handlerId,
        Boolean affectsUse,
        String conclusion,
        String closeReason,
        Instant verifiedAt,
        Instant closedAt,
        Instant createdAt,
        Instant updatedAt,
        long version,
        String traceId
) {

    /**
     * 返回已受理（PROCESSING）且版本递增的工单副本。
     *
     * @param newHandlerId 受理/关闭后的处理人标识
     * @param now 当前时刻（UTC）
     * @return 处理结果或查询结果
     */
    public AdminTicket accepted(String newHandlerId, Instant now) {
        return new AdminTicket(ticketNo, studentId, roomId, layoutVersion, posId, problemType, description,
                TicketStatus.PROCESSING.name(), observedAt, source, newHandlerId, affectsUse, conclusion, closeReason,
                verifiedAt, closedAt, createdAt, now, version + 1, traceId);
    }

    /**
     * 返回已核实（记录结论与是否影响使用）且版本递增的工单副本。
     *
     * @param newAffectsUse 入参 {@code newAffectsUse}
     * @param newConclusion 新的处置结论
     * @param now 当前时刻（UTC）
     * @return 处理结果或查询结果
     */
    public AdminTicket verified(boolean newAffectsUse, String newConclusion, Instant now) {
        return new AdminTicket(ticketNo, studentId, roomId, layoutVersion, posId, problemType, description,
                status, observedAt, source, handlerId, newAffectsUse, newConclusion, closeReason,
                now, closedAt, createdAt, now, version + 1, traceId);
    }

    /**
     * 返回已修复（REPAIRED）且版本递增的工单副本。
     *
     * @param newConclusion 新的处置结论
     * @param now 当前时刻（UTC）
     * @return 处理结果或查询结果
     */
    public AdminTicket repaired(String newConclusion, Instant now) {
        return new AdminTicket(ticketNo, studentId, roomId, layoutVersion, posId, problemType, description,
                TicketStatus.REPAIRED.name(), observedAt, source, handlerId, affectsUse, newConclusion, closeReason,
                verifiedAt, closedAt, createdAt, now, version + 1, traceId);
    }

    /**
     * 返回布局映射后状态更新且版本递增的工单副本。
     *
     * @param newStatus 更新后的状态
     * @param now 当前时刻（UTC）
     * @return 处理结果或查询结果
     */
    public AdminTicket mappedToStatus(String newStatus, Instant now) {
        return new AdminTicket(ticketNo, studentId, roomId, layoutVersion, posId, problemType, description,
                newStatus, observedAt, source, handlerId, affectsUse, conclusion, closeReason,
                verifiedAt, closedAt, createdAt, now, version + 1, traceId);
    }

    /**
     * 返回已关闭（CLOSED）、记录结论与关闭原因且版本递增的工单副本。
     *
     * @param newConclusion 新的处置结论
     * @param newCloseReason 新的关闭原因
     * @param newHandlerId 受理/关闭后的处理人标识
     * @param now 当前时刻（UTC）
     * @return 处理结果或查询结果
     */
    public AdminTicket closed(String newConclusion, String newCloseReason, String newHandlerId, Instant now) {
        return new AdminTicket(ticketNo, studentId, roomId, layoutVersion, posId, problemType, description,
                TicketStatus.CLOSED.name(), observedAt, source, newHandlerId, affectsUse, newConclusion, newCloseReason,
                verifiedAt, now, createdAt, now, version + 1, traceId);
    }
}
