package cn.edu.cumt.campus.governance.application;

import cn.edu.cumt.campus.governance.domain.AdminTicket;
import cn.edu.cumt.campus.governance.domain.AdminTicketPage;
import cn.edu.cumt.campus.governance.domain.AdminTicketSummary;
import cn.edu.cumt.campus.governance.domain.ApiException;
import cn.edu.cumt.campus.governance.domain.ErrorCode;
import cn.edu.cumt.campus.governance.domain.ProblemType;
import cn.edu.cumt.campus.governance.domain.RestrictionCaseRow;
import cn.edu.cumt.campus.governance.domain.RestrictionRow;
import cn.edu.cumt.campus.governance.domain.StoredIdempotency;
import cn.edu.cumt.campus.governance.domain.StudentPrincipal;
import cn.edu.cumt.campus.governance.domain.TicketDetailView;
import cn.edu.cumt.campus.governance.domain.TicketTransferRow;
import cn.edu.cumt.campus.governance.domain.TicketTransitionResult;
import cn.edu.cumt.campus.governance.domain.VerifyTransitionResult;
import cn.edu.cumt.campus.governance.domain.port.StudentAuthenticator;
import cn.edu.cumt.campus.governance.domain.port.TicketWorkflowRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

@Service
public class TicketWorkflowService {

    private static final Logger log = LoggerFactory.getLogger(TicketWorkflowService.class);
    private static final String ADMIN_ROLE = "GOVERNANCE_ADMIN";
    private static final Set<String> TICKET_STATUSES = Set.of(
            "PENDING", "PROCESSING", "MANUAL_REVIEW", "REPAIRED", "CLOSED");
    private static final int MAX_PAGE_SIZE = 100;

    private final StudentAuthenticator authenticator;
    private final TicketWorkflowRepository repository;
    private final TransactionTemplate transactionTemplate;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    public TicketWorkflowService(
            StudentAuthenticator authenticator,
            TicketWorkflowRepository repository,
            TransactionTemplate transactionTemplate,
            ObjectMapper objectMapper,
            Clock clock
    ) {
        this.authenticator = authenticator;
        this.repository = repository;
        this.transactionTemplate = transactionTemplate;
        this.objectMapper = objectMapper;
        this.clock = clock;
    }

    public AdminTicketPage listTickets(
            String authorization,
            Integer page,
            Integer pageSize,
            String roomId,
            String status,
            String type,
            String traceId
    ) {
        requireAdmin(authorization);
        int normalizedPage = page == null ? 1 : page;
        int normalizedPageSize = pageSize == null ? 20 : pageSize;
        if (normalizedPage < 1 || normalizedPageSize < 1 || normalizedPageSize > MAX_PAGE_SIZE) {
            throw new ApiException(ErrorCode.BAD_REQUEST);
        }
        if (status != null && !TICKET_STATUSES.contains(status)) {
            throw new ApiException(ErrorCode.BAD_REQUEST);
        }
        if (type != null && ProblemType.fromApi(type).isEmpty()) {
            throw new ApiException(ErrorCode.BAD_REQUEST);
        }
        String roomFilter = roomId == null || roomId.isBlank() ? null : requireText(roomId, 64);
        AdminTicketPage result = repository.searchTickets(
                roomFilter, status, type, normalizedPage, normalizedPageSize);
        log.info("event=ticket_list route=/api/v1/governance/tickets traceId={} status=200 code=0 outcome=SUCCESS",
                traceId);
        return result;
    }

    public TicketDetailView getTicket(String authorization, String ticketNo, String traceId) {
        requireAdmin(authorization);
        requireText(ticketNo, 64);
        AdminTicket ticket = requireTicket(ticketNo);
        return new TicketDetailView(
                AdminTicketSummary.from(ticket),
                repository.findAudits(ticketNo),
                repository.findEvidence(ticketNo));
    }

