package cn.edu.cumt.campus.resource.application;

import cn.edu.cumt.campus.resource.domain.exception.BizException;
import cn.edu.cumt.campus.resource.domain.exception.ErrorCode;
import cn.edu.cumt.campus.resource.domain.model.ApiTimeFormat;
import cn.edu.cumt.campus.resource.domain.port.EventPublisher;
import cn.edu.cumt.campus.resource.domain.port.IdempotencyStore;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.AcademicCalendarEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.BuildingEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.ClassroomEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.NoticeEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.NoticeErrorHandoverEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.OpeningRuleEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.ResourceAuditLogEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.AcademicCalendarRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.BuildingRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.ClassroomRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.NoticeErrorHandoverRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.NoticeRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.OpeningRuleRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.ResourceAuditLogRepository;
import cn.edu.cumt.campus.resource.infrastructure.security.AuthContext;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * 开放规则、校历映射、审计追溯与公告错误移交处置用例（IF-A-11a/b、A-API-20~24）。
 */
@Service
public class GovernanceAndRulesUseCase {

    private static final int MIN_PAGE = 1;
    private static final int MAX_PAGE = 10000;
    private static final int MIN_PAGE_SIZE = 1;
    private static final int MAX_PAGE_SIZE = 100;
    private static final Set<String> RULE_READ_ROLES = Set.of(
            "RESOURCE_ADMIN", "SERVICE_C", "SERVICE_D", "SERVICE_E"
    );
    private static final Set<String> CALENDAR_READ_ROLES = Set.of(
            "RESOURCE_ADMIN", "COLLECTOR", "COLLECTOR_SVC",
            "SERVICE_B", "SERVICE_C", "SERVICE_D", "SERVICE_E"
    );
    private static final Set<String> VALID_DAY_TYPES = Set.of(
            "TEACHING_DAY", "WEEKEND", "HOLIDAY", "EXAM_DAY", "MAKEUP_DAY"
    );
    private static final Set<String> RESOLVE_STATUSES = Set.of("CORRECTED", "CLOSED_NO_CHANGE");
    private static final Set<String> PUT_RULE_FIELDS = Set.of(
            "baseVersion", "reviewTimeoutMinutes", "prefetchHourLocal",
            "slotMapping", "validityPolicy", "disablePolicy", "changeReason"
    );
    private static final Set<String> UPSERT_CALENDAR_FIELDS = Set.of(
            "termCode", "academicWeek", "weekday", "dayType", "collectionEnabled", "remark"
    );
    private static final Set<String> RECEIVE_HANDOVER_FIELDS = Set.of(
            "ticketNo", "roomId", "date", "periodPair", "origNoticeVersion",
            "evidenceSummary", "handedOverBy", "handedOverAt", "expectedTicketVersion"
    );
    private static final Set<String> RESOLVE_HANDOVER_FIELDS = Set.of(
            "version", "status", "correctedNoticeVersion", "conclusion"
    );

    private final OpeningRuleRepository openingRuleRepository;
    private final AcademicCalendarRepository calendarRepository;
    private final ResourceAuditLogRepository auditLogRepository;
    private final NoticeErrorHandoverRepository handoverRepository;
    private final ClassroomRepository classroomRepository;
    private final BuildingRepository buildingRepository;
    private final NoticeRepository noticeRepository;
    private final EventPublisher eventPublisher;
    private final IdempotencyStore idempotencyStore;
    private final ObjectMapper objectMapper;

    public GovernanceAndRulesUseCase(OpeningRuleRepository openingRuleRepository,
                                     AcademicCalendarRepository calendarRepository,
                                     ResourceAuditLogRepository auditLogRepository,
                                     NoticeErrorHandoverRepository handoverRepository,
                                     ClassroomRepository classroomRepository,
                                     BuildingRepository buildingRepository,
                                     NoticeRepository noticeRepository,
                                     EventPublisher eventPublisher,
                                     IdempotencyStore idempotencyStore,
                                     ObjectMapper objectMapper) {
        this.openingRuleRepository = openingRuleRepository;
        this.calendarRepository = calendarRepository;
        this.auditLogRepository = auditLogRepository;
        this.handoverRepository = handoverRepository;
        this.classroomRepository = classroomRepository;
        this.buildingRepository = buildingRepository;
        this.noticeRepository = noticeRepository;
        this.eventPublisher = eventPublisher;
        this.idempotencyStore = idempotencyStore;
        this.objectMapper = objectMapper;
    }

