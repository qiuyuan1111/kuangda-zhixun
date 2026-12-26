package cn.edu.cumt.campus.governance.application;

import cn.edu.cumt.campus.governance.domain.AdminTicket;
import cn.edu.cumt.campus.governance.domain.ApiException;
import cn.edu.cumt.campus.governance.domain.ErrorCode;
import cn.edu.cumt.campus.governance.domain.ExternalRepairResult;
import cn.edu.cumt.campus.governance.domain.GovernanceConstants;
import cn.edu.cumt.campus.governance.domain.RestrictionCaseRow;
import cn.edu.cumt.campus.governance.domain.SeatConditionItem;
import cn.edu.cumt.campus.governance.domain.SeatConditionPage;
import cn.edu.cumt.campus.governance.domain.StudentPrincipal;
import cn.edu.cumt.campus.governance.domain.TicketStatus;
import cn.edu.cumt.campus.governance.domain.StoredIdempotency;
import cn.edu.cumt.campus.governance.domain.port.ExternalSeatConditionRepository;
import cn.edu.cumt.campus.governance.domain.port.SeatLayoutLookup;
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
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static cn.edu.cumt.campus.governance.domain.GovernanceConstants.MAX_IDEMPOTENCY_KEY_LENGTH;
import static cn.edu.cumt.campus.governance.domain.GovernanceConstants.MAX_IDENTIFIER_LENGTH;
import static cn.edu.cumt.campus.governance.domain.GovernanceConstants.SHA_256;

/**
 * 外部维修座位状态与修复回传用例，按授权教室输出完好/故障时间线并登记审计。
 */
@Service
public class ExternalSeatConditionService {

    private static final Logger log = LoggerFactory.getLogger(ExternalSeatConditionService.class);
    private static final String OPERATION = "POST:external:seat-conditions:repaired";
    private static final String CONDITION_FAULTY = "FAULTY";
    private static final String CONDITION_GOOD = "GOOD";
    private static final String SEAT_LABEL_PREFIX = "SEAT-";
    private static final int SEAT_LABEL_HASH_LENGTH = 8;

    private final StudentAuthenticator authenticator;
    private final ExternalSeatConditionRepository conditionRepository;
    private final SeatLayoutLookup layoutLookup;
    private final TicketWorkflowRepository ticketRepository;
    private final TransactionTemplate transactionTemplate;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    /**
     * 创建 {@link ExternalSeatConditionService} 实例并注入所需依赖。
     *
     * @param authenticator 入参 {@code authenticator}
     * @param conditionRepository 入参 {@code conditionRepository}
     * @param layoutLookup 入参 {@code layoutLookup}
     * @param ticketRepository 入参 {@code ticketRepository}
     * @param transactionTemplate 入参 {@code transactionTemplate}
     * @param objectMapper 入参 {@code objectMapper}
     * @param clock 入参 {@code clock}
     */
    public ExternalSeatConditionService(
            StudentAuthenticator authenticator,
            ExternalSeatConditionRepository conditionRepository,
            SeatLayoutLookup layoutLookup,
            TicketWorkflowRepository ticketRepository,
            TransactionTemplate transactionTemplate,
            ObjectMapper objectMapper,
            Clock clock
    ) {
        this.authenticator = authenticator;
        this.conditionRepository = conditionRepository;
        this.layoutLookup = layoutLookup;
        this.ticketRepository = ticketRepository;
        this.transactionTemplate = transactionTemplate;
        this.objectMapper = objectMapper;
        this.clock = clock;
    }