    public TicketTransitionResult accept(
            String authorization,
            String idempotencyKey,
            String ticketNo,
            Long version,
            String traceId
    ) {
        StudentPrincipal admin = requireAdmin(authorization);
        validateIdempotencyKey(idempotencyKey);
        requireText(ticketNo, 64);
        long expectedVersion = requireVersion(version);
        String operation = "POST:tickets:accept";
        String requestHash = hashRequest(
                "accept", "ticketNo", ticketNo, "version", expectedVersion);
        Optional<StoredIdempotency> existing = repository.findIdempotency(
                admin.userId(), operation, idempotencyKey);
        if (existing.isPresent()) {
            return replay(existing.get(), requestHash);
        }
        try {
            TicketTransitionResult result = transactionTemplate.execute(status -> {
                AdminTicket ticket = requireTicket(ticketNo);
                if (!"PENDING".equals(ticket.status()) || ticket.version() != expectedVersion) {
                    throw new ApiException(ErrorCode.CONFLICT);
                }
                Instant now = now();
                AdminTicket updated = ticket.accepted(admin.userId(), now);
                if (!repository.updateTicket(updated, expectedVersion)) {
                    throw new ApiException(ErrorCode.CONFLICT);
                }
                repository.insertAudit(ticketNo, admin.userId(), "ACCEPT", "PENDING", "PROCESSING",
                        jsonMap("status", "PENDING"),
                        jsonMap("status", "PROCESSING", "handlerId", admin.userId()),
                        "受理工单", now, traceId);
                TicketTransitionResult transition = new TicketTransitionResult(
                        ticketNo, updated.status(), updated.version());
                repository.insertIdempotency(
                        admin.userId(), operation, idempotencyKey, requestHash,
                        serializeResult(transition), now);
                return transition;
            });
            logSuccess("ticket_accept", "/api/v1/governance/tickets/{ticketNo}/accept", traceId);
            return result;
        } catch (DuplicateKeyException duplicate) {
            return replayDuplicate(admin.userId(), operation, idempotencyKey, requestHash);
        }
    }

    public VerifyTransitionResult verify(
            String authorization,
            String idempotencyKey,
            String ticketNo,
            Long version,
            Boolean affectsUse,
            String conclusion,
            String evidence,
            String traceId
    ) {
        StudentPrincipal admin = requireAdmin(authorization);
        validateIdempotencyKey(idempotencyKey);
        requireText(ticketNo, 64);
        long expectedVersion = requireVersion(version);
        if (affectsUse == null) {
            throw new ApiException(ErrorCode.BAD_REQUEST);
        }
        requireText(conclusion, Integer.MAX_VALUE);
        requireText(evidence, Integer.MAX_VALUE);
        String operation = "POST:tickets:verify";
        String requestHash = hashRequest(
                "verify", "ticketNo", ticketNo, "version", expectedVersion,
                "affectsUse", affectsUse, "conclusion", conclusion, "evidence", evidence);
        Optional<StoredIdempotency> existing = repository.findIdempotency(
                admin.userId(), operation, idempotencyKey);
        if (existing.isPresent()) {
            return replayVerify(existing.get(), requestHash);
        }
        try {
            VerifyTransitionResult result = transactionTemplate.execute(status -> {
                AdminTicket ticket = requireTicket(ticketNo);
                requireWorkflowState(ticket, expectedVersion);
                if (ticket.verifiedAt() != null || ticket.affectsUse() != null) {
                    throw new ApiException(ErrorCode.CONFLICT);
                }
                Instant now = now();
                AdminTicket updated = ticket.verified(affectsUse, conclusion, now);
                if (!repository.updateTicket(updated, ticket.version())) {
                    throw new ApiException(ErrorCode.CONFLICT);
                }
                String conditionId = null;
                if (affectsUse) {
                    conditionId = applyVerificationRestriction(ticket, admin.userId(), now, traceId);
                }
                repository.insertEvidence(ticketNo, "VERIFY", evidence, admin.userId(), now);
                Map<String, Object> afterSnapshot = new LinkedHashMap<>();
                afterSnapshot.put("status", updated.status());
                afterSnapshot.put("affectsUse", affectsUse);
                afterSnapshot.put("conditionId", conditionId);
                repository.insertAudit(ticketNo, admin.userId(), "VERIFY", ticket.status(), updated.status(),
                        jsonMap("status", ticket.status()),
                        toJson(afterSnapshot),
                        conclusion, now, traceId);
                VerifyTransitionResult transition = new VerifyTransitionResult(
                        ticketNo, updated.status(), updated.version(), conditionId);
                repository.insertIdempotency(
                        admin.userId(), operation, idempotencyKey, requestHash,
                        serializeResult(transition), now);
                return transition;
            });
            logSuccess("ticket_verify", "/api/v1/governance/tickets/{ticketNo}/verify", traceId);
            return result;
        } catch (DuplicateKeyException duplicate) {
            return replayVerifyDuplicate(admin.userId(), operation, idempotencyKey, requestHash);
        }
    }

