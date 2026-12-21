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

public interface TicketWorkflowRepository {

    Optional<AdminTicket> findTicket(String ticketNo);

    Optional<AdminTicket> findTicketForUpdate(String ticketNo);

    AdminTicketPage searchTickets(String roomId, String status, String type, int page, int pageSize);

    List<TicketAuditItem> findAudits(String ticketNo);

    List<TicketEvidenceItem> findEvidence(String ticketNo);

    boolean updateTicket(AdminTicket updated, long expectedVersion);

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

    void insertEvidence(String ticketNo, String evidenceType, String description, String uploaderId, Instant createdAt);

    Optional<StoredIdempotency> findIdempotency(String callerId, String operation, String idempotencyKey);

    void insertIdempotency(
            String callerId,
            String operation,
            String idempotencyKey,
            String requestHash,
            String responseJson,
            Instant createdAt
    );

    Optional<RestrictionRow> findRestriction(String roomId, long layoutVersion, String posId);

    Optional<RestrictionRow> findRestrictionForUpdate(String roomId, long layoutVersion, String posId);

    RestrictionRow incrementRestrictionForVerify(
            String roomId,
            long layoutVersion,
            String posId,
            String reason,
            String ticketNo,
            Instant now
    );

    boolean updateRestriction(RestrictionRow row, long expectedVersion);

    Optional<RestrictionCaseRow> findCase(String conditionId);

    void insertCase(RestrictionCaseRow row);

    void markCaseRepaired(String conditionId, String repairedBy, Instant repairedAt);

    int countActiveCases(String roomId, long layoutVersion, String posId);

    int countActiveCasesForTicket(String ticketNo);

    long nextSnapshotVersion(String roomId, long layoutVersion, Instant now);

    Optional<RestrictionSnapshotData> findRestrictionSnapshot(String roomId, long layoutVersion);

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

    boolean mappingExists(String ticketNo, long newLayoutVersion);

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

    Optional<TicketTransferRow> findTransfer(String ticketNo);

    Optional<TicketTransferRow> findTransferForUpdate(String ticketNo);

    void insertTransfer(TicketTransferRow row);

    boolean updateTransfer(TicketTransferRow row, long expectedVersion);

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