    /**
     * IF-A-11a：读取当前或指定历史版本开放规则。
     */
    @Transactional(readOnly = true)
    public Map<String, Object> getOpeningRules(String version) {
        requireRole(RULE_READ_ROLES, "无权读取开放规则");
        OpeningRuleEntity entity;
        if (version != null && !version.isBlank()) {
            String trimmedVersion = version.trim();
            if (trimmedVersion.length() > 24) {
                throw new BizException(ErrorCode.BAD_REQUEST, "version 长度超过上限（24）");
            }
            entity = openingRuleRepository.findByRuleVersion(trimmedVersion)
                    .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "未找到指定规则版本: " + version));
        } else {
            entity = openingRuleRepository.findFirstByCurrentTrueOrderByVersionSeqDesc()
                    .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "尚无当前生效的开放规则"));
        }
        return toOpeningRuleData(entity);
    }

    /**
     * IF-A-11b：更新开放规则并发布新版本（只增留痕 + baseVersion 乐观锁 + Outbox）。
     */
    @Transactional(rollbackFor = Exception.class)
    @SuppressWarnings("unchecked")
    public Map<String, Object> putOpeningRules(Map<String, Object> body, String idempotencyKey) {
        AuthContext.Principal principal = requireAdmin();
        requireIdempotencyKey(idempotencyKey);

        String endpoint = "PUT:/api/v1/resource/opening-rules";
        String requestHash = hashObject(body);
        Optional<Map> existing = idempotencyStore.findExisting(
                principal.operatorId(), endpoint, idempotencyKey, requestHash, Map.class);
        if (existing.isPresent()) {
            return existing.get();
        }

        rejectUnknownKeys(body, PUT_RULE_FIELDS);
        String baseVersion = requireNonBlank(body, "baseVersion", 24);
        int reviewTimeoutMinutes = requireIntRange(body, "reviewTimeoutMinutes", 5, 1440);
        int prefetchHourLocal = requireIntRange(body, "prefetchHourLocal", 0, 23);
        Map<String, Object> slotMapping = requireObject(body, "slotMapping");
        Map<String, Object> validityPolicy = requireObject(body, "validityPolicy");
        Map<String, Object> disablePolicy = requireObject(body, "disablePolicy");
        String changeReason = requireNonBlank(body, "changeReason", 512);

        OpeningRuleEntity current = openingRuleRepository.findFirstByCurrentTrueOrderByVersionSeqDesc()
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "当前无基线规则可供更新"));
        if (!baseVersion.equals(current.getRuleVersion())) {
            throw new BizException(ErrorCode.CONFLICT,
                    "规则基线版本过时，期望 baseVersion=" + baseVersion + "，当前生效版本=" + current.getRuleVersion());
        }

        Instant now = Instant.now();
        current.setCurrent(false);
        openingRuleRepository.save(current);

        int nextSeq = current.getVersionSeq() + 1;
        String nextRuleVersion = "RULE-2026-V1." + (nextSeq - 1);

        OpeningRuleEntity next = new OpeningRuleEntity();
        next.setRuleVersion(nextRuleVersion);
        next.setVersionSeq(nextSeq);
        next.setBaseVersion(baseVersion);
        next.setCurrent(true);
        next.setReviewTimeoutMinutes(reviewTimeoutMinutes);
        next.setPrefetchHourLocal(prefetchHourLocal);
        next.setSlotMappingJson(writeJson(slotMapping));
        next.setValidityPolicyJson(writeJson(validityPolicy));
        next.setDisablePolicyJson(writeJson(disablePolicy));
        next.setChangeReason(changeReason);
        next.setEffectiveAt(now);
        next.setCreatedBy(principal.operatorId());
        next.setCreatedAt(now);
        openingRuleRepository.saveAndFlush(next);

        Map<String, Object> response = toOpeningRuleData(next);
        writeAudit("RULE", "UPDATE_OPENING_RULE", "OPENING_RULE", nextRuleVersion, null,
                Map.of("ruleVersion", current.getRuleVersion(), "versionSeq", current.getVersionSeq()),
                Map.of("ruleVersion", nextRuleVersion, "versionSeq", nextSeq), principal);
        eventPublisher.publishRoomEligibilityChanged(
                "RULE", null, null, null, null, null, null, nextRuleVersion,
                nextSeq, changeReason, now, principal.traceId()
        );
        idempotencyStore.saveRecord(principal.operatorId(), endpoint, idempotencyKey, requestHash, response);
        return response;
    }

    /**
     * A-API-20：查询校历与教学周映射。
     */
    @Transactional(readOnly = true)
    public Map<String, Object> listCalendars(LocalDate from, LocalDate to, String termCode) {
        requireRole(CALENDAR_READ_ROLES, "无权查询校历映射");
        List<Map<String, Object>> items = calendarRepository.findAll().stream()
                .filter(c -> from == null || !c.getCalendarDate().isBefore(from))
                .filter(c -> to == null || !c.getCalendarDate().isAfter(to))
                .filter(c -> termCode == null || termCode.isBlank() || termCode.trim().equals(c.getTermCode()))
                .sorted(Comparator.comparing(AcademicCalendarEntity::getCalendarDate))
                .map(c -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("calendarDate", c.getCalendarDate().toString());
                    m.put("termCode", c.getTermCode());
                    m.put("academicWeek", c.getAcademicWeek());
                    m.put("weekday", c.getWeekday());
                    m.put("dayType", c.getDayType());
                    m.put("collectionEnabled", c.isCollectionEnabled());
                    return m;
                })
                .toList();
        return Map.of("items", items);
    }

    /**
     * A-API-21：维护单日校历映射。
     */
    @Transactional(rollbackFor = Exception.class)
    @SuppressWarnings("unchecked")
    public Map<String, Object> upsertCalendarDate(LocalDate calendarDate,
                                                  Map<String, Object> body,
                                                  String idempotencyKey) {
        AuthContext.Principal principal = requireAdmin();
        requireIdempotencyKey(idempotencyKey);

        String endpoint = "PUT:/api/v1/resource/calendars/" + calendarDate;
        String requestHash = hashObject(body);
        Optional<Map> existing = idempotencyStore.findExisting(
                principal.operatorId(), endpoint, idempotencyKey, requestHash, Map.class);
        if (existing.isPresent()) {
            return existing.get();
        }

        rejectUnknownKeys(body, UPSERT_CALENDAR_FIELDS);
        String termCode = requireNonBlank(body, "termCode", 32);
        int academicWeek = requireIntRange(body, "academicWeek", 1, 53);
        int weekday = requireIntRange(body, "weekday", 1, 7);
        String dayType = requireNonBlank(body, "dayType", 16);
        if (!VALID_DAY_TYPES.contains(dayType)) {
            throw new BizException(ErrorCode.BAD_REQUEST, "非法的 dayType: " + dayType);
        }
        boolean collectionEnabled = requireBoolean(body, "collectionEnabled");
        String remark = optionalString(body, "remark", 128);

        Instant now = Instant.now();
        AcademicCalendarEntity entity = calendarRepository.findByCalendarDate(calendarDate)
                .orElseGet(AcademicCalendarEntity::new);
        boolean isNew = entity.getId() == null;
        entity.setCalendarDate(calendarDate);
        entity.setTermCode(termCode);
        entity.setAcademicWeek(academicWeek);
        entity.setWeekday(weekday);
        entity.setDayType(dayType);
        entity.setCollectionEnabled(collectionEnabled);
        entity.setRemark(remark);
        if (isNew) {
            entity.setCreatedAt(now);
        }
        entity.setUpdatedAt(now);
        calendarRepository.saveAndFlush(entity);

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("calendarDate", entity.getCalendarDate().toString());
        response.put("termCode", entity.getTermCode());
        response.put("academicWeek", entity.getAcademicWeek());
        response.put("weekday", entity.getWeekday());
        response.put("collectionEnabled", entity.isCollectionEnabled());

        writeAudit("RESOURCE", isNew ? "CREATE_CALENDAR" : "UPDATE_CALENDAR",
                "CALENDAR", calendarDate.toString(), null, null, response, principal);
        idempotencyStore.saveRecord(principal.operatorId(), endpoint, idempotencyKey, requestHash, response);
        return response;
    }

    /**
     * A-API-22：历史版本与只追加审计追溯查询（仅 RESOURCE_ADMIN 只读）。
     */
    @Transactional(readOnly = true)
    public Map<String, Object> listAuditLogs(String noticeId, String taskId, String targetId,
                                             String traceId, Instant from, Instant to,
                                             int page, int pageSize) {
        requireAdmin();
        if (page < MIN_PAGE || page > MAX_PAGE || pageSize < MIN_PAGE_SIZE || pageSize > MAX_PAGE_SIZE) {
            throw new BizException(ErrorCode.BAD_REQUEST, "分页参数不合法（page 1..10000, pageSize 1..100）");
        }

        List<ResourceAuditLogEntity> filtered = auditLogRepository.findAll().stream()
                .filter(a -> noticeId == null || noticeId.isBlank() || noticeId.equals(a.getNoticeId()))
                .filter(a -> taskId == null || taskId.isBlank() || taskId.equals(a.getTaskId()))
                .filter(a -> targetId == null || targetId.isBlank() || targetId.equals(a.getTargetId()))
                .filter(a -> traceId == null || traceId.isBlank() || traceId.equals(a.getTraceId()))
                .filter(a -> from == null || !a.getCreatedAt().isBefore(from))
                .filter(a -> to == null || !a.getCreatedAt().isAfter(to))
                .sorted(Comparator.comparing(ResourceAuditLogEntity::getCreatedAt).reversed())
                .toList();

        int total = filtered.size();
        int start = Math.min((page - 1) * pageSize, total);
        int end = Math.min(start + pageSize, total);
        List<Map<String, Object>> items = filtered.subList(start, end).stream().map(a -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("auditId", a.getAuditId());
            m.put("eventCategory", a.getEventCategory());
            m.put("actionType", a.getActionType());
            m.put("targetType", a.getTargetType());
            m.put("targetId", a.getTargetId());
            m.put("resultCode", a.getResultCode());
            m.put("operatorId", a.getOperatorId());
            m.put("operatorRole", a.getOperatorRole());
            m.put("traceId", a.getTraceId());
            m.put("beforeSnapshot", readJsonObject(a.getBeforeSnapshot()));
            m.put("afterSnapshot", readJsonObject(a.getAfterSnapshot()));
            m.put("createdAt", toIso(a.getCreatedAt()));
            return m;
        }).toList();

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("items", items);
        result.put("page", page);
        result.put("pageSize", pageSize);
        result.put("total", total);
        return result;
    }

    /**
     * A-API-23：登记模块 E 核实公告错误移交线索（仅 SERVICE_E，含 R08 expectedTicketVersion，按 ticketNo 幂等）。
     */
    @Transactional(rollbackFor = Exception.class)
    @SuppressWarnings("unchecked")
    public Map<String, Object> receiveNoticeHandover(Map<String, Object> body, String idempotencyKey) {
        AuthContext.Principal principal = requireRole(Set.of("SERVICE_E"), "仅 SERVICE_E 可登记公告错误移交线索");
        requireIdempotencyKey(idempotencyKey);

        String endpoint = "POST:/api/v1/resource/notice-handovers";
        String requestHash = hashObject(body);
        Optional<Map> existingIdem = idempotencyStore.findExisting(
                principal.operatorId(), endpoint, idempotencyKey, requestHash, Map.class);
        if (existingIdem.isPresent()) {
            return existingIdem.get();
        }

        rejectUnknownKeys(body, RECEIVE_HANDOVER_FIELDS);
        String ticketNo = requireNonBlank(body, "ticketNo", 64);
        String roomId = requireNonBlank(body, "roomId", 64);
        LocalDate date = LocalDate.parse(requireNonBlank(body, "date", 16));
        String periodPair = requireNonBlank(body, "periodPair", 16);
        String origNoticeVersion = optionalString(body, "origNoticeVersion", 36);
        String evidenceSummary = requireNonBlank(body, "evidenceSummary", 1024);
        String handedOverBy = requireNonBlank(body, "handedOverBy", 64);
        Instant handedOverAt = OffsetDateTime.parse(requireNonBlank(body, "handedOverAt", 64)).toInstant();
        long expectedTicketVersion = requirePositiveLong(body, "expectedTicketVersion");

        classroomRepository.findByRoomId(roomId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "教室不存在: " + roomId));

        // 按 ticketNo 唯一登记（TC-E-008 + R08：范围冲突或过时 expectedTicketVersion 返 40901，一致则沿用原工单）
        Optional<NoticeErrorHandoverEntity> existingTicket = handoverRepository.findByTicketNo(ticketNo);
        if (existingTicket.isPresent()) {
            NoticeErrorHandoverEntity old = existingTicket.get();
            boolean sameScope = old.getRoomId().equals(roomId)
                    && old.getTargetDate().equals(date)
                    && old.getPeriodPair().equals(periodPair);
            if (!sameScope || expectedTicketVersion < old.getExpectedTicketVersion()) {
                throw new BizException(ErrorCode.CONFLICT,
                        "重复移交工单与既有范围或 expectedTicketVersion 冲突: " + ticketNo);
            }
            if (expectedTicketVersion > old.getExpectedTicketVersion()) {
                Map<String, Object> before = buildHandoverReceipt(old);
                old.setExpectedTicketVersion(expectedTicketVersion);
                old.setUpdatedAt(Instant.now());
                old = handoverRepository.saveAndFlush(old);
                Map<String, Object> updated = buildHandoverReceipt(old);
                writeAudit("HANDOVER", "UPDATE_HANDOVER_TICKET_VERSION", "HANDOVER",
                        ticketNo, ticketNo, before, updated, principal);
                idempotencyStore.saveRecord(principal.operatorId(), endpoint, idempotencyKey, requestHash, updated);
                return updated;
            }
            Map<String, Object> reused = buildHandoverReceipt(old);
            idempotencyStore.saveRecord(principal.operatorId(), endpoint, idempotencyKey, requestHash, reused);
            return reused;
        }

        Instant now = Instant.now();
        NoticeErrorHandoverEntity entity = new NoticeErrorHandoverEntity();
        entity.setHandoverId("HO-" + UUID.randomUUID().toString().substring(0, 12).toUpperCase());
        entity.setTicketNo(ticketNo);
        entity.setRoomId(roomId);
        entity.setTargetDate(date);
        entity.setPeriodPair(periodPair);
        entity.setOrigNoticeVersion(origNoticeVersion);
        entity.setExpectedTicketVersion(expectedTicketVersion);
        entity.setEvidenceSummary(evidenceSummary);
        entity.setHandedOverBy(handedOverBy);
        entity.setHandedOverAt(handedOverAt);
        entity.setStatus("RECEIVED");
        entity.setVersion(1L);
        entity.setCreatedAt(now);
        entity.setUpdatedAt(now);
        handoverRepository.saveAndFlush(entity);

        Map<String, Object> response = buildHandoverReceipt(entity);
        writeAudit("HANDOVER", "RECEIVE_NOTICE_HANDOVER", "HANDOVER", ticketNo, ticketNo, null, response, principal);
        idempotencyStore.saveRecord(principal.operatorId(), endpoint, idempotencyKey, requestHash, response);
        return response;
    }

    /**
     * A-API-24：公告错误线索签收处置与回执登记（仅 RESOURCE_ADMIN）。
     */
    @Transactional(rollbackFor = Exception.class)
    @SuppressWarnings("unchecked")
    public Map<String, Object> resolveNoticeHandover(String ticketNo,
                                                     Map<String, Object> body,
                                                     String idempotencyKey) {
        AuthContext.Principal principal = requireAdmin();
        requireIdempotencyKey(idempotencyKey);

        String endpoint = "POST:/api/v1/resource/notice-handovers/" + ticketNo + "/resolve";
        String requestHash = hashObject(body);
        Optional<Map> existing = idempotencyStore.findExisting(
                principal.operatorId(), endpoint, idempotencyKey, requestHash, Map.class);
        if (existing.isPresent()) {
            return existing.get();
        }

        rejectUnknownKeys(body, RESOLVE_HANDOVER_FIELDS);
        long expectedVersion = requirePositiveLong(body, "version");
        String status = requireNonBlank(body, "status", 24);
        if (!RESOLVE_STATUSES.contains(status)) {
            throw new BizException(ErrorCode.BAD_REQUEST, "status 必须为 CORRECTED 或 CLOSED_NO_CHANGE");
        }
        if (!body.containsKey("correctedNoticeVersion")) {
            throw new BizException(ErrorCode.BAD_REQUEST, "缺少必填字段 correctedNoticeVersion（可为 null）");
        }
        String correctedNoticeVersion = optionalString(body, "correctedNoticeVersion", 36);
        if ("CORRECTED".equals(status) && (correctedNoticeVersion == null || correctedNoticeVersion.isBlank())) {
            throw new BizException(ErrorCode.BAD_REQUEST, "status=CORRECTED 时必须提供 correctedNoticeVersion");
        }
        String conclusion = requireNonBlank(body, "conclusion", 1024);

        NoticeErrorHandoverEntity entity = handoverRepository.findByTicketNo(ticketNo)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "移交工单不存在: " + ticketNo));
        if (RESOLVE_STATUSES.contains(entity.getStatus())) {
            throw new BizException(ErrorCode.CONFLICT, "移交工单已终态处置（" + entity.getStatus() + "），禁止重复处置");
        }
        if (!Long.valueOf(expectedVersion).equals(entity.getVersion())) {
            throw new BizException(ErrorCode.CONFLICT,
                    "移交工单版本冲突，期望 version=" + expectedVersion + "，当前 version=" + entity.getVersion());
        }
        if ("CORRECTED".equals(status)) {
            correctedNoticeVersion = verifyCorrectedNoticeMatchesHandover(correctedNoticeVersion, entity);
        }

        Map<String, Object> before = Map.of("status", entity.getStatus(), "version", entity.getVersion());
        Instant now = Instant.now();
        entity.setStatus(status);
        entity.setReceiverId(principal.operatorId());
        if (entity.getReceivedAt() == null) {
            entity.setReceivedAt(now);
        }
        entity.setCorrectedNoticeVersion(correctedNoticeVersion);
        entity.setResolutionConclusion(conclusion);
        entity.setResolvedAt(now);
        entity.setUpdatedAt(now);
        NoticeErrorHandoverEntity saved = handoverRepository.saveAndFlush(entity);

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("handoverId", saved.getHandoverId());
        response.put("ticketNo", saved.getTicketNo());
        response.put("status", saved.getStatus());
        response.put("receiverId", saved.getReceiverId());
        response.put("correctedNoticeVersion", saved.getCorrectedNoticeVersion());
        response.put("resolvedAt", toIso(saved.getResolvedAt()));

        writeAudit("HANDOVER", "RESOLVE_NOTICE_HANDOVER", "HANDOVER", ticketNo, ticketNo, before, response, principal);
        idempotencyStore.saveRecord(principal.operatorId(), endpoint, idempotencyKey, requestHash, response);
        return response;
    }

    private String verifyCorrectedNoticeMatchesHandover(String correctedNoticeVersion,
                                                        NoticeErrorHandoverEntity ticket) {
        String trimmedVersion = correctedNoticeVersion.trim();
        // 版本列在 MySQL 中为 utf8mb4_0900_ai_ci（不区分大小写）；按忽略大小写解析到公告记录，
        // 再按记录主键判断是否为同一条公告，避免仅改变大小写绕过“拒绝原版本”的校验。
        NoticeEntity notice = noticeRepository.findByNoticeVersionIgnoreCase(trimmedVersion)
                .orElseThrow(() -> new BizException(ErrorCode.BAD_REQUEST,
                        "correctedNoticeVersion 对应公告版本不存在: " + trimmedVersion));
        String origNoticeVersion = ticket.getOrigNoticeVersion();
        if (origNoticeVersion != null && !origNoticeVersion.isBlank()) {
            String trimmedOrig = origNoticeVersion.trim();
            Optional<NoticeEntity> origNotice = noticeRepository.findByNoticeVersionIgnoreCase(trimmedOrig);
            boolean sameNotice = origNotice.isPresent()
                    && origNotice.get().getId() != null
                    && origNotice.get().getId().equals(notice.getId());
            boolean sameVersion = trimmedOrig.equalsIgnoreCase(trimmedVersion)
                    || trimmedOrig.equalsIgnoreCase(notice.getNoticeVersion());
            if (sameNotice || sameVersion) {
                throw new BizException(ErrorCode.BAD_REQUEST,
                        "correctedNoticeVersion 不能与被报错的原公告版本(" + trimmedVersion
                                + ")相同，无须更正请使用 CLOSED_NO_CHANGE");
            }
        }
        if (!"PUBLISHED".equals(notice.getStatus())) {
            throw new BizException(ErrorCode.BAD_REQUEST,
                    "correctedNoticeVersion 必须对应已核验发布(PUBLISHED)的公告，当前状态=" + notice.getStatus());
        }
        ClassroomEntity room = classroomRepository.findByRoomId(ticket.getRoomId())
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "工单关联教室不存在: " + ticket.getRoomId()));
        BuildingEntity building = buildingRepository.findByBuildingId(room.getBuildingId()).orElse(null);

        boolean campusMatch = (building == null) || building.getCampus().equals(notice.getCampus());
        boolean scopeMatch = campusMatch
                && room.getBuildingId().equals(notice.getBuildingId())
                && room.getVenueCategory().equals(notice.getVenueCategory())
                && ticket.getTargetDate().equals(notice.getTargetDate())
                && ticket.getPeriodPair().equals(notice.getPeriodPair());
        if (!scopeMatch) {
            throw new BizException(ErrorCode.BAD_REQUEST,
                    "correctedNoticeVersion(" + trimmedVersion + ") 适用范围与工单(" + ticket.getRoomId()
                            + "/" + ticket.getTargetDate() + "/" + ticket.getPeriodPair() + ")不匹配");
        }
        // 落盘并返回数据库记录的正式版本号，避免前端大小写差异导致后续按版本号对账不一致。
        return notice.getNoticeVersion();
    }

    private Map<String, Object> buildHandoverReceipt(NoticeErrorHandoverEntity entity) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("handoverId", entity.getHandoverId());
        m.put("ticketNo", entity.getTicketNo());
        m.put("status", entity.getStatus());
        m.put("createdAt", toIso(entity.getCreatedAt()));
        return m;
    }

    private Map<String, Object> toOpeningRuleData(OpeningRuleEntity e) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("ruleVersion", e.getRuleVersion());
        m.put("versionSeq", e.getVersionSeq());
        m.put("baseVersion", e.getBaseVersion());
        m.put("isCurrent", e.isCurrent());
        m.put("reviewTimeoutMinutes", e.getReviewTimeoutMinutes());
        m.put("prefetchHourLocal", e.getPrefetchHourLocal());
        m.put("slotMapping", readJsonObject(e.getSlotMappingJson()));
        m.put("validityPolicy", readJsonObject(e.getValidityPolicyJson()));
        m.put("disablePolicy", readJsonObject(e.getDisablePolicyJson()));
        m.put("changeReason", e.getChangeReason());
        m.put("effectiveAt", toIso(e.getEffectiveAt()));
        return m;
    }

    private AuthContext.Principal requireAdmin() {
        return requireRole(Set.of("RESOURCE_ADMIN"), "仅 RESOURCE_ADMIN 可执行该操作");
    }

    private AuthContext.Principal requireRole(Set<String> roles, String msg) {
        AuthContext.Principal principal = AuthContext.get();
        if (principal == null || !principal.hasAnyRole(roles)) {
            throw new BizException(ErrorCode.FORBIDDEN, msg);
        }
        return principal;
    }

    private static void requireIdempotencyKey(String key) {
        if (key == null || key.isBlank()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "缺少必填请求头 Idempotency-Key");
        }
    }

    private static void rejectUnknownKeys(Map<String, Object> body, Set<String> allowedKeys) {
        if (body == null) {
            throw new BizException(ErrorCode.BAD_REQUEST, "请求体不能为空");
        }
        for (String key : body.keySet()) {
            if (!allowedKeys.contains(key)) {
                throw new BizException(ErrorCode.BAD_REQUEST, "请求体包含契约未定义字段: " + key);
            }
        }
    }

    private static String optionalString(Map<String, Object> body, String key, int maxLen) {
        Object v = body.get(key);
        if (v == null) {
            return null;
        }
        if (!(v instanceof String s)) {
            throw new BizException(ErrorCode.BAD_REQUEST, "字段必须为字符串或 null: " + key);
        }
        String trimmed = s.trim();
        if (trimmed.length() > maxLen) {
            throw new BizException(ErrorCode.BAD_REQUEST, key + " 长度不能超过 " + maxLen);
        }
        return trimmed;
    }

    private static String requireNonBlank(Map<String, Object> body, String key, int maxLen) {
        Object v = body.get(key);
        if (!(v instanceof String s) || s.isBlank()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "字段必须为非空字符串: " + key);
        }
        String trimmed = s.trim();
        if (trimmed.length() > maxLen) {
            throw new BizException(ErrorCode.BAD_REQUEST, key + " 长度不能超过 " + maxLen);
        }
        return trimmed;
    }

    private static int requireIntRange(Map<String, Object> body, String key, int min, int max) {
        Object v = body.get(key);
        if (!(v instanceof Integer || v instanceof Long || v instanceof Short)) {
            throw new BizException(ErrorCode.BAD_REQUEST, "字段必须为整数: " + key);
        }
        long val = ((Number) v).longValue();
        if (val < min || val > max) {
            throw new BizException(ErrorCode.BAD_REQUEST, key + " 必须在 " + min + " 到 " + max + " 之间");
        }
        return (int) val;
    }

    private static long requirePositiveLong(Map<String, Object> body, String key) {
        Object v = body.get(key);
        if (!(v instanceof Integer || v instanceof Long || v instanceof Short)) {
            throw new BizException(ErrorCode.BAD_REQUEST, "字段必须为正整数: " + key);
        }
        long val = ((Number) v).longValue();
        if (val < 1) {
            throw new BizException(ErrorCode.BAD_REQUEST, "字段必须为正整数: " + key);
        }
        return val;
    }

    private static boolean requireBoolean(Map<String, Object> body, String key) {
        Object v = body.get(key);
        if (!(v instanceof Boolean b)) {
            throw new BizException(ErrorCode.BAD_REQUEST, "字段必须为布尔值: " + key);
        }
        return b;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> requireObject(Map<String, Object> body, String key) {
        Object v = body.get(key);
        if (!(v instanceof Map<?, ?> m)) {
            throw new BizException(ErrorCode.BAD_REQUEST, "字段必须为 JSON 对象: " + key);
        }
        return (Map<String, Object>) m;
    }

    private void writeAudit(String category, String action, String targetType, String targetId,
                            String ticketNo, Object beforeObj, Object afterObj, AuthContext.Principal principal) {
        ResourceAuditLogEntity log = new ResourceAuditLogEntity();
        log.setAuditId(UUID.randomUUID().toString());
        log.setEventCategory(category);
        log.setActionType(action);
        log.setTargetType(targetType);
        log.setTargetId(targetId);
        log.setTicketNo(ticketNo);
        log.setBeforeSnapshot(beforeObj == null ? null : writeJson(beforeObj));
        log.setAfterSnapshot(afterObj == null ? null : writeJson(afterObj));
        log.setResultCode(0);
        log.setOperatorId(principal.operatorId());
        log.setOperatorRole(principal.role());
        log.setTraceId(principal.traceId() != null ? principal.traceId() : UUID.randomUUID().toString());
        log.setClientIp(principal.clientIp());
        log.setCreatedAt(Instant.now());
        auditLogRepository.save(log);
    }

    private String writeJson(Object obj) {
        try {
            return objectMapper.writeValueAsString(obj);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("序列化 JSON 失败", e);
        }
    }

    private Map<String, Object> readJsonObject(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readValue(json, new TypeReference<>() {});
        } catch (JsonProcessingException e) {
            return Map.of("raw", json);
        }
    }

    private String hashObject(Object obj) {
        return idempotencyStore.canonicalHash(obj);
    }

    private static String toIso(Instant instant) {
        return ApiTimeFormat.format(instant);
    }
}