    public TicketTransitionResult repair(
            String authorization,
            String idempotencyKey,
            String ticketNo,
            Long version,
            String conditionId,
            String evidence,
            String conclusion,
            String traceId
    ) {
        StudentPrincipal admin = requireAdmin(authorization);
        validateIdempotencyKey(idempotencyKey);
        requireText(ticketNo, 64);
        long expectedVersion = requireVersion(version);
        requireText(conditionId, 64);
        requireText(evidence, Integer.MAX_VALUE);
        requireText(conclusion, Integer.MAX_VALUE);
        String operation = "POST:tickets:repair";
        String requestHash = hashRequest(
                "repair", "ticketNo", ticketNo, "version", expectedVersion,
                "conditionId", conditionId, "evidence", evidence, "conclusion", conclusion);
        Optional<StoredIdempotency> existing = repository.findIdempotency(
                admin.userId(), operation, idempotencyKey);
        if (existing.isPresent()) {
            return replay(existing.get(), requestHash);
        }
        try {
            TicketTransitionResult result = transactionTemplate.execute(status -> {
                AdminTicket initialTicket = requireTicket(ticketNo);
                requireWorkflowState(initialTicket, expectedVersion);
                RestrictionRow restriction = repository.findRestrictionForUpdate(
                                initialTicket.roomId(), initialTicket.layoutVersion(), initialTicket.posId())
                        .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
                AdminTicket ticket = requireTicket(ticketNo);
                requireWorkflowState(ticket, expectedVersion);
                RestrictionCaseRow condition = repository.findCase(conditionId)
                        .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
                if (!condition.ticketNo().equals(ticketNo)) {
                    throw new ApiException(ErrorCode.NOT_FOUND);
                }
                if (!condition.restricted()) {
                    throw new ApiException(ErrorCode.CONFLICT);
                }
                Instant now = now();
                repository.markCaseRepaired(conditionId, admin.userId(), now);
                int activeCases = repository.countActiveCases(
                        ticket.roomId(), ticket.layoutVersion(), ticket.posId());
                boolean restricted = activeCases > 0;
                String reason = restriction.reason() == null || restriction.reason().isBlank()
                        ? ticket.problemType()
                        : restriction.reason();
                RestrictionRow updatedRestriction = new RestrictionRow(
                        restriction.id(),
                        restriction.roomId(),
                        restriction.layoutVersion(),
                        restriction.posId(),
                        restricted,
                        activeCases,
                        restricted ? reason : null,
                        ticketNo,
                        now,
                        restriction.version() + 1);
                if (!repository.updateRestriction(updatedRestriction, restriction.version())) {
                    throw new ApiException(ErrorCode.CONFLICT);
                }
                long snapshotVersion = repository.nextSnapshotVersion(
                        ticket.roomId(), ticket.layoutVersion(), now);
                Instant verifiedAt = restricted
                        ? (ticket.verifiedAt() == null ? now : ticket.verifiedAt())
                        : null;
                Instant repairedAt = restricted ? null : now;
                insertRestrictionOutbox(ticket, updatedRestriction, restricted, reason,
                        snapshotVersion, verifiedAt, repairedAt, now, traceId);

                AdminTicket updated = ticket.repaired(conclusion, now);
                if (!repository.updateTicket(updated, ticket.version())) {
                    throw new ApiException(ErrorCode.CONFLICT);
                }
                Map<String, Object> afterSnapshot = new LinkedHashMap<>();
                afterSnapshot.put("status", updated.status());
                afterSnapshot.put("conditionId", conditionId);
                afterSnapshot.put("remainingActiveCases", activeCases);
                afterSnapshot.put("restricted", restricted);
                repository.insertAudit(ticketNo, admin.userId(), "REPAIR", ticket.status(), updated.status(),
                        jsonMap("status", ticket.status()),
                        toJson(afterSnapshot),
                        conclusion, now, traceId);
                TicketTransitionResult transition = new TicketTransitionResult(
                        ticketNo, updated.status(), updated.version());
                repository.insertIdempotency(
                        admin.userId(), operation, idempotencyKey, requestHash,
                        serializeResult(transition), now);
                return transition;
            });
            logSuccess("ticket_repair", "/api/v1/governance/tickets/{ticketNo}/repair", traceId);
            return result;
        } catch (DuplicateKeyException duplicate) {
            return replayDuplicate(admin.userId(), operation, idempotencyKey, requestHash);
        }
    }

