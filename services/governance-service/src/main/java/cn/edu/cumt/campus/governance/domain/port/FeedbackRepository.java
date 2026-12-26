package cn.edu.cumt.campus.governance.domain.port;

import cn.edu.cumt.campus.governance.domain.FeedbackTicket;
import cn.edu.cumt.campus.governance.domain.IdempotencyRecord;
import cn.edu.cumt.campus.governance.domain.MyFeedbackPage;
import cn.edu.cumt.campus.governance.domain.TicketAudit;
import cn.edu.cumt.campus.governance.domain.TicketStatus;

import java.util.Optional;

/**
 * 反馈工单、幂等与审计持久化端口。
 */
public interface FeedbackRepository {

    /**
     * 按调用方、操作与幂等键查询幂等记录。
     *
     * @param callerId 调用方用户标识
     * @param operation 幂等操作标识
     * @param idempotencyKey Idempotency-Key 幂等键
     * @return 处理结果或查询结果
     */
    Optional<IdempotencyRecord> findIdempotency(String callerId, String operation, String idempotencyKey);

    /**
     * 在同一事务内保存幂等记录、工单与创建审计。
     *
     * @param record 幂等记录
     * @param ticket 工单领域记录
     * @param audit 工单审计记录
     */
    void save(IdempotencyRecord record, FeedbackTicket ticket, TicketAudit audit);

    /**
     * 分页查询指定学生的反馈工单列表。
     *
     * @param studentId 入参 {@code studentId}
     * @param status 状态过滤条件
     * @param page 页码（从 1 开始，默认 1）
     * @param pageSize 每页条数（默认 20，最大 100）
     * @return 处理结果或查询结果
     */
    MyFeedbackPage findMine(String studentId, TicketStatus status, int page, int pageSize);
}
