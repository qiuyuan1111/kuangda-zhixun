package cn.edu.cumt.campus.resource.application;

import cn.edu.cumt.campus.resource.domain.exception.BizException;
import cn.edu.cumt.campus.resource.domain.exception.ErrorCode;
import cn.edu.cumt.campus.resource.domain.model.ApiTimeFormat;
import cn.edu.cumt.campus.resource.domain.policy.EligibilityPolicy;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.BuildingEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.ClassroomEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.CollectionTaskEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.NoticeEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.NoticeScopeStateEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.OpeningRuleEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.BuildingRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.ClassroomRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.CollectionTaskRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.NoticeRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.NoticeScopeStateRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.OpeningRuleRepository;
import cn.edu.cumt.campus.resource.infrastructure.security.AuthContext;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

/**
 * 面向模块 E（FR-E-009）的只读健康巡检用例（A-API-29 ~ A-API-30）：
 * 仅允许 SERVICE_E 服务身份调用，严格只读零写入，绝不暴露原件、备注、幂等键、URL 或凭据。
 */
@Service
public class ResourceHealthPatrolUseCase {

    private static final Logger log = LoggerFactory.getLogger(ResourceHealthPatrolUseCase.class);
    private static final ZoneId CAMPUS_ZONE = ZoneId.of("Asia/Shanghai");
    private static final String SERVICE_E_ROLE = "SERVICE_E";
    private static final int MIN_PAGE = 1;
    private static final int MAX_PAGE = 10000;
    private static final int MIN_PAGE_SIZE = 1;
    private static final int MAX_PAGE_SIZE = 100;
    private static final int MAX_BUILDING_ID_LEN = 16;
    private static final int MAX_ROOM_ID_LEN = 64;
    private static final int MAX_SLOT_LEN = 16;
    private static final int MAX_ERROR_REASON_LEN = 128;

    private static final List<String> DEFAULT_PERIOD_PAIRS =
            List.of("1-2", "3-4", "5-6", "7-8", "9-10");
    private static final Set<String> ALLOWED_TASK_STATUSES = Set.of(
            "SUCCESS", "FETCH_FAILED", "UPLOAD_FAILED", "RUNNING"
    );
    private static final Set<String> ALLOWED_SOURCE_STATUSES = Set.of(
            "VALID", "HISTORY_REUSED", "SOURCE_UNAVAILABLE", "NO_DATA", "EXPIRED"
    );
    private static final Set<String> SUCCESS_STAGES = Set.of("UPLOADED", "PARSED");

    private static final String STATUS_HEALTHY = "HEALTHY";
    private static final String STATUS_NOTICE_EXPIRED = "NOTICE_EXPIRED";
    private static final String STATUS_NOTICE_MISSING = "NOTICE_MISSING";
    private static final String STATUS_SOURCE_UNAVAILABLE = "SOURCE_UNAVAILABLE";
    private static final String STATUS_COLLECTION_FAILED = "COLLECTION_FAILED";

    private static final String TASK_STATUS_SUCCESS = "SUCCESS";
    private static final String TASK_STATUS_FETCH_FAILED = "FETCH_FAILED";
    private static final String TASK_STATUS_UPLOAD_FAILED = "UPLOAD_FAILED";
    private static final String TASK_STATUS_RUNNING = "RUNNING";

    private static final String REASON_SOURCE_UNAVAILABLE = "数据源采集失败，当前无可用公告";
    private static final String REASON_EXPIRED = "公告已超过有效期";
    private static final String REASON_HISTORY_REUSED = "沿用历史有效公告";
    private static final String REASON_PENDING_ONLY = "存在待审核公告，尚未发布";
    private static final String REASON_MISSING = "当前日期与节次暂无已发布有效公告";
    private static final String REASON_TASK_FALLBACK = "采集任务执行异常，请核查日志";

