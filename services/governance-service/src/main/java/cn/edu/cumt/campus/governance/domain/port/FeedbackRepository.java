package cn.edu.cumt.campus.governance.domain.port;

import cn.edu.cumt.campus.governance.domain.FeedbackTicket;
import cn.edu.cumt.campus.governance.domain.IdempotencyRecord;
import cn.edu.cumt.campus.governance.domain.MyFeedbackPage;
import cn.edu.cumt.campus.governance.domain.TicketAudit;
import cn.edu.cumt.campus.governance.domain.TicketStatus;

import java.util.Optional;

public interface FeedbackRepository {

    Optional<IdempotencyRecord> findIdempotency(String callerId, String operation, String idempotencyKey);

    void save(IdempotencyRecord record, FeedbackTicket ticket, TicketAudit audit);

    MyFeedbackPage findMine(String studentId, TicketStatus status, int page, int pageSize);
}