    public TicketTransitionResult layoutMapping(
            String authorization,
            String idempotencyKey,
            String ticketNo,
            Long version,
            Long newLayoutVersion,
            String newPosId,
            Boolean reliable,
            String evidence,
            String traceId
    ) {
        StudentPrincipal admin = requireAdmin(authorization);
        validateIdempotencyKey(idempotencyKey);
        requireText(ticketNo, 64);
        long expectedVersion = requireVersion(version);
        if (newLayoutVersion == null || newLayoutVersion < 1) {
            throw new ApiException(ErrorCode.BAD_REQUEST);
        }
        if (reliable == null) {
            throw new ApiException(ErrorCode.BAD_REQUEST);
        }
        requireText(evidence, Integer.MAX_VALUE);
        String normalizedPosId = newPosId == null || newPosId.isBlank() ? null : newPosId;
        if (normalizedPosId != null && normalizedPosId.length() > 64) {
            throw new ApiException(ErrorCode.BAD_REQUEST);
        }
        if (reliable && normalizedPosId == null) {
            throw new ApiException(ErrorCode.BAD_REQUEST);
        }
        String operation = "POST:tickets:layout-mapping";
        String requestHash = hashRequest(
                "layout-mapping", "ticketNo", ticketNo, "version", expectedVersion,
                "newLayoutVersion", newLayoutVersion, "newPosId", normalizedPosId,
                "reliable", reliable, "evidence", evidence);
        Optional<StoredIdempotency> existing = repository.findIdempotency(
                admin.userId(), operation, idempotencyKey);
        if (existing.isPresent()) {
            return replay(existing.get(), requestHash);
        }
        try {
            TicketTransitionResult result = transactionTemplate.execute(status -> {
                AdminTicket ticket = requireTicket(ticketNo);
                if (ticket.version() != expectedVersion) {
                    throw new ApiException(ErrorCode.CONFLICT);
                }
                if (newLayoutVersion <= ticket.layoutVersion()) {
                    throw new ApiException(ErrorCode.BAD_REQUEST);
                }
                if (repository.mappingExists(ticketNo, newLayoutVersion)) {
                    throw new ApiException(ErrorCode.CONFLICT);
                }
                Instant now = now();
                String mappingStatus = reliable ? "CONFIRMED" : "PENDING";
                String newTicketStatus = reliable ? ticket.status() : "MANUAL_REVIEW";
                String reviewerId = reliable ? admin.userId() : null;
                Instant reviewedAt = reliable ? now : null;
                repository.insertMapping(
                        ticketNo,
                        ticket.roomId(),
                        ticket.layoutVersion(),
                        ticket.posId(),
                        newLayoutVersion,
                        normalizedPosId,
                        mappingStatus,
                        evidence,
                        reviewerId,
                        now,
                        reviewedAt);
                AdminTicket updated = ticket.mappedToStatus(newTicketStatus, now);
                if (!repository.updateTicket(updated, expectedVersion)) {
                    throw new ApiException(ErrorCode.CONFLICT);
                }
                Map<String, Object> afterSnapshot = new LinkedHashMap<>();
                afterSnapshot.put("status", newTicketStatus);
                afterSnapshot.put("oldLayoutVersion", ticket.layoutVersion());
                afterSnapshot.put("oldPosId", ticket.posId());
                afterSnapshot.put("newLayoutVersion", newLayoutVersion);
                afterSnapshot.put("newPosId", normalizedPosId);
                afterSnapshot.put("reliable", reliable);
                afterSnapshot.put("mappingStatus", mappingStatus);
                repository.insertAudit(ticketNo, admin.userId(), "LAYOUT_MAPPING",
                        ticket.status(), newTicketStatus,
                        jsonMap("status", ticket.status()),
                        toJson(afterSnapshot),
                        evidence, now, traceId);
                TicketTransitionResult transition = new TicketTransitionResult(
                        ticketNo, updated.status(), updated.version());
                repository.insertIdempotency(
                        admin.userId(), operation, idempotencyKey, requestHash,
                        serializeResult(transition), now);
                return transition;
            });
            logSuccess("ticket_layout_mapping", "/api/v1/governance/tickets/{ticketNo}/layout-mapping", traceId);
            return result;
        } catch (DuplicateKeyException duplicate) {
            return replayDuplicate(admin.userId(), operation, idempotencyKey, requestHash);
        }
    }