    private static final Pattern URL_PATTERN = Pattern.compile("https?://\\S+");
    private static final Pattern SECRET_PATTERN = Pattern.compile(
            "(?i)(bearer|cookie|token|password|passwd|secret|authorization|api[_-]?key)"
                    + "\\s*[:=]?\\s*\\S+"
    );
    private static final Pattern WIN_PATH_PATTERN = Pattern.compile("[A-Za-z]:\\\\[^\\s,;]+");
    private static final Pattern UNIX_PATH_PATTERN =
            Pattern.compile("/(?:app|home|var|tmp|data|etc|opt)/[^\\s,;]+");
    private static final Pattern STACK_PATTERN = Pattern.compile(
            "(?i)(exception|stacktrace|at\\s+[a-z0-9_.]+\\([^)]*\\)|caused\\s+by:)"
    );

    private static final Map<String, String> KNOWN_ERROR_REASONS = Map.of(
            "JWXT_AUTH_EXPIRED", "教务采集会话已过期",
            "JWXT_TIMEOUT", "教务数据源请求超时",
            "JWXT_UNAVAILABLE", "教务数据源暂时不可用",
            "FETCH_TIMEOUT", "教务数据源请求超时",
            "FETCH_FAILED", "教务取数阶段失败",
            "UPLOAD_FAILED", "采集文件上传阶段失败",
            "UPLOAD_TIMEOUT", "采集文件上传超时",
            "PARSE_FAILED", "采集结果解析失败"
    );

    private final BuildingRepository buildingRepository;
    private final ClassroomRepository classroomRepository;
    private final NoticeScopeStateRepository scopeStateRepository;
    private final NoticeRepository noticeRepository;
    private final CollectionTaskRepository taskRepository;
    private final OpeningRuleRepository openingRuleRepository;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    /**
     * 构造默认使用系统 UTC 时钟的 {@link ResourceHealthPatrolUseCase} 实例。
     */
    @Autowired
    public ResourceHealthPatrolUseCase(BuildingRepository buildingRepository,
                                       ClassroomRepository classroomRepository,
                                       NoticeScopeStateRepository scopeStateRepository,
                                       NoticeRepository noticeRepository,
                                       CollectionTaskRepository taskRepository,
                                       OpeningRuleRepository openingRuleRepository,
                                       ObjectMapper objectMapper) {
        this(buildingRepository, classroomRepository, scopeStateRepository, noticeRepository,
                taskRepository, openingRuleRepository, objectMapper, Clock.systemUTC());
    }

    /**
     * 构造可注入时钟的 {@link ResourceHealthPatrolUseCase} 实例（用于测试）。
     */
    public ResourceHealthPatrolUseCase(BuildingRepository buildingRepository,
                                       ClassroomRepository classroomRepository,
                                       NoticeScopeStateRepository scopeStateRepository,
                                       NoticeRepository noticeRepository,
                                       CollectionTaskRepository taskRepository,
                                       OpeningRuleRepository openingRuleRepository,
                                       ObjectMapper objectMapper,
                                       Clock clock) {
        this.buildingRepository = buildingRepository;
        this.classroomRepository = classroomRepository;
        this.scopeStateRepository = scopeStateRepository;
        this.noticeRepository = noticeRepository;
        this.taskRepository = taskRepository;
        this.openingRuleRepository = openingRuleRepository;
        this.objectMapper = objectMapper;
        this.clock = clock;
    }

