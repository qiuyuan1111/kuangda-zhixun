package cn.edu.cumt.campus.governance.application;

import cn.edu.cumt.campus.governance.domain.AdminTicket;
import cn.edu.cumt.campus.governance.domain.ApiException;
import cn.edu.cumt.campus.governance.domain.ErrorCode;
import cn.edu.cumt.campus.governance.domain.GovernanceConstants;
import cn.edu.cumt.campus.governance.domain.RelationDecisionResult;
import cn.edu.cumt.campus.governance.domain.RelationItem;
import cn.edu.cumt.campus.governance.domain.RelationPage;
import cn.edu.cumt.campus.governance.domain.RelationPreview;
import cn.edu.cumt.campus.governance.domain.RelationStatus;
import cn.edu.cumt.campus.governance.domain.StudentPrincipal;
import cn.edu.cumt.campus.governance.domain.StoredIdempotency;
import cn.edu.cumt.campus.governance.domain.TicketRelation;
import cn.edu.cumt.campus.governance.domain.TicketStatus;
import cn.edu.cumt.campus.governance.domain.port.RelationRepository;
import cn.edu.cumt.campus.governance.domain.port.StudentAuthenticator;
import cn.edu.cumt.campus.governance.domain.port.TicketWorkflowRepository;
import cn.edu.cumt.campus.governance.infrastructure.config.GovernanceProperties;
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
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static cn.edu.cumt.campus.governance.domain.GovernanceConstants.MAX_ACTION_LENGTH;
import static cn.edu.cumt.campus.governance.domain.GovernanceConstants.MAX_IDEMPOTENCY_KEY_LENGTH;
import static cn.edu.cumt.campus.governance.domain.GovernanceConstants.MAX_IDENTIFIER_LENGTH;
import static cn.edu.cumt.campus.governance.domain.GovernanceConstants.MAX_RELATION_ID_LENGTH;

/**
 * 同座位重复反馈关联生成、查询与人工处置用例。
 */
@Service
public class RelationService {

    private static final Logger log = LoggerFactory.getLogger(RelationService.class);
    private static final String OPERATION = "POST:relations:decision";
    private static final String ACTION_CONFIRM = "CONFIRM";
    private static final String ACTION_REJECT = "REJECT";
    private static final String RELATION_TYPE_SAME_SEAT = "SAME_SEAT_SAME_TYPE";
    private static final String AUDIT_RELATION_CONFIRMED = "RELATION_CONFIRMED";
    private static final String AUDIT_RELATION_REJECTED = "RELATION_REJECTED";
    private static final Set<String> DECISION_STATUSES = Set.of(
            RelationStatus.CONFIRMED.name(), RelationStatus.REJECTED.name());

    private final StudentAuthenticator authenticator;
    private final TicketWorkflowRepository ticketRepository;
    private final RelationRepository relationRepository;
    private final TransactionTemplate transactionTemplate;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final Duration relationWindow;

    /**
     * 创建 {@link RelationService} 实例并注入所需依赖。
     *
     * @param authenticator 入参 {@code authenticator}
     * @param ticketRepository 入参 {@code ticketRepository}
     * @param relationRepository 入参 {@code relationRepository}
     * @param transactionTemplate 入参 {@code transactionTemplate}
     * @param objectMapper 入参 {@code objectMapper}
     * @param clock 入参 {@code clock}
     * @param properties 入参 {@code properties}
     */
    public RelationService(
            StudentAuthenticator authenticator,
            TicketWorkflowRepository ticketRepository,
            RelationRepository relationRepository,
            TransactionTemplate transactionTemplate,
            ObjectMapper objectMapper,
            Clock clock,
            GovernanceProperties properties
    ) {
        this.authenticator = authenticator;
        this.ticketRepository = ticketRepository;
        this.relationRepository = relationRepository;
        this.transactionTemplate = transactionTemplate;
        this.objectMapper = objectMapper;
        this.clock = clock;
        this.relationWindow = properties.getRelationWindow();
    }