    /**
     * 查询外部维修可见的座位状态时间线，校验 EXTERNAL 角色与教室白名单。
     *
     * @param authorization Authorization 请求头（Bearer 令牌）
     * @param roomId 教室标识
     * @param fromText 起始时间的 ISO-8601 文本
     * @param toText 结束时间的 ISO-8601 文本
     * @param traceId X-Trace-Id 链路追踪标识
     * @return 处理结果或查询结果
     * @throws ApiException 业务校验、鉴权或状态冲突失败时抛出
     */
    public SeatConditionPage getSeatConditions(
            String authorization,
            String roomId,
            String fromText,
            String toText,
            String traceId
    ) {
        StudentPrincipal principal = requireExternal(authorization);
        String room = requireText(roomId, MAX_IDENTIFIER_LENGTH);
        Instant from = parseInstant(fromText);
        Instant to = parseInstant(toText);
        if (from.isAfter(to)) {
            throw new ApiException(ErrorCode.BAD_REQUEST);
        }
        if (!principal.isAuthorizedForRoom(room)) {
            throw new ApiException(ErrorCode.FORBIDDEN);
        }
        List<RestrictionCaseRow> cases = transactionTemplate.execute(
                status -> conditionRepository.findCasesByRoom(room));
        List<RestrictionCaseRow> allCases = cases == null ? List.of() : cases;
        Map<Long, Map<String, String>> labelCache = new HashMap<>();
        List<SeatConditionItem> items = new ArrayList<>();
        Map<SeatKey, List<RestrictionCaseRow>> casesBySeat = new LinkedHashMap<>();
        for (RestrictionCaseRow condition : allCases) {
            if (condition.verifiedAt() == null) {
                continue;
            }
            casesBySeat.computeIfAbsent(new SeatKey(condition.layoutVersion(), condition.posId()),
                    key -> new ArrayList<>()).add(condition);
            String seatLabel = seatLabel(room, condition.layoutVersion(), condition.posId(), labelCache, traceId);
            Instant verifiedAt = condition.verifiedAt();
            Instant repairedAt = condition.repairedAt();
            Instant faultStart = later(verifiedAt, from);
            Instant faultEnd = repairedAt == null ? to : earlier(repairedAt, to);
            if (!faultStart.isAfter(faultEnd)) {
                items.add(new SeatConditionItem(
                        condition.conditionId(),
                        room,
                        seatLabel,
                        CONDITION_FAULTY,
                        condition.faultType(),
                        format(faultStart),
                        format(faultEnd)));
            }
        }
        for (Map.Entry<SeatKey, List<RestrictionCaseRow>> entry : casesBySeat.entrySet()) {
            SeatKey seat = entry.getKey();
            String seatLabel = seatLabel(room, seat.layoutVersion(), seat.posId(), labelCache, traceId);
            Instant previousEnd = null;
            for (FaultInterval interval : mergedFaultIntervals(entry.getValue())) {
                if (previousEnd != null) {
                    addGoodInterval(items, room, seatLabel, previousEnd, interval.start(), from, to);
                }
                previousEnd = interval.open() ? null : interval.end();
            }
            if (previousEnd != null) {
                addGoodInterval(items, room, seatLabel, previousEnd, to, from, to);
            }
        }
        items.sort(Comparator.comparing(SeatConditionItem::from)
                .thenComparing(SeatConditionItem::seatLabel)
                .thenComparing(SeatConditionItem::condition));
        log.info("event=seat_conditions_query roomId={} route=/open/v1/seat-conditions traceId={} "
                + "status=200 code=0 outcome=SUCCESS", room, traceId);
        return new SeatConditionPage(items);
    }

    private List<FaultInterval> mergedFaultIntervals(List<RestrictionCaseRow> seatCases) {
        List<RestrictionCaseRow> sorted = new ArrayList<>(seatCases);
        sorted.sort(Comparator.comparing(RestrictionCaseRow::verifiedAt)
                .thenComparing(c -> c.repairedAt() == null ? Instant.MAX : c.repairedAt()));
        List<FaultInterval> merged = new ArrayList<>();
        Instant currentStart = null;
        Instant currentEnd = null;
        boolean currentOpen = false;
        for (RestrictionCaseRow condition : sorted) {
            Instant start = condition.verifiedAt();
            Instant end = condition.repairedAt();
            boolean open = end == null;
            if (currentStart == null) {
                currentStart = start;
                currentEnd = end;
                currentOpen = open;
            } else if (currentOpen || !start.isAfter(currentEnd)) {
                if (!currentOpen) {
                    if (open) {
                        currentOpen = true;
                        currentEnd = null;
                    } else if (end.isAfter(currentEnd)) {
                        currentEnd = end;
                    }
                }
            } else {
                merged.add(new FaultInterval(currentStart, currentEnd, currentOpen));
                currentStart = start;
                currentEnd = end;
                currentOpen = open;
            }
        }
        if (currentStart != null) {
            merged.add(new FaultInterval(currentStart, currentEnd, currentOpen));
        }
        return merged;
    }