    /**
     * A-API-29：按教室与时段只读巡检公告健康状态（仅 SERVICE_E）。
     */
    @Transactional(readOnly = true)
    public Map<String, Object> listNoticeHealth(LocalDate date,
                                                String slot,
                                                String buildingId,
                                                String roomId,
                                                int page,
                                                int pageSize) {
        requireServiceE();
        validatePaging(page, pageSize);

        String filterBuilding = normalizeOptional(buildingId, MAX_BUILDING_ID_LEN, "buildingId");
        String filterRoom = normalizeOptional(roomId, MAX_ROOM_ID_LEN, "roomId");
        String rawSlot = normalizeOptional(slot, MAX_SLOT_LEN, "slot");

        LocalDate effectiveDate = date != null ? date : LocalDate.now(CAMPUS_ZONE);
        RuleSlotMetadata slotMeta = loadRuleSlotMetadata();
        List<String> targetPairs = rawSlot != null
                ? List.of(EligibilityPolicy.mapSlotToPeriodPair(rawSlot, slotMeta.slotToPair()))
                : slotMeta.orderedPairs();

        Map<String, BuildingEntity> enabledBuildings = new HashMap<>();
        for (BuildingEntity building : buildingRepository.findByEnabledTrue()) {
            enabledBuildings.put(building.getBuildingId(), building);
        }

        List<ClassroomEntity> roomCandidates = filterBuilding != null
                ? classroomRepository.findByBuildingIdAndEnabledTrue(filterBuilding)
                : classroomRepository.findByEnabledTrue();
        List<ClassroomEntity> classrooms = roomCandidates.stream()
                .filter(room -> enabledBuildings.containsKey(room.getBuildingId()))
                .filter(room -> filterRoom == null || filterRoom.equals(room.getRoomId()))
                .sorted(Comparator.comparing(ClassroomEntity::getBuildingId)
                        .thenComparing(ClassroomEntity::getRoomId))
                .toList();

        Map<String, NoticeScopeStateEntity> scopeStateMap = new HashMap<>();
        for (NoticeScopeStateEntity state
                : scopeStateRepository.findByTargetDateAndPeriodPairIn(effectiveDate, targetPairs)) {
            String key = scopeKey(state.getCampus(), state.getBuildingId(),
                    state.getVenueCategory(), state.getPeriodPair());
            scopeStateMap.put(key, state);
        }

        Map<String, NoticeEntity> noticesById = new HashMap<>();
        Map<String, NoticeEntity> latestPublishedByScope = new HashMap<>();
        Set<String> pendingScopes = new LinkedHashSet<>();
        for (NoticeEntity notice
                : noticeRepository.findByTargetDateAndPeriodPairIn(effectiveDate, targetPairs)) {
            noticesById.put(notice.getNoticeId(), notice);
            String key = scopeKey(notice.getCampus(), notice.getBuildingId(),
                    notice.getVenueCategory(), notice.getPeriodPair());
            if ("PENDING_REVIEW".equals(notice.getStatus())) {
                pendingScopes.add(key);
            } else if ("PUBLISHED".equals(notice.getStatus())) {
                NoticeEntity prev = latestPublishedByScope.get(key);
                if (prev == null || isNewerNotice(notice, prev)) {
                    latestPublishedByScope.put(key, notice);
                }
            }
        }

        Instant now = clock.instant();
        List<Map<String, Object>> allItems = new ArrayList<>();
        for (ClassroomEntity room : classrooms) {
            BuildingEntity building = enabledBuildings.get(room.getBuildingId());
            for (String periodPair : targetPairs) {
                String key = scopeKey(building.getCampus(), room.getBuildingId(),
                        room.getVenueCategory(), periodPair);
                NoticeScopeStateEntity state = scopeStateMap.get(key);
                NoticeEntity activeNotice = resolveActiveNotice(
                        state, noticesById, latestPublishedByScope.get(key));
                boolean hasPending = pendingScopes.contains(key);
                List<String> slots = resolveSlots(periodPair, slotMeta.pairToSlots());
                allItems.add(evaluateNoticeHealthItem(
                        room, effectiveDate, periodPair, slots, state, activeNotice, hasPending, now));
            }
        }

        Map<String, Object> result = paginate(allItems, page, pageSize);
        result.put("checkedAt", formatInstant(now));
        return result;
    }