    /**
     * 查询并幂等补齐工单的同座位重复反馈关联。
     *
     * @param authorization Authorization 请求头（Bearer 令牌）
     * @param ticketNo 工单号
     * @param traceId X-Trace-Id 链路追踪标识
     * @return 处理结果或查询结果
     */
    public RelationPage getRelations(String authorization, String ticketNo, String traceId) {
        requireAdmin(authorization);
        requireText(ticketNo, MAX_IDENTIFIER_LENGTH);
        RelationPage result = transactionTemplate.execute(status -> {
            AdminTicket ticket = ticketRepository.findTicket(ticketNo)
                    .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
            Instant now = now();
            Instant from = ticket.createdAt().minus(relationWindow);
            Instant to = ticket.createdAt().plus(relationWindow);
            List<String> candidates = relationRepository.findCandidateTicketNos(
                    ticketNo, ticket.roomId(), ticket.layoutVersion(), ticket.posId(),
                    ticket.problemType(), from, to);
            String reason = "同教室同布局版本同内部位置同类问题，创建时间相差不超过 " + relationWindow;
            for (String candidate : candidates) {
                String smaller = ticketNo.compareTo(candidate) < 0 ? ticketNo : candidate;
                String larger = ticketNo.compareTo(candidate) < 0 ? candidate : ticketNo;
                relationRepository.insertPendingIfAbsent(
                        smaller, larger, RELATION_TYPE_SAME_SEAT, reason, now);
            }
            List<RelationItem> items = relationRepository.findRelationsForTicket(ticketNo).stream()
                    .map(relation -> new RelationItem(
                            String.valueOf(relation.relationId()),
                            relation.otherTicketNo(ticketNo),
                            relation.relationStatus()))
                    .toList();
            return new RelationPage(items);
        });
        log.info("event=ticket_relations route=/api/v1/governance/tickets/{ticketNo}/relations "
                + "traceId={} status=200 code=0 outcome=SUCCESS", traceId);
        return result == null ? new RelationPage(List.of()) : result;
    }

    /**
     * 只读查询工单的重复反馈候选与现有/历史关联记录，不写入任何关联数据。
     *
     * @param authorization Authorization 请求头（Bearer 令牌）
     * @param ticketNo 工单号
     * @param traceId X-Trace-Id 链路追踪标识
     * @return 只读预览
     */
    public RelationPreview previewRelations(String authorization, String ticketNo, String traceId) {
        requireAdmin(authorization);
        requireText(ticketNo, MAX_IDENTIFIER_LENGTH);
        AdminTicket ticket = ticketRepository.findTicket(ticketNo)
                .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
        Instant from = ticket.createdAt().minus(relationWindow);
        Instant to = ticket.createdAt().plus(relationWindow);
        List<String> candidates = relationRepository.findCandidateTicketNos(
                ticketNo, ticket.roomId(), ticket.layoutVersion(), ticket.posId(),
                ticket.problemType(), from, to);
        List<RelationItem> items = relationRepository.findRelationsForTicket(ticketNo).stream()
                .map(relation -> new RelationItem(
                        String.valueOf(relation.relationId()),
                        relation.otherTicketNo(ticketNo),
                        relation.relationStatus()))
                .toList();
        log.info("event=ticket_relation_candidates route=/api/v1/governance/tickets/{ticketNo}/relations "
                + "traceId={} status=200 code=0 outcome=SUCCESS", traceId);
        return new RelationPreview(items, candidates);
    }