    public TicketTransitionResult close(
            String authorization,
            String idempotencyKey,
            String ticketNo,
            Long version,
            String conclusion,
            String closeReason,
            String traceId
    ) {
        StudentPrincipal admin = requireAdmin(authorization);
        validateIdempotencyKey(idempotencyKey);
        requireText(ticketNo, 64);
        long expectedVersion = requireVersion(version);
        requireText(conclusion, Integer.MAX_VALUE);
        requireText(closeReason, Integer.MAX_VALUE);
        String operation = "POST:tickets:close";
        String requestHash = hashRequest(
                "close", "ticketNo", ticketNo, "version", expectedVersion,
                "conclusion", conclusion, "closeReason", closeReason);
        Optional<StoredIdempotency> existing = repository.findIdempotency(
                admin.userId(), operation, idempotencyKey);
        if (existing.isPresent()) {
            return replay(existing.get(), requestHash);
        }
        try {
            TicketTransitionResult result = transactionTemplate.execute(status -> {
                AdminTicket ticket = requireTicketForUpdate(ticketNo);
                if (ticket.version() != expectedVersion || "CLOSED".equals(ticket.status())) {
                    throw new ApiException(ErrorCode.CONFLICT);
                }
                if (repository.countActiveCasesForTicket(ticketNo) > 0) {
                    throw new ApiException(ErrorCode.CONFLICT);
                }
                Instant now = now();
                String handlerId = ticket.handlerId() == null ? admin.userId() : ticket.handlerId();
                AdminTicket updated = ticket.closed(conclusion, closeReason, handlerId, now);
                if (!repository.updateTicket(updated, ticket.version())) {
                    throw new ApiException(ErrorCode.CONFLICT);
                }
                Map<String, Object> afterSnapshot = new LinkedHashMap<>();
                afterSnapshot.put("status", updated.status());
                afterSnapshot.put("closeReason", closeReason);
                repository.insertAudit(ticketNo, admin.userId(), "CLOSE", ticket.status(), updated.status(),
                        jsonMap("status", ticket.status()),
                        toJson(afterSnapshot),
                        conclusion, now, traceId);
                TicketTransitionResult transition = new TicketTransitionResult(
                        ticketNo, updated.status(), updated.version());
                repository.insertIdempotency(
                        admin.userId(), operation, idempotencyKey, requestHash,
                        serializeResult(transition), now);
                return transition;
            });
            logSuccess("ticket_close", "/api/v1/governance/tickets/{ticketNo}/close", traceId);
            return result;
        } catch (DuplicateKeyException duplicate) {
            return replayDuplicate(admin.userId(), operation, idempotencyKey, requestHash);
        }
    }

    public TicketTransitionResult handover(
            String authorization,
            String idempotencyKey,
            String ticketNo,
            Long version,
            String noticeVersion,
            String dateText,
            String slot,
            String evidence,
            String traceId
    ) {
        StudentPrincipal admin = requireAdmin(authorization);
        validateIdempotencyKey(idempotencyKey);
        requireText(ticketNo, 64);
        long expectedVersion = requireVersion(version);
        requireText(noticeVersion, 36);
        LocalDate targetDate = parseDate(dateText);
        requireText(slot, 16);
        requireText(evidence, Integer.MAX_VALUE);
        String operation = "POST:tickets:handover";
        String requestHash = hashRequest(
                "handover", "ticketNo", ticketNo, "version", expectedVersion,
                "noticeVersion", noticeVersion, "date", targetDate.toString(),
                "slot", slot, "evidence", evidence);
        Optional<StoredIdempotency> existing = repository.findIdempotency(
                admin.userId(), operation, idempotencyKey);
        if (existing.isPresent()) {
            return replay(existing.get(), requestHash);
        }
        try {
            TicketTransitionResult result = transactionTemplate.execute(status -> {
                AdminTicket ticket = requireTicketForUpdate(ticketNo);
                if (ticket.version() != expectedVersion) {
                    throw new ApiException(ErrorCode.CONFLICT);
                }
                if (!"PROCESSING".equals(ticket.status()) && !"MANUAL_REVIEW".equals(ticket.status())) {
                    throw new ApiException(ErrorCode.CONFLICT);
                }
                Instant now = now();
                TicketTransferRow current = repository.findTransferForUpdate(ticketNo).orElse(null);
                if (current == null) {
                    repository.insertTransfer(new TicketTransferRow(
                            null,
                            ticketNo,
                            ticket.roomId(),
                            targetDate,
                            slot,
                            noticeVersion,
                            evidence,
                            admin.userId(),
                            null,
                            "PENDING",
                            now,
                            null,
                            null,
                            null,
                            null,
                            1,
                            expectedVersion));
                } else {
                    if (!"PENDING".equals(current.transferStatus())) {
                        throw new ApiException(ErrorCode.CONFLICT);
                    }
                    TicketTransferRow updatedTransfer = new TicketTransferRow(
                            current.transferId(),
                            ticketNo,
                            ticket.roomId(),
                            targetDate,
                            slot,
                            noticeVersion,
                            evidence,
                            admin.userId(),
                            null,
                            "PENDING",
                            now,
                            null,
                            null,
                            null,
                            null,
                            current.version() + 1,
                            expectedVersion);
                    if (!repository.updateTransfer(updatedTransfer, current.version())) {
                        throw new ApiException(ErrorCode.CONFLICT);
                    }
                }
                Map<String, Object> afterSnapshot = new LinkedHashMap<>();
                afterSnapshot.put("status", ticket.status());
                afterSnapshot.put("noticeVersion", noticeVersion);
                afterSnapshot.put("date", targetDate.toString());
                afterSnapshot.put("slot", slot);
                afterSnapshot.put("transferStatus", "PENDING");
                repository.insertAudit(ticketNo, admin.userId(), "HANDOVER",
                        ticket.status(), ticket.status(),
                        jsonMap("status", ticket.status()),
                        toJson(afterSnapshot),
                        evidence, now, traceId);
                TicketTransitionResult transition = new TicketTransitionResult(
                        ticketNo, ticket.status(), ticket.version());
                repository.insertIdempotency(
                        admin.userId(), operation, idempotencyKey, requestHash,
                        serializeResult(transition), now);
                return transition;
            });
            logSuccess("ticket_handover", "/api/v1/governance/tickets/{ticketNo}/handover", traceId);
            return result;
        } catch (DuplicateKeyException duplicate) {
            return replayDuplicate(admin.userId(), operation, idempotencyKey, requestHash);
        }
    }