    /**
     * A-API-30：只读巡检脱敏采集任务健康状态（仅 SERVICE_E）。
     */
    @Transactional(readOnly = true)
    public Map<String, Object> listCollectionTaskHealth(LocalDate date,
                                                        LocalDate from,
                                                        LocalDate to,
                                                        String buildingId,
                                                        String status,
                                                        boolean latestOnly,
                                                        int page,
                                                        int pageSize) {
        requireServiceE();
        validatePaging(page, pageSize);
        if (from != null && to != null && from.isAfter(to)) {
            throw new BizException(ErrorCode.BAD_REQUEST, "from 不能晚于 to");
        }

        String filterBuilding = normalizeOptional(buildingId, MAX_BUILDING_ID_LEN, "buildingId");
        String filterStatus = normalizeOptionalUpper(status);
        if (filterStatus != null && !ALLOWED_TASK_STATUSES.contains(filterStatus)) {
            throw new BizException(ErrorCode.BAD_REQUEST, "不支持的采集任务状态筛选: " + status);
        }

        List<CollectionTaskEntity> scopedTasks = queryTasksByDateBounds(date, from, to);

        List<CollectionTaskEntity> filtered = scopedTasks.stream()
                .filter(t -> filterBuilding == null || filterBuilding.equals(t.getBuildingId()))
                .sorted(Comparator.comparing(CollectionTaskEntity::getUpdatedAt,
                                Comparator.nullsLast(Comparator.reverseOrder()))
                        .thenComparing(CollectionTaskEntity::getScheduledAt,
                                Comparator.nullsLast(Comparator.reverseOrder()))
                        .thenComparing(CollectionTaskEntity::getId,
                                Comparator.nullsLast(Comparator.reverseOrder())))
                .toList();

        List<CollectionTaskEntity> selected;
        if (latestOnly) {
            Map<String, CollectionTaskEntity> latestMap = new LinkedHashMap<>();
            for (CollectionTaskEntity task : filtered) {
                String scope = task.getTargetDate() + "|" + task.getBuildingId()
                        + "|" + task.getPeriodPair();
                latestMap.putIfAbsent(scope, task);
            }
            selected = new ArrayList<>(latestMap.values());
        } else {
            selected = filtered;
        }

        List<CollectionTaskEntity> matchedTasks = new ArrayList<>();
        Set<String> buildingIds = new LinkedHashSet<>();
        for (CollectionTaskEntity task : selected) {
            String mappedStatus = mapStageToStatus(task.getStage());
            if (filterStatus != null && !filterStatus.equals(mappedStatus)) {
                continue;
            }
            matchedTasks.add(task);
            buildingIds.add(task.getBuildingId());
        }

        Map<String, Instant> lastSuccessByScope = buildingIds.isEmpty()
                ? Map.of()
                : computeLastSuccessByScope(
                        taskRepository.findByBuildingIdInAndStageIn(buildingIds, SUCCESS_STAGES));

        List<Map<String, Object>> itemsAll = new ArrayList<>(matchedTasks.size());
        for (CollectionTaskEntity task : matchedTasks) {
            String mappedStatus = mapStageToStatus(task.getStage());
            String scope = task.getBuildingId() + "|" + task.getPeriodPair();
            itemsAll.add(toTaskHealthItem(task, mappedStatus, lastSuccessByScope.get(scope)));
        }

        Map<String, Object> result = paginate(itemsAll, page, pageSize);
        result.put("checkedAt", formatInstant(clock.instant()));
        return result;
    }