    private void addGoodInterval(
            List<SeatConditionItem> items,
            String room,
            String seatLabel,
            Instant startCandidate,
            Instant endCandidate,
            Instant queryFrom,
            Instant queryTo
    ) {
        Instant goodStart = later(startCandidate, queryFrom);
        Instant goodEnd = earlier(endCandidate, queryTo);
        if (!goodStart.isAfter(goodEnd)) {
            items.add(new SeatConditionItem(
                    null,
                    room,
                    seatLabel,
                    CONDITION_GOOD,
                    null,
                    format(goodStart),
                    format(goodEnd)));
        }
    }

    /**
     * 记录外部维修修复回传审计与幂等，不直接解除座位限制。
     *
     * @param authorization Authorization 请求头（Bearer 令牌）
     * @param idempotencyKey Idempotency-Key 幂等键
     * @param conditionId 故障项编号
     * @param repairedAtText 维修完成时间文本（ISO-8601 带时区）
     * @param evidence 核实/修复证据文本
     * @param traceId X-Trace-Id 链路追踪标识
     * @return 处理结果或查询结果
     * @throws ApiException 业务校验、鉴权或状态冲突失败时抛出
     */
    public ExternalRepairResult reportRepaired(
            String authorization,
            String idempotencyKey,
            String conditionId,
            String repairedAtText,
            String evidence,
            String traceId
    ) {
        StudentPrincipal principal = requireExternal(authorization);
        validateIdempotencyKey(idempotencyKey);
        String normalizedConditionId = requireText(conditionId, MAX_IDENTIFIER_LENGTH);
        Instant repairedAt = parseInstant(repairedAtText);
        String normalizedEvidence = requireText(evidence, Integer.MAX_VALUE);
        String normalizedRepairedAt = format(repairedAt);
        String requestHash = hashRequest(normalizedConditionId, normalizedRepairedAt, normalizedEvidence);
        Optional<StoredIdempotency> existing = ticketRepository.findIdempotency(
                principal.userId(), OPERATION, idempotencyKey);
        if (existing.isPresent()) {
            return replay(existing.get(), requestHash);
        }
        try {
            ExternalRepairResult result = transactionTemplate.execute(status -> {
                RestrictionCaseRow condition = conditionRepository.findCase(normalizedConditionId)
                        .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
                if (!principal.isAuthorizedForRoom(condition.roomId())) {
                    throw new ApiException(ErrorCode.FORBIDDEN);
                }
                if (repairedAt.isBefore(condition.verifiedAt())) {
                    throw new ApiException(ErrorCode.BAD_REQUEST);
                }
                if (condition.repairedAt() != null || !condition.restricted()) {
                    throw new ApiException(ErrorCode.CONFLICT);
                }
                Instant now = now();
                String ticketStatus = ticketRepository.findTicket(condition.ticketNo())
                        .map(AdminTicket::status)
                        .orElse(TicketStatus.PENDING.name());
                String beforeSnapshot = toJson(snapshot(condition.conditionId(), true, null, null));
                Map<String, Object> after = snapshot(
                        condition.conditionId(), true, normalizedRepairedAt, normalizedEvidence);
                after.put("externalRepairReported", true);
                ticketRepository.insertAudit(
                        condition.ticketNo(),
                        principal.userId(),
                        "EXTERNAL_REPAIR_REPORTED",
                        ticketStatus,
                        ticketStatus,
                        beforeSnapshot,
                        toJson(after),
                        normalizedEvidence,
                        now,
                        traceId);
                ExternalRepairResult response = new ExternalRepairResult(condition.conditionId(), true);
                ticketRepository.insertIdempotency(
                        principal.userId(), OPERATION, idempotencyKey, requestHash,
                        serializeResult(response), now);
                return response;
            });
            log.info("event=seat_condition_repaired_reported conditionId={} "
                    + "route=/open/v1/seat-conditions/{{conditionId}}/repaired traceId={} "
                    + "status=200 code=0 outcome=SUCCESS", normalizedConditionId, traceId);
            return result;
        } catch (DuplicateKeyException duplicate) {
            StoredIdempotency stored = ticketRepository.findIdempotency(
                            principal.userId(), OPERATION, idempotencyKey)
                    .orElseThrow(() -> new ApiException(ErrorCode.INTERNAL_ERROR));
            return replay(stored, requestHash);
        }
    }