    public TicketTransitionResult handoverReceipt(
            String authorization,
            String idempotencyKey,
            String ticketNo,
            Long version,
            String receiverId,
            String receivedAtText,
            String conclusion,
            String newNoticeVersion,
            String traceId
    ) {
        StudentPrincipal principal = requireServiceA(authorization);
        validateIdempotencyKey(idempotencyKey);
        requireText(ticketNo, 64);
        long expectedVersion = requireVersion(version);
        requireText(receiverId, 64);
        Instant receivedAt = parseInstant(receivedAtText);
        requireText(conclusion, Integer.MAX_VALUE);
        String normalizedNewNoticeVersion = newNoticeVersion == null ? null : requireText(newNoticeVersion, 36);
        String operation = "POST:tickets:handover-receipt";
        String requestHash = hashRequest(
                "handover-receipt", "ticketNo", ticketNo, "version", expectedVersion,
                "receiverId", receiverId, "receivedAt", DateTimeFormatter.ISO_INSTANT.format(receivedAt),
                "conclusion", conclusion, "newNoticeVersion", normalizedNewNoticeVersion);
        Optional<StoredIdempotency> existing = repository.findIdempotency(
                principal.userId(), operation, idempotencyKey);
        if (existing.isPresent()) {
            return replay(existing.get(), requestHash);
        }
        try {
            TicketTransitionResult result = transactionTemplate.execute(status -> {
                AdminTicket ticket = requireTicketForUpdate(ticketNo);
                TicketTransferRow transfer = repository.findTransferForUpdate(ticketNo)
                        .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
                if (!"PENDING".equals(transfer.transferStatus())) {
                    throw new ApiException(ErrorCode.CONFLICT);
                }
                if (ticket.version() != expectedVersion
                        || transfer.expectedTicketVersion() != expectedVersion) {
                    throw new ApiException(ErrorCode.CONFLICT);
                }
                Instant now = now();
                if (!repository.completeTransfer(
                        transfer.transferId(),
                        receiverId,
                        receivedAt,
                        conclusion,
                        normalizedNewNoticeVersion,
                        now,
                        transfer.version(),
                        expectedVersion)) {
                    throw new ApiException(ErrorCode.CONFLICT);
                }
                Map<String, Object> beforeSnapshot = new LinkedHashMap<>();
                beforeSnapshot.put("status", ticket.status());
                beforeSnapshot.put("transferStatus", "PENDING");
                Map<String, Object> afterSnapshot = new LinkedHashMap<>();
                afterSnapshot.put("status", ticket.status());
                afterSnapshot.put("transferStatus", "COMPLETED");
                afterSnapshot.put("receiverId", receiverId);
                afterSnapshot.put("receivedAt", DateTimeFormatter.ISO_INSTANT.format(receivedAt));
                afterSnapshot.put("newNoticeVersion", normalizedNewNoticeVersion);
                repository.insertAudit(ticketNo, receiverId, "HANDOVER_RECEIPT",
                        ticket.status(), ticket.status(),
                        toJson(beforeSnapshot),
                        toJson(afterSnapshot),
                        conclusion, now, traceId);
                TicketTransitionResult transition = new TicketTransitionResult(
                        ticketNo, ticket.status(), ticket.version());
                repository.insertIdempotency(
                        principal.userId(), operation, idempotencyKey, requestHash,
                        serializeResult(transition), now);
                return transition;
            });
            logSuccess("ticket_handover_receipt", "/api/v1/governance/tickets/{ticketNo}/handover-receipt", traceId);
            return result;
        } catch (DuplicateKeyException duplicate) {
            return replayDuplicate(principal.userId(), operation, idempotencyKey, requestHash);
        }
    }