    private Map<String, Object> evaluateNoticeHealthItem(ClassroomEntity room,
                                                         LocalDate targetDate,
                                                         String periodPair,
                                                         List<String> slots,
                                                         NoticeScopeStateEntity state,
                                                         NoticeEntity activeNotice,
                                                         boolean hasPending,
                                                         Instant now) {
        String stateStatus = normalizeSourceStatus(state != null ? state.getSourceStatus() : null);

        String healthStatus;
        boolean hasValidNotice;
        boolean expired;
        String sourceStatus;
        String noticeId = null;
        String noticeVersion = null;
        Instant publishedAt = null;
        Instant validFrom = null;
        Instant validTo = null;
        Instant lastValidAt = null;
        Instant updatedAt = state != null ? state.getUpdatedAt() : null;
        String reason;

        if (STATUS_SOURCE_UNAVAILABLE.equals(stateStatus)) {
            healthStatus = STATUS_SOURCE_UNAVAILABLE;
            hasValidNotice = false;
            expired = false;
            sourceStatus = STATUS_SOURCE_UNAVAILABLE;
            reason = REASON_SOURCE_UNAVAILABLE;
        } else if (activeNotice != null) {
            noticeId = activeNotice.getNoticeId();
            noticeVersion = state != null && state.getActiveNoticeVersion() != null
                    && !state.getActiveNoticeVersion().isBlank()
                    ? state.getActiveNoticeVersion()
                    : activeNotice.getNoticeVersion();
            validFrom = state != null && state.getActiveValidFrom() != null
                    ? state.getActiveValidFrom() : activeNotice.getValidFrom();
            validTo = state != null && state.getActiveValidTo() != null
                    ? state.getActiveValidTo() : activeNotice.getValidTo();
            publishedAt = activeNotice.getReviewedAt() != null
                    ? activeNotice.getReviewedAt() : activeNotice.getCapturedAt();
            updatedAt = latestInstant(updatedAt, activeNotice.getUpdatedAt());

            boolean isExpired = (validTo != null && now.isAfter(validTo))
                    || "EXPIRED".equals(stateStatus);
            if (isExpired) {
                healthStatus = STATUS_NOTICE_EXPIRED;
                hasValidNotice = false;
                expired = true;
                sourceStatus = "EXPIRED";
                lastValidAt = validTo;
                reason = REASON_EXPIRED;
            } else {
                healthStatus = STATUS_HEALTHY;
                hasValidNotice = true;
                expired = false;
                sourceStatus = "HISTORY_REUSED".equals(stateStatus) ? "HISTORY_REUSED" : "VALID";
                lastValidAt = latestInstant(publishedAt, updatedAt);
                reason = "HISTORY_REUSED".equals(sourceStatus) ? REASON_HISTORY_REUSED : null;
            }
        } else {
            healthStatus = STATUS_NOTICE_MISSING;
            hasValidNotice = false;
            expired = false;
            sourceStatus = state != null ? stateStatus : "NO_DATA";
            reason = hasPending ? REASON_PENDING_ONLY : REASON_MISSING;
        }

        Map<String, Object> item = new LinkedHashMap<>();
        item.put("roomId", room.getRoomId());
        item.put("buildingId", room.getBuildingId());
        item.put("date", targetDate.toString());
        item.put("periodPair", periodPair);
        item.put("slots", slots);
        item.put("healthStatus", healthStatus);
        item.put("hasValidNotice", hasValidNotice);
        item.put("expired", expired);
        item.put("sourceStatus", sourceStatus);
        item.put("noticeId", noticeId);
        item.put("noticeVersion", noticeVersion);
        item.put("publishedAt", formatInstant(publishedAt));
        item.put("validFrom", formatInstant(validFrom));
        item.put("validTo", formatInstant(validTo));
        item.put("lastValidAt", formatInstant(lastValidAt));
        item.put("updatedAt", formatInstant(updatedAt));
        item.put("reason", reason);
        return item;
    }

    private Map<String, Object> toTaskHealthItem(CollectionTaskEntity task,
                                                 String status,
                                                 Instant lastSuccessAt) {
        boolean failed = TASK_STATUS_FETCH_FAILED.equals(status)
                || TASK_STATUS_UPLOAD_FAILED.equals(status);
        String healthStatus = failed ? STATUS_COLLECTION_FAILED : STATUS_HEALTHY;
        Instant completedAt = resolveCompletedAt(task, status);
        String errorCode = failed ? task.getLastErrorCode() : null;
        String errorReason = failed
                ? sanitizeErrorReason(task.getLastErrorCode(), task.getLastErrorMsg())
                : null;

        Map<String, Object> item = new LinkedHashMap<>();
        item.put("taskId", task.getTaskId());
        item.put("roundId", task.getRoundId());
        item.put("targetDate", task.getTargetDate().toString());
        item.put("buildingId", task.getBuildingId());
        item.put("periodPair", task.getPeriodPair());
        item.put("sourceType", task.getSourceType());
        item.put("stage", task.getStage());
        item.put("status", status);
        item.put("healthStatus", healthStatus);
        item.put("fallbackStrategy", task.getFallbackStrategy());
        item.put("fetchAttemptCount", task.getFetchAttemptCount());
        item.put("uploadAttemptCount", task.getUploadAttemptCount());
        item.put("scheduledAt", formatInstant(task.getScheduledAt()));
        item.put("updatedAt", formatInstant(task.getUpdatedAt()));
        item.put("completedAt", formatInstant(completedAt));
        item.put("lastSuccessAt", formatInstant(lastSuccessAt));
        item.put("errorCode", errorCode);
        item.put("errorReason", errorReason);
        return item;
    }