    private Map<String, Object> snapshot(String conditionId, boolean restricted, String repairedAt, String evidence) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("conditionId", conditionId);
        map.put("restricted", restricted);
        if (repairedAt != null) {
            map.put("reportedRepairedAt", repairedAt);
        }
        if (evidence != null) {
            map.put("evidence", evidence);
        }
        return map;
    }

    private record SeatKey(long layoutVersion, String posId) {
    }

    private record FaultInterval(Instant start, Instant end, boolean open) {
    }

    private String seatLabel(
            String roomId,
            long layoutVersion,
            String posId,
            Map<Long, Map<String, String>> labelCache,
            String traceId
    ) {
        Map<String, String> labels = labelCache.computeIfAbsent(layoutVersion,
                version -> layoutLookup.seatLabels(roomId, version, traceId));
        String label = labels.get(posId);
        if (label != null && !label.isBlank()) {
            return label;
        }
        String digest = sha256((roomId + ":" + layoutVersion + ":" + posId)
                .getBytes(StandardCharsets.UTF_8));
        return SEAT_LABEL_PREFIX + digest.substring(0, SEAT_LABEL_HASH_LENGTH);
    }

    private StudentPrincipal requireExternal(String authorization) {
        StudentPrincipal principal = authenticator.authenticate(authorization);
        if (!GovernanceConstants.ROLE_EXTERNAL.equals(principal.role())) {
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

    private String requireText(String value, int maxLength) {
        if (value == null || value.isBlank() || value.length() > maxLength) {
            throw new ApiException(ErrorCode.BAD_REQUEST);
        }
        return value;
    }

    private Instant parseInstant(String value) {
        if (value == null || value.isBlank() || value.length() > MAX_IDENTIFIER_LENGTH) {
            throw new ApiException(ErrorCode.BAD_REQUEST);
        }
        try {
            return OffsetDateTime.parse(value).toInstant();
        } catch (DateTimeParseException e) {
            throw new ApiException(ErrorCode.BAD_REQUEST);
        }
    }

    private String hashRequest(String conditionId, String repairedAt, String evidence) {
        Map<String, Object> canonical = new LinkedHashMap<>();
        canonical.put("action", "external-repair-report");
        canonical.put("conditionId", conditionId);
        canonical.put("repairedAt", repairedAt);
        canonical.put("evidence", evidence);
        return sha256(toJson(canonical).getBytes(StandardCharsets.UTF_8));
    }

    private String serializeResult(ExternalRepairResult result) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("conditionId", result.conditionId());
        map.put("received", result.received());
        return toJson(map);
    }

    private ExternalRepairResult replay(StoredIdempotency stored, String requestHash) {
        if (!stored.requestHash().equals(requestHash)) {
            throw new ApiException(ErrorCode.CONFLICT);
        }
        if (stored.responseJson() == null) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR);
        }
        try {
            JsonNode root = objectMapper.readTree(stored.responseJson());
            if (root == null || !root.isObject()
                    || !root.hasNonNull("conditionId") || !root.get("conditionId").isTextual()
                    || !root.hasNonNull("received") || !root.get("received").isBoolean()) {
                throw new ApiException(ErrorCode.INTERNAL_ERROR);
            }
            return new ExternalRepairResult(root.get("conditionId").asText(), root.get("received").asBoolean());
        } catch (ApiException e) {
            throw e;
        } catch (JsonProcessingException e) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR);
        }
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR);
        }
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance(SHA_256).digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR);
        }
    }

    private static Instant later(Instant a, Instant b) {
        return a.isAfter(b) ? a : b;
    }

    private static Instant earlier(Instant a, Instant b) {
        return a.isBefore(b) ? a : b;
    }

    private static String format(Instant instant) {
        return DateTimeFormatter.ISO_INSTANT.format(instant);
    }

    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MILLIS);
    }
}