    /**
     * 处置待确认的工单关联（E-18），支持幂等重放。
     *
     * @param authorization Authorization 请求头（Bearer 令牌）
     * @param idempotencyKey Idempotency-Key 幂等键
     * @param relationIdText 关联记录编号文本
     * @param action 处置动作（CONFIRM/REJECT）
     * @param reason 原因说明
     * @param traceId X-Trace-Id 链路追踪标识
     * @return 处理结果或查询结果
     * @throws ApiException 业务校验、鉴权或状态冲突失败时抛出
     */
    public RelationDecisionResult decide(
            String authorization,
            String idempotencyKey,
            String relationIdText,
            String action,
            String reason,
            String traceId
    ) {
        StudentPrincipal admin = requireAdmin(authorization);
        validateIdempotencyKey(idempotencyKey);
        long relationId = parseRelationId(relationIdText);
        requireText(action, MAX_ACTION_LENGTH);
        if (!ACTION_CONFIRM.equals(action) && !ACTION_REJECT.equals(action)) {
            throw new ApiException(ErrorCode.BAD_REQUEST);
        }
        requireText(reason, Integer.MAX_VALUE);
        String requestHash = hashRequest(relationId, action, reason);
        Optional<StoredIdempotency> existing = ticketRepository.findIdempotency(
                admin.userId(), OPERATION, idempotencyKey);
        if (existing.isPresent()) {
            return replay(existing.get(), requestHash);
        }
        try {
            RelationDecisionResult result = transactionTemplate.execute(status -> {
                TicketRelation relation = relationRepository.findRelationForUpdate(relationId)
                        .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
                if (!RelationStatus.PENDING.name().equals(relation.relationStatus())) {
                    throw new ApiException(ErrorCode.CONFLICT);
                }
                String newStatus = ACTION_CONFIRM.equals(action)
                        ? RelationStatus.CONFIRMED.name() : RelationStatus.REJECTED.name();
                Instant now = now();
                if (!relationRepository.decideRelation(relationId, newStatus, admin.userId(), now)) {
                    throw new ApiException(ErrorCode.CONFLICT);
                }
                insertDecisionAudit(relation, newStatus, admin.userId(), reason, now, traceId);
                RelationDecisionResult decision = new RelationDecisionResult(
                        String.valueOf(relationId), newStatus);
                ticketRepository.insertIdempotency(
                        admin.userId(), OPERATION, idempotencyKey, requestHash,
                        serializeResult(decision), now);
                return decision;
            });
            log.info("event=relation_decision route=/api/v1/governance/relations/{relationId}/decision "
                    + "traceId={} status=200 code=0 outcome=SUCCESS", traceId);
            return result;
        } catch (DuplicateKeyException duplicate) {
            StoredIdempotency stored = ticketRepository.findIdempotency(
                            admin.userId(), OPERATION, idempotencyKey)
                    .orElseThrow(() -> new ApiException(ErrorCode.INTERNAL_ERROR));
            return replay(stored, requestHash);
        }
    }

    private void insertDecisionAudit(
            TicketRelation relation,
            String newStatus,
            String operatorId,
            String reason,
            Instant now,
            String traceId
    ) {
        String action = RelationStatus.CONFIRMED.name().equals(newStatus)
                ? AUDIT_RELATION_CONFIRMED : AUDIT_RELATION_REJECTED;
        insertAudit(relation, relation.ticketNo(), relation.relatedTicketNo(), action,
                operatorId, newStatus, reason, now, traceId);
        insertAudit(relation, relation.relatedTicketNo(), relation.ticketNo(), action,
                operatorId, newStatus, reason, now, traceId);
    }

    private void insertAudit(
            TicketRelation relation,
            String ticketNo,
            String relatedTicketNo,
            String action,
            String operatorId,
            String newStatus,
            String reason,
            Instant now,
            String traceId
    ) {
        String status = ticketRepository.findTicket(ticketNo)
                .map(AdminTicket::status)
                .orElse(TicketStatus.PENDING.name());
        String beforeSnapshot = jsonMap(
                "relationId", String.valueOf(relation.relationId()),
                "status", RelationStatus.PENDING.name());
        String afterSnapshot = jsonMap(
                "relationId", String.valueOf(relation.relationId()),
                "status", newStatus,
                "relatedTicketNo", relatedTicketNo);
        ticketRepository.insertAudit(
                ticketNo, operatorId, action, status, status,
                beforeSnapshot, afterSnapshot, reason, now, traceId);
    }