    private List<CollectionTaskEntity> queryTasksByDateBounds(LocalDate date,
                                                              LocalDate from,
                                                              LocalDate to) {
        if (date != null) {
            if ((from != null && date.isBefore(from)) || (to != null && date.isAfter(to))) {
                return List.of();
            }
            return taskRepository.findAllByTargetDate(date);
        }
        if (from != null && to != null) {
            return taskRepository
                    .findAllByTargetDateGreaterThanEqualAndTargetDateLessThanEqual(from, to);
        }
        if (from != null) {
            return taskRepository.findAllByTargetDateGreaterThanEqual(from);
        }
        if (to != null) {
            return taskRepository.findAllByTargetDateLessThanEqual(to);
        }
        return taskRepository.findAll();
    }

    private Map<String, Instant> computeLastSuccessByScope(List<CollectionTaskEntity> tasks) {
        Map<String, Instant> result = new HashMap<>();
        for (CollectionTaskEntity task : tasks) {
            if (!TASK_STATUS_SUCCESS.equals(mapStageToStatus(task.getStage()))) {
                continue;
            }
            Instant successTime = latestInstant(task.getUploadFinishedAt(), task.getUpdatedAt());
            if (successTime == null) {
                continue;
            }
            String scope = task.getBuildingId() + "|" + task.getPeriodPair();
            Instant prev = result.get(scope);
            if (prev == null || successTime.isAfter(prev)) {
                result.put(scope, successTime);
            }
        }
        return result;
    }

    private static Instant resolveCompletedAt(CollectionTaskEntity task, String status) {
        if (TASK_STATUS_SUCCESS.equals(status) || TASK_STATUS_UPLOAD_FAILED.equals(status)) {
            return latestInstant(task.getUploadFinishedAt(), task.getFetchFinishedAt());
        }
        if (TASK_STATUS_FETCH_FAILED.equals(status)) {
            return task.getFetchFinishedAt();
        }
        return null;
    }

    private static String mapStageToStatus(String stage) {
        if ("UPLOADED".equals(stage) || "PARSED".equals(stage)) {
            return TASK_STATUS_SUCCESS;
        }
        if ("FETCH_FAILED".equals(stage)) {
            return TASK_STATUS_FETCH_FAILED;
        }
        if ("UPLOAD_FAILED".equals(stage)) {
            return TASK_STATUS_UPLOAD_FAILED;
        }
        return TASK_STATUS_RUNNING;
    }

    private static String sanitizeErrorReason(String errorCode, String rawMsg) {
        if (errorCode != null) {
            String mapped = KNOWN_ERROR_REASONS.get(errorCode.trim().toUpperCase(Locale.ROOT));
            if (mapped != null) {
                return mapped;
            }
        }
        if (rawMsg == null || rawMsg.isBlank()) {
            return REASON_TASK_FALLBACK;
        }
        String sanitized = URL_PATTERN.matcher(rawMsg).replaceAll("");
        sanitized = SECRET_PATTERN.matcher(sanitized).replaceAll("");
        sanitized = WIN_PATH_PATTERN.matcher(sanitized).replaceAll("");
        sanitized = UNIX_PATH_PATTERN.matcher(sanitized).replaceAll("");
        sanitized = STACK_PATTERN.matcher(sanitized).replaceAll("");
        sanitized = sanitized.replaceAll("\\s+", " ").trim();
        sanitized = sanitized.replaceAll("^[:;,\\s-]+|[:;,\\s-]+$", "");
        if (sanitized.isBlank()) {
            return REASON_TASK_FALLBACK;
        }
        if (sanitized.length() > MAX_ERROR_REASON_LEN) {
            return sanitized.substring(0, MAX_ERROR_REASON_LEN);
        }
        return sanitized;
    }

