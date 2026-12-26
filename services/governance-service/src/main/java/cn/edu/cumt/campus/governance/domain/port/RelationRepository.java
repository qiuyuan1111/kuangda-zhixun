package cn.edu.cumt.campus.governance.domain.port;

import cn.edu.cumt.campus.governance.domain.TicketRelation;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface RelationRepository {

    List<String> findCandidateTicketNos(
            String ticketNo,
            String roomId,
            long layoutVersion,
            String posId,
            String problemType,
            Instant from,
            Instant to
    );

    void insertPendingIfAbsent(
            String ticketNo,
            String relatedTicketNo,
            String relationType,
            String reason,
            Instant createdAt
    );

    List<TicketRelation> findRelationsForTicket(String ticketNo);

    Optional<TicketRelation> findRelationForUpdate(long relationId);

    boolean decideRelation(long relationId, String status, String operatorId, Instant confirmedAt);
}
