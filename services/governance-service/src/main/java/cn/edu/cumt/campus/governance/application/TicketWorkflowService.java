package cn.edu.cumt.campus.governance.application;

import cn.edu.cumt.campus.governance.domain.AdminTicket;
import cn.edu.cumt.campus.governance.domain.AdminTicketPage;
import cn.edu.cumt.campus.governance.domain.AdminTicketSummary;
import cn.edu.cumt.campus.governance.domain.ApiException;
import cn.edu.cumt.campus.governance.domain.ErrorCode;
import cn.edu.cumt.campus.governance.domain.GovernanceConstants;
import cn.edu.cumt.campus.governance.domain.ProblemType;
import cn.edu.cumt.campus.governance.domain.RestrictionCaseRow;
import cn.edu.cumt.campus.governance.domain.RestrictionRow;
import cn.edu.cumt.campus.governance.domain.StoredIdempotency;
import cn.edu.cumt.campus.governance.domain.StudentPrincipal;
import cn.edu.cumt.campus.governance.domain.TicketDetailView;
import cn.edu.cumt.campus.governance.domain.TicketStatus;
import cn.edu.cumt.campus.governance.domain.TicketTransferRow;
import cn.edu.cumt.campus.governance.domain.TicketTransitionResult;
import cn.edu.cumt.campus.governance.domain.VerifyTransitionResult;
import cn.edu.cumt.campus.governance.domain.port.StudentAuthenticator;
import cn.edu.cumt.campus.governance.domain.port.TicketWorkflowRepository;
import com.fasterxml.jackson.core.JsonProcessingException;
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

import static cn.edu.cumt.campus.governance.domain.GovernanceConstants.MAX_IDEMPOTENCY_KEY_LENGTH;
import static cn.edu.cumt.campus.governance.domain.GovernanceConstants.MAX_IDENTIFIER_LENGTH;
import static cn.edu.cumt.campus.governance.domain.GovernanceConstants.MAX_NOTICE_VERSION_LENGTH;
import static cn.edu.cumt.campus.governance.domain.GovernanceConstants.MAX_PAGE_SIZE;
import static cn.edu.cumt.campus.governance.domain.GovernanceConstants.MAX_SLOT_LENGTH;

/**
 * 管理员工单全生命周期流转用例（受理、核实、修复、布局映射、关闭、移交与回执）。
 */
@Service
public class TicketWorkflowService {

    private static final Logger log = LoggerFactory.getLogger(TicketWorkflowService.class);
    private static final Set<String> TICKET_STATUSES = Set.of(
            TicketStatus.PENDING.name(), TicketStatus.PROCESSING.name(),
            TicketStatus.MANUAL_REVIEW.name(), TicketStatus.REPAIRED.name(),
            TicketStatus.CLOSED.name());
    private static final String OP_ACCEPT = "POST:tickets:accept";
    private static final String OP_VERIFY = "POST:tickets:verify";
    private static final String OP_REPAIR = "POST:tickets:repair";
    private static final String OP_LAYOUT_MAPPING = "POST:tickets:layout-mapping";
    private static final String OP_CLOSE = "POST:tickets:close";
    private static final String OP_HANDOVER = "POST:tickets:handover";
    private static final String OP_HANDOVER_RECEIPT = "POST:tickets:handover-receipt";
    private static final String ACTION_ACCEPT = "ACCEPT";
    private static final String ACTION_VERIFY = "VERIFY";
    private static final String ACTION_REPAIR = "REPAIR";
    private static final String ACTION_LAYOUT_MAPPING = "LAYOUT_MAPPING";
    private static final String ACTION_CLOSE = "CLOSE";
    private static final String ACTION_HANDOVER = "HANDOVER";
    private static final String ACTION_HANDOVER_RECEIPT = "HANDOVER_RECEIPT";
    private static final String MAPPING_STATUS_CONFIRMED = "CONFIRMED";
    private static final String MAPPING_STATUS_PENDING = TicketStatus.PENDING.name();
    private static final String TRANSFER_STATUS_PENDING = TicketStatus.PENDING.name();
    private static final String TRANSFER_STATUS_COMPLETED = "COMPLETED";
    private static final String EVENT_TYPE_RESTRICTION_CHANGED = "restriction.changed";
    private static final String RESTRICTION_CHANGED_TOPIC = "campus.restriction.changed.v1";
    private static final String SOURCE_MODULE_E = "E";
    private static final int EVENT_SCHEMA_VERSION = 1;