    private static NoticeEntity resolveActiveNotice(NoticeScopeStateEntity state,
                                                    Map<String, NoticeEntity> noticesById,
                                                    NoticeEntity fallbackPublished) {
        if (state != null && state.getActiveNoticeId() != null
                && !state.getActiveNoticeId().isBlank()) {
            NoticeEntity linked = noticesById.get(state.getActiveNoticeId());
            if (linked != null && "PUBLISHED".equals(linked.getStatus())) {
                return linked;
            }
        }
        return fallbackPublished;
    }

    private static boolean isNewerNotice(NoticeEntity candidate, NoticeEntity current) {
        Instant cTime = latestInstant(candidate.getReviewedAt(), candidate.getUpdatedAt());
        Instant curTime = latestInstant(current.getReviewedAt(), current.getUpdatedAt());
        if (cTime != null && curTime != null) {
            int cmp = cTime.compareTo(curTime);
            if (cmp != 0) {
                return cmp > 0;
            }
        } else if (cTime != null) {
            return true;
        } else if (curTime != null) {
            return false;
        }
        return candidate.getNoticeId().compareTo(current.getNoticeId()) > 0;
    }

    private static String normalizeSourceStatus(String raw) {
        if (raw == null || raw.isBlank()) {
            return "NO_DATA";
        }
        String upper = raw.trim().toUpperCase(Locale.ROOT);
        return ALLOWED_SOURCE_STATUSES.contains(upper) ? upper : "NO_DATA";
    }

    private static String scopeKey(String campus, String buildingId,
                                   String venueCategory, String periodPair) {
        return campus + "|" + buildingId + "|" + venueCategory + "|" + periodPair;
    }

    private RuleSlotMetadata loadRuleSlotMetadata() {
        OpeningRuleEntity rule = openingRuleRepository
                .findFirstByCurrentTrueOrderByVersionSeqDesc().orElse(null);
        if (rule == null || rule.getSlotMappingJson() == null
                || rule.getSlotMappingJson().isBlank()) {
            return new RuleSlotMetadata(Map.of(), Map.of(), DEFAULT_PERIOD_PAIRS);
        }
        try {
            JsonNode root = objectMapper.readTree(rule.getSlotMappingJson());
            JsonNode doubleSlots = root.path("doubleSlots");
            if (!doubleSlots.isObject() || doubleSlots.isEmpty()) {
                return new RuleSlotMetadata(Map.of(), Map.of(), DEFAULT_PERIOD_PAIRS);
            }
            Map<String, String> slotToPair = new HashMap<>();
            Map<String, TreeSet<String>> pairToSlotSet = new LinkedHashMap<>();
            List<String> orderedPairs = new ArrayList<>();
            doubleSlots.fields().forEachRemaining(entry -> {
                String pair = entry.getKey().trim().toUpperCase(Locale.ROOT);
                orderedPairs.add(pair);
                slotToPair.put(pair, pair);
                TreeSet<String> slots = pairToSlotSet.computeIfAbsent(pair, k -> new TreeSet<>());
                JsonNode slotNodes = entry.getValue().path("slots");
                if (slotNodes.isArray()) {
                    for (JsonNode s : slotNodes) {
                        if (s.isTextual()) {
                            String code = s.asText().trim().toUpperCase(Locale.ROOT);
                            slotToPair.put(code, pair);
                            slots.add(code);
                        }
                    }
                }
            });
            orderedPairs.sort(Comparator.comparingInt(ResourceHealthPatrolUseCase::pairStartNo)
                    .thenComparing(Comparator.naturalOrder()));
            Map<String, List<String>> pairToSlots = new HashMap<>();
            for (Map.Entry<String, TreeSet<String>> entry : pairToSlotSet.entrySet()) {
                pairToSlots.put(entry.getKey(), new ArrayList<>(entry.getValue()));
            }
            return new RuleSlotMetadata(slotToPair, pairToSlots, orderedPairs);
        } catch (Exception ex) {
            log.warn("解析 opening_rule.slot_mapping_json 失败，回退默认双节段映射 ruleVersion={}",
                    rule.getRuleVersion(), ex);
            return new RuleSlotMetadata(Map.of(), Map.of(), DEFAULT_PERIOD_PAIRS);
        }
    }