    private String applyVerificationRestriction(AdminTicket ticket, String adminId, Instant now, String traceId) {
        String reason = ticket.problemType();
        RestrictionRow restriction = repository.incrementRestrictionForVerify(
                ticket.roomId(), ticket.layoutVersion(), ticket.posId(), reason, ticket.ticketNo(), now);
        String conditionId = UUID.randomUUID().toString();
        repository.insertCase(new RestrictionCaseRow(
                conditionId,
                ticket.ticketNo(),
                ticket.roomId(),
                ticket.layoutVersion(),
                ticket.posId(),
                ticket.problemType(),
                reason,
                true,
                adminId,
                now,
                null,
                null,
                1));
        long snapshotVersion = repository.nextSnapshotVersion(
                ticket.roomId(), ticket.layoutVersion(), now);
        insertRestrictionOutbox(
                ticket, restriction, true, reason, snapshotVersion, now, null, now, traceId);
        return conditionId;
    }

    private void insertRestrictionOutbox(
            AdminTicket ticket,
            RestrictionRow restriction,
            boolean restricted,
            String reason,
            long snapshotVersion,
            Instant verifiedAt,
            Instant repairedAt,
            Instant now,
            String traceId
    ) {
        String eventId = UUID.randomUUID().toString();
        String aggregateKey = ticket.roomId() + ":" + ticket.layoutVersion() + ":" + ticket.posId();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("roomId", ticket.roomId());
        payload.put("posId", ticket.posId());
        payload.put("layoutVersion", ticket.layoutVersion());
        payload.put("restricted", restricted);
        payload.put("reason", reason);
        if (restricted) {
            payload.put("verifiedAt", DateTimeFormatter.ISO_INSTANT.format(verifiedAt));
        } else {
            payload.put("repairedAt", DateTimeFormatter.ISO_INSTANT.format(repairedAt));
        }
        payload.put("ticketNo", ticket.ticketNo());
        payload.put("snapshotVersion", snapshotVersion);

        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("eventId", eventId);
        envelope.put("eventType", "restriction.changed");
        envelope.put("schemaVersion", 1);
        envelope.put("sourceModule", "E");
        envelope.put("aggregateKey", aggregateKey);
        envelope.put("aggregateVersion", restriction.version());
        envelope.put("occurredAt", DateTimeFormatter.ISO_INSTANT.format(now));
        envelope.put("traceId", traceId);
        envelope.put("payload", payload);
        repository.insertOutbox(
                eventId,
                "restriction.changed",
                aggregateKey,
                restriction.version(),
                "campus.restriction.changed.v1",
                toJson(envelope),
                now,
                traceId);
    }

    private StudentPrincipal requireAdmin(String authorization) {
        StudentPrincipal principal = authenticator.authenticate(authorization);
        if (!ADMIN_ROLE.equals(principal.role())) {
            throw new ApiException(ErrorCode.FORBIDDEN);
        }
        return principal;
    }

    private StudentPrincipal requireServiceA(String authorization) {
        StudentPrincipal principal = authenticator.authenticate(authorization);
        if (!"SERVICE_A".equals(principal.role())) {
            throw new ApiException(ErrorCode.FORBIDDEN);
        }
        return principal;
    }

    private LocalDate parseDate(String value) {
        if (value == null || value.isBlank()) {
            throw new ApiException(ErrorCode.BAD_REQUEST);
        }
        try {
            return LocalDate.parse(value);
        } catch (DateTimeParseException e) {
            throw new ApiException(ErrorCode.BAD_REQUEST);
        }
    }

    private Instant parseInstant(String value) {
        if (value == null || value.isBlank()) {
            throw new ApiException(ErrorCode.BAD_REQUEST);
        }
        try {
            return OffsetDateTime.parse(value).toInstant();
        } catch (DateTimeParseException e) {
            throw new ApiException(ErrorCode.BAD_REQUEST);
        }
    }

    private void requireWorkflowState(AdminTicket ticket, long expectedVersion) {
        if (ticket.version() != expectedVersion) {
            throw new ApiException(ErrorCode.CONFLICT);
        }
        if (!"PROCESSING".equals(ticket.status()) && !"MANUAL_REVIEW".equals(ticket.status())) {
            throw new ApiException(ErrorCode.CONFLICT);
        }
    }

    private AdminTicket requireTicket(String ticketNo) {
        return repository.findTicket(ticketNo)
                .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
    }

    private AdminTicket requireTicketForUpdate(String ticketNo) {
        return repository.findTicketForUpdate(ticketNo)
                .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
    }

