package cn.edu.cumt.campus.governance.domain.port;

import cn.edu.cumt.campus.governance.domain.FeedbackTicket;
import cn.edu.cumt.campus.governance.domain.IdempotencyRecord;
import cn.edu.cumt.campus.governance.domain.TicketAudit;

import java.util.Optional;

public interface FeedbackRepository {

    Optional<IdempotencyRecord> findIdempotency(String callerId, String operation, String idempotencyKey);

    void save(IdempotencyRecord record, FeedbackTicket ticket, TicketAudit audit);
}