    private StudentPrincipal requireAdmin(String authorization) {
        StudentPrincipal principal = authenticator.authenticate(authorization);
        if (!GovernanceConstants.ROLE_GOVERNANCE_ADMIN.equals(principal.role())) {
            throw new ApiException(ErrorCode.FORBIDDEN);
        }
        return principal;
    }

    private void validateIdempotencyKey(String idempotencyKey) {
        if (idempotencyKey == null || idempotencyKey.isEmpty()
                || idempotencyKey.length() > MAX_IDEMPOTENCY_KEY_LENGTH) {
            throw new ApiException(ErrorCode.BAD_REQUEST);
        }
    }

    private long parseRelationId(String relationIdText) {
        requireText(relationIdText, MAX_RELATION_ID_LENGTH);
        for (int i = 0; i < relationIdText.length(); i++) {
            if (!Character.isDigit(relationIdText.charAt(i))) {
                throw new ApiException(ErrorCode.BAD_REQUEST);
            }
        }
        try {
            long relationId = Long.parseLong(relationIdText);
            if (relationId < 1) {
                throw new ApiException(ErrorCode.BAD_REQUEST);
            }
            return relationId;
        } catch (NumberFormatException e) {
            throw new ApiException(ErrorCode.BAD_REQUEST);
        }
    }

    private String requireText(String value, int maxLength) {
        if (value == null || value.isBlank() || value.length() > maxLength) {
            throw new ApiException(ErrorCode.BAD_REQUEST);
        }
        return value;
    }

    private String hashRequest(long relationId, String action, String reason) {
        Map<String, Object> canonical = new LinkedHashMap<>();
        canonical.put("action", "relation-decision");
        canonical.put("relationId", String.valueOf(relationId));
        canonical.put("decision", action);
        canonical.put("reason", reason);
        try {
            byte[] payload = objectMapper.writeValueAsString(canonical).getBytes(StandardCharsets.UTF_8);
            byte[] digest = MessageDigest.getInstance(GovernanceConstants.SHA_256).digest(payload);
            return HexFormat.of().formatHex(digest);
        } catch (JsonProcessingException | NoSuchAlgorithmException e) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR);
        }
    }

    private String serializeResult(RelationDecisionResult result) {
        Map<String, Object> node = new LinkedHashMap<>();
        node.put("relationId", result.relationId());
        node.put("status", result.status());
        return jsonMap(node);
    }

    private String jsonMap(Object... pairs) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            map.put((String) pairs[i], pairs[i + 1]);
        }
        return jsonMap(map);
    }

    private String jsonMap(Map<String, Object> map) {
        try {
            return objectMapper.writeValueAsString(map);
        } catch (JsonProcessingException e) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR);
        }
    }

    private RelationDecisionResult replay(StoredIdempotency stored, String requestHash) {
        if (!stored.requestHash().equals(requestHash)) {
            throw new ApiException(ErrorCode.CONFLICT);
        }
        if (stored.responseJson() == null) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR);
        }
        try {
            JsonNode root = objectMapper.readTree(stored.responseJson());
            if (root == null || !root.isObject()
                    || !root.hasNonNull("relationId") || !root.get("relationId").isTextual()
                    || !root.hasNonNull("status") || !root.get("status").isTextual()
                    || !DECISION_STATUSES.contains(root.get("status").asText())) {
                throw new ApiException(ErrorCode.INTERNAL_ERROR);
            }
            return new RelationDecisionResult(
                    root.get("relationId").asText(), root.get("status").asText());
        } catch (ApiException e) {
            throw e;
        } catch (JsonProcessingException e) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR);
        }
    }

    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MILLIS);
    }
}