    private final StudentAuthenticator authenticator;
    private final TicketWorkflowRepository repository;
    private final TransactionTemplate transactionTemplate;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    /**
     * 创建 {@link TicketWorkflowService} 实例并注入所需依赖。
     *
     * @param authenticator 入参 {@code authenticator}
     * @param repository 入参 {@code repository}
     * @param transactionTemplate 入参 {@code transactionTemplate}
     * @param objectMapper 入参 {@code objectMapper}
     * @param clock 入参 {@code clock}
     */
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

    /**
     * 分页查询管理员工单（E-API-08）。
     *
     * @param authorization Authorization 请求头（Bearer 令牌）
     * @param page 页码（从 1 开始，默认 1）
     * @param pageSize 每页条数（默认 20，最大 100）
     * @param roomId 教室标识
     * @param status 状态过滤条件
     * @param type 问题类型过滤条件
     * @param traceId X-Trace-Id 链路追踪标识
     * @return 处理结果或查询结果
     * @throws ApiException 业务校验、鉴权或状态冲突失败时抛出
     */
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
        return queryTickets(page, pageSize, roomId, status, type, traceId,
                "ticket_list", "/api/v1/governance/tickets");
    }

    /**
     * Agent 只读工单列表工具（E-API-22）：仅 SERVICE_C 与 GOVERNANCE_ADMIN 可调用。
     *
     * @param authorization Authorization 请求头（Bearer 令牌）
     * @param page 页码（从 1 开始，默认 1）
     * @param pageSize 每页条数（默认 20，最大 100）
     * @param roomId 教室标识过滤条件
     * @param status 状态过滤条件
     * @param type 问题类型过滤条件
     * @param traceId X-Trace-Id 链路追踪标识
     * @return 工单分页结果
     * @throws ApiException 业务校验、鉴权或状态冲突失败时抛出
     */
    public AdminTicketPage listTicketsForAgent(
            String authorization,
            Integer page,
            Integer pageSize,
            String roomId,
            String status,
            String type,
            String traceId
    ) {
        requireAgentToolAccess(authorization);
        return queryTickets(page, pageSize, roomId, status, type, traceId,
                "agent_ticket_list", "/api/v1/governance/agent-tools/tickets");
    }

    private AdminTicketPage queryTickets(
            Integer page,
            Integer pageSize,
            String roomId,
            String status,
            String type,
            String traceId,
            String event,
            String route
    ) {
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
        String roomFilter = roomId == null || roomId.isBlank()
                ? null : requireText(roomId, MAX_IDENTIFIER_LENGTH);
        AdminTicketPage result = repository.searchTickets(
                roomFilter, status, type, normalizedPage, normalizedPageSize);
        log.info("event={} route={} traceId={} status=200 code=0 outcome=SUCCESS", event, route, traceId);
        return result;
    }

    /**
     * 查询工单详情、审计明细与核实证据（E-API-09）。
     *
     * @param authorization Authorization 请求头（Bearer 令牌）
     * @param ticketNo 工单号
     * @param traceId X-Trace-Id 链路追踪标识
     * @return 处理结果或查询结果
     */
    public TicketDetailView getTicket(String authorization, String ticketNo, String traceId) {
        requireAdmin(authorization);
        return getTicketInternal(ticketNo);
    }

    /**
     * Agent 只读工单详情工具（E-API-23）：仅 SERVICE_C 与 GOVERNANCE_ADMIN 可调用。
     *
     * @param authorization Authorization 请求头（Bearer 令牌）
     * @param ticketNo 工单号
     * @param traceId X-Trace-Id 链路追踪标识
     * @return 工单详情
     * @throws ApiException 业务校验、鉴权或状态冲突失败时抛出
     */
    public TicketDetailView getTicketForAgent(String authorization, String ticketNo, String traceId) {
        requireAgentToolAccess(authorization);
        return getTicketInternal(ticketNo);
    }

    private TicketDetailView getTicketInternal(String ticketNo) {
        requireText(ticketNo, MAX_IDENTIFIER_LENGTH);
        AdminTicket ticket = requireTicket(ticketNo);
        return new TicketDetailView(
                AdminTicketSummary.from(ticket),
                repository.findAudits(ticketNo),
                repository.findEvidence(ticketNo));
    }

    /**
     * 受理待处理工单（E-API-10/PENDING→PROCESSING），记录审计与幂等。
     *
     * @param authorization Authorization 请求头（Bearer 令牌）
     * @param idempotencyKey Idempotency-Key 幂等键
     * @param ticketNo 工单号
     * @param version 期望的工单乐观锁版本
     * @param traceId X-Trace-Id 链路追踪标识
     * @return 处理结果或查询结果
     * @throws ApiException 业务校验、鉴权或状态冲突失败时抛出
     */
    public TicketTransitionResult accept(
            String authorization,
            String idempotencyKey,
            String ticketNo,
            Long version,
            String traceId
    ) {
        StudentPrincipal admin = requireAdmin(authorization);
        validateIdempotencyKey(idempotencyKey);
        requireText(ticketNo, MAX_IDENTIFIER_LENGTH);
        long expectedVersion = requireVersion(version);
        String operation = OP_ACCEPT;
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
                if (!TicketStatus.PENDING.name().equals(ticket.status()) || ticket.version() != expectedVersion) {
                    throw new ApiException(ErrorCode.CONFLICT);
                }
                Instant now = now();
                AdminTicket updated = ticket.accepted(admin.userId(), now);
                if (!repository.updateTicket(updated, expectedVersion)) {
                    throw new ApiException(ErrorCode.CONFLICT);
                }
                repository.insertAudit(
                        ticketNo, admin.userId(), ACTION_ACCEPT,
                        TicketStatus.PENDING.name(), TicketStatus.PROCESSING.name(),
                        jsonMap("status", TicketStatus.PENDING.name()),
                        jsonMap("status", TicketStatus.PROCESSING.name(), "handlerId", admin.userId()),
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

    /**
     * 核实工单（E-API-11）；影响使用时创建故障项、更新限制并写 restriction.changed 发件箱事件。
     *
     * @param authorization Authorization 请求头（Bearer 令牌）
     * @param idempotencyKey Idempotency-Key 幂等键
     * @param ticketNo 工单号
     * @param version 期望的工单乐观锁版本
     * @param affectsUse 是否影响座位正常使用
     * @param conclusion 处置结论
     * @param evidence 核实/修复证据文本
     * @param traceId X-Trace-Id 链路追踪标识
     * @return 处理结果或查询结果
     * @throws ApiException 业务校验、鉴权或状态冲突失败时抛出
     */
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
        requireText(ticketNo, MAX_IDENTIFIER_LENGTH);
        long expectedVersion = requireVersion(version);
        if (affectsUse == null) {
            throw new ApiException(ErrorCode.BAD_REQUEST);
        }
        requireText(conclusion, Integer.MAX_VALUE);
        requireText(evidence, Integer.MAX_VALUE);
        String operation = OP_VERIFY;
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
                repository.insertEvidence(ticketNo, ACTION_VERIFY, evidence, admin.userId(), now);
                Map<String, Object> afterSnapshot = new LinkedHashMap<>();
                afterSnapshot.put("status", updated.status());
                afterSnapshot.put("affectsUse", affectsUse);
                afterSnapshot.put("conditionId", conditionId);
                repository.insertAudit(ticketNo, admin.userId(), ACTION_VERIFY, ticket.status(), updated.status(),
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

    /**
     * 修复工单指定故障项（E-API-12），活动故障清零时解除限制并写发件箱事件。
     *
     * @param authorization Authorization 请求头（Bearer 令牌）
     * @param idempotencyKey Idempotency-Key 幂等键
     * @param ticketNo 工单号
     * @param version 期望的工单乐观锁版本
     * @param conditionId 故障项编号
     * @param evidence 核实/修复证据文本
     * @param conclusion 处置结论
     * @param traceId X-Trace-Id 链路追踪标识
     * @return 处理结果或查询结果
     * @throws ApiException 业务校验、鉴权或状态冲突失败时抛出
     */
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
        requireText(ticketNo, MAX_IDENTIFIER_LENGTH);
        long expectedVersion = requireVersion(version);
        requireText(conditionId, MAX_IDENTIFIER_LENGTH);
        requireText(evidence, Integer.MAX_VALUE);
        requireText(conclusion, Integer.MAX_VALUE);
        String operation = OP_REPAIR;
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
                repository.insertAudit(ticketNo, admin.userId(), ACTION_REPAIR, ticket.status(), updated.status(),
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

    /**
     * 登记工单布局映射结果（E-API-16），不可靠映射转入人工复核。
     *
     * @param authorization Authorization 请求头（Bearer 令牌）
     * @param idempotencyKey Idempotency-Key 幂等键
     * @param ticketNo 工单号
     * @param version 期望的工单乐观锁版本
     * @param newLayoutVersion 映射后的新布局版本
     * @param newPosId 映射后的新位置标识
     * @param reliable 布局映射是否可靠
     * @param evidence 核实/修复证据文本
     * @param traceId X-Trace-Id 链路追踪标识
     * @return 处理结果或查询结果
     * @throws ApiException 业务校验、鉴权或状态冲突失败时抛出
     */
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
        requireText(ticketNo, MAX_IDENTIFIER_LENGTH);
        long expectedVersion = requireVersion(version);
        if (newLayoutVersion == null || newLayoutVersion < 1) {
            throw new ApiException(ErrorCode.BAD_REQUEST);
        }
        if (reliable == null) {
            throw new ApiException(ErrorCode.BAD_REQUEST);
        }
        requireText(evidence, Integer.MAX_VALUE);
        String normalizedPosId = newPosId == null || newPosId.isBlank() ? null : newPosId;
        if (normalizedPosId != null && normalizedPosId.length() > MAX_IDENTIFIER_LENGTH) {
            throw new ApiException(ErrorCode.BAD_REQUEST);
        }
        if (reliable && normalizedPosId == null) {
            throw new ApiException(ErrorCode.BAD_REQUEST);
        }
        String operation = OP_LAYOUT_MAPPING;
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
                String mappingStatus = reliable ? MAPPING_STATUS_CONFIRMED : MAPPING_STATUS_PENDING;
                String newTicketStatus = reliable ? ticket.status() : TicketStatus.MANUAL_REVIEW.name();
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
                repository.insertAudit(ticketNo, admin.userId(), ACTION_LAYOUT_MAPPING,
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

    /**
     * 关闭工单（E-API-13），要求无活动故障项并记录结论与关闭原因。
     *
     * @param authorization Authorization 请求头（Bearer 令牌）
     * @param idempotencyKey Idempotency-Key 幂等键
     * @param ticketNo 工单号
     * @param version 期望的工单乐观锁版本
     * @param conclusion 处置结论
     * @param closeReason 关闭原因
     * @param traceId X-Trace-Id 链路追踪标识
     * @return 处理结果或查询结果
     * @throws ApiException 业务校验、鉴权或状态冲突失败时抛出
     */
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
        requireText(ticketNo, MAX_IDENTIFIER_LENGTH);
        long expectedVersion = requireVersion(version);
        requireText(conclusion, Integer.MAX_VALUE);
        requireText(closeReason, Integer.MAX_VALUE);
        String operation = OP_CLOSE;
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
                if (ticket.version() != expectedVersion
                        || TicketStatus.CLOSED.name().equals(ticket.status())) {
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
                repository.insertAudit(ticketNo, admin.userId(), ACTION_CLOSE, ticket.status(), updated.status(),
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

    /**
     * 登记公告错误人工移交（E-API-14）。
     *
     * @param authorization Authorization 请求头（Bearer 令牌）
     * @param idempotencyKey Idempotency-Key 幂等键
     * @param ticketNo 工单号
     * @param version 期望的工单乐观锁版本
     * @param noticeVersion 原公告版本号
     * @param dateText 公告日期文本（yyyy-MM-dd，校园当地时区）
     * @param slot 教学时段编码
     * @param evidence 核实/修复证据文本
     * @param traceId X-Trace-Id 链路追踪标识
     * @return 处理结果或查询结果
     * @throws ApiException 业务校验、鉴权或状态冲突失败时抛出
     */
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
        requireText(ticketNo, MAX_IDENTIFIER_LENGTH);
        long expectedVersion = requireVersion(version);
        requireText(noticeVersion, MAX_NOTICE_VERSION_LENGTH);
        LocalDate targetDate = parseDate(dateText);
        requireText(slot, MAX_SLOT_LENGTH);
        requireText(evidence, Integer.MAX_VALUE);
        String operation = OP_HANDOVER;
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
                if (!TicketStatus.PROCESSING.name().equals(ticket.status())
                        && !TicketStatus.MANUAL_REVIEW.name().equals(ticket.status())) {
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
                            TRANSFER_STATUS_PENDING,
                            now,
                            null,
                            null,
                            null,
                            null,
                            1,
                            expectedVersion));
                } else {
                    if (!TRANSFER_STATUS_PENDING.equals(current.transferStatus())) {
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
                            TRANSFER_STATUS_PENDING,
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
                afterSnapshot.put("transferStatus", TRANSFER_STATUS_PENDING);
                repository.insertAudit(ticketNo, admin.userId(), ACTION_HANDOVER,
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

    /**
     * 登记 SERVICE_A 公告错误移交回执（E-API-15），校验移交与工单版本。
     *
     * @param authorization Authorization 请求头（Bearer 令牌）
     * @param idempotencyKey Idempotency-Key 幂等键
     * @param ticketNo 工单号
     * @param version 期望的工单乐观锁版本
     * @param receiverId 移交回执接收人用户标识
     * @param receivedAtText 回执接收时间文本（ISO-8601 带时区）
     * @param conclusion 处置结论
     * @param newNoticeVersion 更正后的新公告版本号
     * @param traceId X-Trace-Id 链路追踪标识
     * @return 处理结果或查询结果
     * @throws ApiException 业务校验、鉴权或状态冲突失败时抛出
     */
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
        requireText(ticketNo, MAX_IDENTIFIER_LENGTH);
        long expectedVersion = requireVersion(version);
        requireText(receiverId, MAX_IDENTIFIER_LENGTH);
        Instant receivedAt = parseInstant(receivedAtText);
        requireText(conclusion, Integer.MAX_VALUE);
        String normalizedNewNoticeVersion = newNoticeVersion == null
                ? null : requireText(newNoticeVersion, MAX_NOTICE_VERSION_LENGTH);
        String operation = OP_HANDOVER_RECEIPT;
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
                if (!TRANSFER_STATUS_PENDING.equals(transfer.transferStatus())) {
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
                beforeSnapshot.put("transferStatus", TRANSFER_STATUS_PENDING);
                Map<String, Object> afterSnapshot = new LinkedHashMap<>();
                afterSnapshot.put("status", ticket.status());
                afterSnapshot.put("transferStatus", TRANSFER_STATUS_COMPLETED);
                afterSnapshot.put("receiverId", receiverId);
                afterSnapshot.put("receivedAt", DateTimeFormatter.ISO_INSTANT.format(receivedAt));
                afterSnapshot.put("newNoticeVersion", normalizedNewNoticeVersion);
                repository.insertAudit(ticketNo, receiverId, ACTION_HANDOVER_RECEIPT,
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
        envelope.put("eventType", EVENT_TYPE_RESTRICTION_CHANGED);
        envelope.put("schemaVersion", EVENT_SCHEMA_VERSION);
        envelope.put("sourceModule", SOURCE_MODULE_E);
        envelope.put("aggregateKey", aggregateKey);
        envelope.put("aggregateVersion", restriction.version());
        envelope.put("occurredAt", DateTimeFormatter.ISO_INSTANT.format(now));
        envelope.put("traceId", traceId);
        envelope.put("payload", payload);
        repository.insertOutbox(
                eventId,
                EVENT_TYPE_RESTRICTION_CHANGED,
                aggregateKey,
                restriction.version(),
                RESTRICTION_CHANGED_TOPIC,
                toJson(envelope),
                now,
                traceId);
    }

    private StudentPrincipal requireAdmin(String authorization) {
        StudentPrincipal principal = authenticator.authenticate(authorization);
        if (!GovernanceConstants.ROLE_GOVERNANCE_ADMIN.equals(principal.role())) {
            throw new ApiException(ErrorCode.FORBIDDEN);
        }
        return principal;
    }

    private StudentPrincipal requireAgentToolAccess(String authorization) {
        StudentPrincipal principal = authenticator.authenticate(authorization);
        String role = principal.role();
        if (!GovernanceConstants.ROLE_GOVERNANCE_ADMIN.equals(role)
                && !GovernanceConstants.ROLE_SERVICE_C.equals(role)) {
            throw new ApiException(ErrorCode.FORBIDDEN);
        }
        return principal;
    }

    private StudentPrincipal requireServiceA(String authorization) {
        StudentPrincipal principal = authenticator.authenticate(authorization);
        if (!GovernanceConstants.ROLE_SERVICE_A.equals(principal.role())) {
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
        if (!TicketStatus.PROCESSING.name().equals(ticket.status())
                        && !TicketStatus.MANUAL_REVIEW.name().equals(ticket.status())) {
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
        if (idempotencyKey == null || idempotencyKey.isEmpty()
                || idempotencyKey.length() > MAX_IDEMPOTENCY_KEY_LENGTH) {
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
            byte[] digest = MessageDigest.getInstance(GovernanceConstants.SHA_256).digest(payload);
            return HexFormat.of().formatHex(digest);
        } catch (JsonProcessingException | NoSuchAlgorithmException e) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR);
        }
    }

    private String serializeResult(Object result) {
        try {
            return objectMapper.writeValueAsString(result);
        } catch (JsonProcessingException e) {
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
        } catch (JsonProcessingException e) {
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
            if (conditionId != null && (conditionId.isEmpty()
                    || conditionId.length() > MAX_IDENTIFIER_LENGTH)) {
                throw new ApiException(ErrorCode.INTERNAL_ERROR);
            }
            return new VerifyTransitionResult(
                    root.get("ticketNo").asText(),
                    root.get("status").asText(),
                    root.get("version").asLong(),
                    conditionId);
        } catch (ApiException e) {
            throw e;
        } catch (JsonProcessingException e) {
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
        } catch (JsonProcessingException e) {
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