    private void validateIdempotencyKey(String idempotencyKey) {
        if (idempotencyKey == null || idempotencyKey.isEmpty() || idempotencyKey.length() > 128) {
            throw new ApiException(ErrorCode.BAD_REQUEST);
        }
    }

    private long requireVersion(Long version) {
        if (version == null || version < 1) {
            throw new ApiException(ErrorCode.BAD_REQUEST);
        }
        return version;
    }

    private String requireText(String value, int maxLength) {
        if (value == null || value.isBlank() || value.length() > maxLength) {
            throw new ApiException(ErrorCode.BAD_REQUEST);
        }
        return value;
    }

    private String hashRequest(String action, Object... pairs) {
        Map<String, Object> canonical = new LinkedHashMap<>();
        canonical.put("action", action);
        for (int i = 0; i < pairs.length; i += 2) {
            canonical.put((String) pairs[i], pairs[i + 1]);
        }
        try {
            byte[] payload = objectMapper.writeValueAsString(canonical).getBytes(StandardCharsets.UTF_8);
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(payload);
            return HexFormat.of().formatHex(digest);
        } catch (Exception e) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR);
        }
    }

    private String serializeResult(Object result) {
        try {
            return objectMapper.writeValueAsString(result);
        } catch (Exception e) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR);
        }
    }

    private TicketTransitionResult replay(StoredIdempotency stored, String requestHash) {
        if (!stored.requestHash().equals(requestHash)) {
            throw new ApiException(ErrorCode.CONFLICT);
        }
        if (stored.responseJson() == null) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR);
        }
        try {
            JsonNode root = objectMapper.readTree(stored.responseJson());
            if (root == null || !root.isObject()
                    || !root.hasNonNull("ticketNo") || !root.get("ticketNo").isTextual()
                    || !root.hasNonNull("status") || !root.get("status").isTextual()
                    || !root.hasNonNull("version") || !root.get("version").isIntegralNumber()) {
                throw new ApiException(ErrorCode.INTERNAL_ERROR);
            }
            return new TicketTransitionResult(
                    root.get("ticketNo").asText(),
                    root.get("status").asText(),
                    root.get("version").asLong());
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR);
        }
    }

    private TicketTransitionResult replayDuplicate(
            String callerId,
            String operation,
            String idempotencyKey,
            String requestHash
    ) {
        StoredIdempotency stored = repository.findIdempotency(callerId, operation, idempotencyKey)
                .orElseThrow(() -> new ApiException(ErrorCode.INTERNAL_ERROR));
        return replay(stored, requestHash);
    }

    private VerifyTransitionResult replayVerify(StoredIdempotency stored, String requestHash) {
        if (!stored.requestHash().equals(requestHash)) {
            throw new ApiException(ErrorCode.CONFLICT);
        }
        if (stored.responseJson() == null) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR);
        }
        try {
            JsonNode root = objectMapper.readTree(stored.responseJson());
            if (root == null || !root.isObject()
                    || !root.hasNonNull("ticketNo") || !root.get("ticketNo").isTextual()
                    || !root.hasNonNull("status") || !root.get("status").isTextual()
                    || !root.hasNonNull("version") || !root.get("version").isIntegralNumber()
                    || !root.has("conditionId")
                    || !(root.get("conditionId").isNull() || root.get("conditionId").isTextual())) {
                throw new ApiException(ErrorCode.INTERNAL_ERROR);
            }
            JsonNode conditionNode = root.get("conditionId");
            String conditionId = conditionNode.isNull() ? null : conditionNode.asText();
            if (conditionId != null && (conditionId.isEmpty() || conditionId.length() > 64)) {
                throw new ApiException(ErrorCode.INTERNAL_ERROR);
            }
            return new VerifyTransitionResult(
                    root.get("ticketNo").asText(),
                    root.get("status").asText(),
                    root.get("version").asLong(),
                    conditionId);
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR);
        }
    }

    private VerifyTransitionResult replayVerifyDuplicate(
            String callerId,
            String operation,
            String idempotencyKey,
            String requestHash
    ) {
        StoredIdempotency stored = repository.findIdempotency(callerId, operation, idempotencyKey)
                .orElseThrow(() -> new ApiException(ErrorCode.INTERNAL_ERROR));
        return replayVerify(stored, requestHash);
    }

    private String jsonMap(Object... pairs) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            map.put((String) pairs[i], pairs[i + 1]);
        }
        return toJson(map);
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception e) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR);
        }
    }

    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MILLIS);
    }

    private void logSuccess(String event, String route, String traceId) {
        log.info("event={} route={} traceId={} status=200 code=0 outcome=SUCCESS", event, route, traceId);
    }
}