    private static int pairStartNo(String pair) {
        int dash = pair.indexOf('-');
        String head = dash > 0 ? pair.substring(0, dash) : pair;
        try {
            return Integer.parseInt(head);
        } catch (NumberFormatException ex) {
            return Integer.MAX_VALUE;
        }
    }

    private static List<String> resolveSlots(String periodPair,
                                             Map<String, List<String>> pairToSlots) {
        List<String> fromRule = pairToSlots.get(periodPair);
        if (fromRule != null && !fromRule.isEmpty()) {
            return fromRule;
        }
        return switch (periodPair) {
            case "1-2" -> List.of("S1", "S2");
            case "3-4" -> List.of("S3", "S4");
            case "5-6" -> List.of("S5", "S6");
            case "7-8" -> List.of("S7", "S8");
            case "9-10" -> List.of("S9", "S10");
            case "11-12" -> List.of("S11", "S12");
            default -> List.of();
        };
    }

    private static Instant latestInstant(Instant a, Instant b) {
        if (a == null) {
            return b;
        }
        if (b == null) {
            return a;
        }
        return b.isAfter(a) ? b : a;
    }

    private static Map<String, Object> paginate(List<Map<String, Object>> all,
                                                int page, int pageSize) {
        long offset = (long) (page - 1) * pageSize;
        int from = offset >= all.size() ? all.size() : (int) offset;
        int to = (int) Math.min((long) from + pageSize, all.size());
        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("items", all.subList(from, to));
        resp.put("page", page);
        resp.put("pageSize", pageSize);
        resp.put("total", all.size());
        return resp;
    }

    private static void requireServiceE() {
        AuthContext.Principal principal = AuthContext.get();
        if (principal == null || !principal.hasRole(SERVICE_E_ROLE)) {
            throw new BizException(ErrorCode.FORBIDDEN,
                    "仅 SERVICE_E 可调用模块 A 健康巡检只读接口");
        }
    }

    private static void validatePaging(int page, int pageSize) {
        if (page < MIN_PAGE || page > MAX_PAGE) {
            throw new BizException(ErrorCode.BAD_REQUEST,
                    "page 必须在 " + MIN_PAGE + " 到 " + MAX_PAGE + " 之间");
        }
        if (pageSize < MIN_PAGE_SIZE || pageSize > MAX_PAGE_SIZE) {
            throw new BizException(ErrorCode.BAD_REQUEST,
                    "pageSize 必须在 " + MIN_PAGE_SIZE + " 到 " + MAX_PAGE_SIZE + " 之间");
        }
    }

    private static String normalizeOptional(String raw, int maxLen, String name) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String trimmed = raw.trim();
        if (trimmed.length() > maxLen) {
            throw new BizException(ErrorCode.BAD_REQUEST, name + " 长度不能超过 " + maxLen);
        }
        return trimmed;
    }

    private static String normalizeOptionalUpper(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return raw.trim().toUpperCase(Locale.ROOT);
    }

    private static String formatInstant(Instant instant) {
        return instant == null ? null : ApiTimeFormat.format(instant);
    }

    private record RuleSlotMetadata(
            Map<String, String> slotToPair,
            Map<String, List<String>> pairToSlots,
            List<String> orderedPairs
    ) {
    }
}
