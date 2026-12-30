package cn.edu.cumt.campus.resource.agent.application;

import cn.edu.cumt.campus.resource.domain.exception.BizException;
import cn.edu.cumt.campus.resource.domain.exception.ErrorCode;
import cn.edu.cumt.campus.resource.domain.model.ApiTimeFormat;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.BuildingEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.ClassroomEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.CollectionTaskEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.NoticeDetailEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.NoticeEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.NoticeScopeStateEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.SeatLayoutEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.BuildingRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.ClassroomRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.CollectionTaskRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.NoticeDetailRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.NoticeRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.NoticeScopeStateRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.SeatLayoutRepository;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 模块 A 智能体只读工具白名单注册表（Command + Registry 模式）。
 * 所有工具均只读查询真实仓储，绝不执行任何数据库写入或越权调用。
 */
@Component
public class AgentToolRegistry {

    public static final String TOOL_INSPECT_PENDING_QUEUE = "inspect_pending_queue";
    public static final String TOOL_DIAGNOSE_NOTICE_ANOMALIES = "diagnose_notice_anomalies";
    public static final String TOOL_ANALYZE_CAPACITY_DRIFT = "analyze_capacity_drift";
    public static final String TOOL_INSPECT_COLLECTION_HEALTH = "inspect_collection_health";
    public static final String TOOL_RESOLVE_CLASSROOM_CATALOG = "resolve_classroom_catalog";
    public static final String TOOL_PREVIEW_PUBLISH_IMPACT = "preview_publish_impact";

    public static final List<String> ALLOWED_TOOLS = List.of(
            TOOL_INSPECT_PENDING_QUEUE,
            TOOL_DIAGNOSE_NOTICE_ANOMALIES,
            TOOL_ANALYZE_CAPACITY_DRIFT,
            TOOL_INSPECT_COLLECTION_HEALTH,
            TOOL_RESOLVE_CLASSROOM_CATALOG,
            TOOL_PREVIEW_PUBLISH_IMPACT
    );

    private static final int DEFAULT_FALLBACK_SEAT_COUNT = 60;
    private static final Pattern ROOM_NO_PATTERN = Pattern.compile("([A-Ea-e]\\d{3})");
    private static final Pattern BUILDING_ID_PREFIX_PATTERN = Pattern.compile("^([A-Z]+\\d+)\\s*[-—_]");
    private static final Pattern BUILDING_HINT_PATTERN = Pattern.compile(
            "(?:博学楼\\s*([1-5])\\s*号楼|博\\s*([1-5一二三四五])|(?<![A-Za-z0-9])B([1-5])(?!\\d))"
    );

    private final NoticeRepository noticeRepository;
    private final NoticeDetailRepository detailRepository;
    private final BuildingRepository buildingRepository;
    private final ClassroomRepository classroomRepository;
    private final SeatLayoutRepository seatLayoutRepository;
    private final CollectionTaskRepository taskRepository;
    private final NoticeScopeStateRepository scopeStateRepository;

    public AgentToolRegistry(NoticeRepository noticeRepository,
                             NoticeDetailRepository detailRepository,
                             BuildingRepository buildingRepository,
                             ClassroomRepository classroomRepository,
                             SeatLayoutRepository seatLayoutRepository,
                             CollectionTaskRepository taskRepository,
                             NoticeScopeStateRepository scopeStateRepository) {
        this.noticeRepository = noticeRepository;
        this.detailRepository = detailRepository;
        this.buildingRepository = buildingRepository;
        this.classroomRepository = classroomRepository;
        this.seatLayoutRepository = seatLayoutRepository;
        this.taskRepository = taskRepository;
        this.scopeStateRepository = scopeStateRepository;
    }

    public List<String> allowedTools() {
        return ALLOWED_TOOLS;
    }

    /**
     * 按工具白名单分派执行只读工具；未注册工具一律拒绝。
     */
    @Transactional(readOnly = true)
    public Map<String, Object> execute(String toolName, Map<String, Object> args) {
        if (toolName == null || !ALLOWED_TOOLS.contains(toolName)) {
            throw new BizException(ErrorCode.BAD_REQUEST, "工具不在白名单内: " + toolName);
        }
        return switch (toolName) {
            case TOOL_INSPECT_PENDING_QUEUE -> inspectPendingQueue(args);
            case TOOL_DIAGNOSE_NOTICE_ANOMALIES -> diagnoseNoticeAnomalies(args);
            case TOOL_ANALYZE_CAPACITY_DRIFT -> analyzeCapacityDrift(args);
            case TOOL_INSPECT_COLLECTION_HEALTH -> inspectCollectionHealth(args);
            case TOOL_RESOLVE_CLASSROOM_CATALOG -> resolveClassroomCatalog(args);
            case TOOL_PREVIEW_PUBLISH_IMPACT -> previewPublishImpact(args);
            default -> throw new BizException(ErrorCode.BAD_REQUEST, "未支持的工具: " + toolName);
        };
    }

    /** 1. 感知待审公告队列、逾期与临期预警、异常与容量差汇总。 */
    private Map<String, Object> inspectPendingQueue(Map<String, Object> args) {
        LocalDate filterDate = asDate(args.get("targetDate"));
        String filterBuilding = asStr(args.get("buildingId"));
        Instant now = Instant.now();

        List<NoticeEntity> pending = noticeRepository.findAll().stream()
                .filter(n -> "PENDING_REVIEW".equals(n.getStatus()))
                .filter(n -> filterDate == null || filterDate.equals(n.getTargetDate()))
                .filter(n -> filterBuilding == null || filterBuilding.equals(n.getBuildingId()))
                .sorted(Comparator.comparing(NoticeEntity::getReviewDueAt))
                .toList();

        int overdueCount = 0;
        int nearDueCount = 0;
        int withErrorCount = 0;
        int withCapDiffCount = 0;
        List<Map<String, Object>> items = new ArrayList<>();

        for (NoticeEntity n : pending) {
            long minsLeft = Duration.between(now, n.getReviewDueAt()).toMinutes();
            boolean overdue = minsLeft <= 0;
            boolean nearDue = !overdue && minsLeft <= 15;
            if (overdue) {
                overdueCount++;
            } else if (nearDue) {
                nearDueCount++;
            }
            if (n.getUnresolvedErrorCount() > 0) {
                withErrorCount++;
            }
            if (n.getCapacityDiffCount() > 0) {
                withCapDiffCount++;
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("noticeId", n.getNoticeId());
            item.put("buildingId", n.getBuildingId());
            item.put("date", n.getTargetDate().toString());
            item.put("periodPair", n.getPeriodPair());
            item.put("sourceType", n.getSourceType());
            item.put("reviewVersion", n.getReviewVersion());
            item.put("comparedNoticeVersion", n.getComparedNoticeVersion());
            item.put("unresolvedErrorCount", n.getUnresolvedErrorCount());
            item.put("capacityDiffCount", n.getCapacityDiffCount());
            item.put("isZeroEmptyList", n.isZeroEmptyList());
            item.put("minutesUntilDue", minsLeft);
            item.put("overdue", overdue);
            item.put("reviewDueAt", ApiTimeFormat.format(n.getReviewDueAt()));
            items.add(item);
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("pendingTotal", pending.size());
        out.put("overdueCount", overdueCount);
        out.put("nearDueCount", nearDueCount);
        out.put("withErrorCount", withErrorCount);
        out.put("withCapDiffCount", withCapDiffCount);
        out.put("items", items);
        return out;
    }

    /** 2. 深度诊断公告异常行（识别跨楼栋错传 + 同范围模糊教室候选匹配）。 */
    private Map<String, Object> diagnoseNoticeAnomalies(Map<String, Object> args) {
        String noticeId = asStr(args.get("noticeId"));
        NoticeEntity notice = null;
        if (noticeId != null) {
            notice = noticeRepository.findByNoticeId(noticeId).orElse(null);
        }
        if (notice == null) {
            notice = noticeRepository.findAll().stream()
                    .filter(n -> "PENDING_REVIEW".equals(n.getStatus()))
                    .sorted(Comparator.comparingInt(NoticeEntity::getUnresolvedErrorCount).reversed()
                            .thenComparing(NoticeEntity::getReviewDueAt))
                    .findFirst()
                    .orElse(null);
        }
        if (notice == null) {
            return Map.of("found", false, "summary", "当前无待审公告需要诊断");
        }

        final NoticeEntity targetNotice = notice;
        List<NoticeDetailEntity> rows = detailRepository.findByNoticeIdOrderByRowNoAsc(targetNotice.getNoticeId());
        List<ClassroomEntity> allClassrooms = classroomRepository.findAll();
        List<ClassroomEntity> scopeRooms = allClassrooms.stream()
                .filter(c -> c.getBuildingId().equals(targetNotice.getBuildingId())
                        && c.getVenueCategory().equals(targetNotice.getVenueCategory()))
                .toList();

        Map<String, Integer> otherBuildingHits = new HashMap<>();
        List<Map<String, Object>> errorDiagnostics = new ArrayList<>();
        int errorRowCount = 0;

        for (NoticeDetailEntity row : rows) {
            if (!"ERROR".equals(row.getRowStatus())) {
                continue;
            }
            errorRowCount++;
            String rawVenue = row.getRawVenueName() == null ? "" : row.getRawVenueName().trim();
            String detectedOtherBuilding = detectOtherBuilding(rawVenue, notice.getBuildingId(), allClassrooms);
            if (detectedOtherBuilding != null) {
                otherBuildingHits.merge(detectedOtherBuilding, 1, Integer::sum);
            }

            ClassroomEntity candidate = findBestInScopeCandidate(rawVenue, scopeRooms);
            Map<String, Object> diag = new LinkedHashMap<>();
            diag.put("rowId", row.getRowId());
            diag.put("rowNo", row.getRowNo());
            diag.put("rawVenueName", rawVenue);
            diag.put("errorField", row.getErrorField());
            diag.put("errorReason", row.getErrorReason());
            diag.put("detectedOtherBuilding", detectedOtherBuilding);
            if (candidate != null) {
                diag.put("suggestedRoomId", candidate.getRoomId());
                diag.put("suggestedVenueName", candidate.getAcademicVenueName());
                diag.put("matchConfidence", 0.92);
            } else {
                diag.put("suggestedRoomId", null);
                diag.put("matchConfidence", 0.0);
            }
            errorDiagnostics.add(diag);
        }

        String dominantWrongBuilding = null;
        int dominantCount = 0;
        for (Map.Entry<String, Integer> e : otherBuildingHits.entrySet()) {
            if (e.getValue() > dominantCount) {
                dominantCount = e.getValue();
                dominantWrongBuilding = e.getKey();
            }
        }
        boolean suspectedWrongBuildingUpload = errorRowCount > 0
                && dominantWrongBuilding != null
                && dominantCount * 2 >= errorRowCount;

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("found", true);
        out.put("noticeId", notice.getNoticeId());
        out.put("status", notice.getStatus());
        out.put("buildingId", notice.getBuildingId());
        out.put("venueCategory", notice.getVenueCategory());
        out.put("date", notice.getTargetDate().toString());
        out.put("periodPair", notice.getPeriodPair());
        out.put("reviewVersion", notice.getReviewVersion());
        out.put("comparedNoticeVersion", notice.getComparedNoticeVersion());
        out.put("isZeroEmptyList", notice.isZeroEmptyList());
        out.put("totalRows", rows.size());
        out.put("errorRowCount", errorRowCount);
        out.put("suspectedWrongBuildingUpload", suspectedWrongBuildingUpload);
        out.put("dominantOtherBuilding", dominantWrongBuilding);
        out.put("dominantOtherBuildingCount", dominantCount);
        out.put("errorDiagnostics", errorDiagnostics);
        return out;
    }

    /** 3. 容量差对账（比对教务座位数与已发布布局容量 BR-A-016）。 */
    @SuppressWarnings("unchecked")
    private Map<String, Object> analyzeCapacityDrift(Map<String, Object> args) {
        String noticeId = asStr(args.get("noticeId"));
        List<Map<String, Object>> drifts = new ArrayList<>();

        if (noticeId != null) {
            List<NoticeDetailEntity> rows = detailRepository.findByNoticeIdOrderByRowNoAsc(noticeId);
            for (NoticeDetailEntity r : rows) {
                if (r.isHasCapacityDiff() && r.getMatchedRoomId() != null) {
                    int acad = r.getAcademicSeatCount() == null ? 0 : r.getAcademicSeatCount();
                    int lay = r.getLayoutCapacitySnapshot() == null ? 0 : r.getLayoutCapacitySnapshot();
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("roomId", r.getMatchedRoomId());
                    item.put("academicSeatCount", acad);
                    item.put("layoutCapacity", lay);
                    item.put("delta", acad - lay);
                    drifts.add(item);
                }
            }
        } else if (args.get("resolvedRooms") instanceof List<?> list) {
            for (Object obj : list) {
                if (!(obj instanceof Map<?, ?> m)) {
                    continue;
                }
                String rid = asStr(m.get("roomId"));
                Integer seatCount = m.get("seatCount") instanceof Number num ? num.intValue() : null;
                if (rid == null || seatCount == null) {
                    continue;
                }
                Optional<SeatLayoutEntity> layout = seatLayoutRepository
                        .findFirstByRoomIdAndStatusOrderByLayoutVersionDesc(rid, "PUBLISHED");
                if (layout.isPresent() && !layout.get().getCapacity().equals(seatCount)) {
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("roomId", rid);
                    item.put("academicSeatCount", seatCount);
                    item.put("layoutCapacity", layout.get().getCapacity());
                    item.put("delta", seatCount - layout.get().getCapacity());
                    drifts.add(item);
                }
            }
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("driftCount", drifts.size());
        out.put("drifts", drifts);
        return out;
    }

    /** 4. 教务采集任务与范围源状态健康巡检。 */
    private Map<String, Object> inspectCollectionHealth(Map<String, Object> args) {
        LocalDate filterDate = asDate(args.get("targetDate"));
        List<CollectionTaskEntity> tasks = taskRepository.findAll().stream()
                .filter(t -> filterDate == null || filterDate.equals(t.getTargetDate()))
                .toList();

        List<Map<String, Object>> failedTasks = new ArrayList<>();
        for (CollectionTaskEntity t : tasks) {
            if ("FETCH_FAILED".equals(t.getStage()) || "UPLOAD_FAILED".equals(t.getStage())) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("taskId", t.getTaskId());
                item.put("roundId", t.getRoundId());
                item.put("buildingId", t.getBuildingId());
                item.put("date", t.getTargetDate().toString());
                item.put("periodPair", t.getPeriodPair());
                item.put("stage", t.getStage());
                item.put("fallbackStrategy", t.getFallbackStrategy());
                item.put("lastErrorCode", t.getLastErrorCode());
                failedTasks.add(item);
            }
        }

        List<Map<String, Object>> unavailableScopes = scopeStateRepository.findAll().stream()
                .filter(s -> "SOURCE_UNAVAILABLE".equals(s.getSourceStatus()))
                .filter(s -> filterDate == null || filterDate.equals(s.getTargetDate()))
                .map(s -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("buildingId", s.getBuildingId());
                    m.put("date", s.getTargetDate().toString());
                    m.put("periodPair", s.getPeriodPair());
                    m.put("sourceStatus", s.getSourceStatus());
                    return m;
                })
                .toList();

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("totalTasks", tasks.size());
        out.put("failedTaskCount", failedTasks.size());
        out.put("failedTasks", failedTasks);
        out.put("sourceUnavailableScopes", unavailableScopes);
        return out;
    }

    /** 5. 解析并校验楼栋/教室台账（含乐观锁 version 与布局容量）。 */
    @SuppressWarnings("unchecked")
    private Map<String, Object> resolveClassroomCatalog(Map<String, Object> args) {
        List<BuildingEntity> buildings = buildingRepository.findAll();
        List<ClassroomEntity> classrooms = classroomRepository.findAll();

        List<Map<String, Object>> matchedBuildings = new ArrayList<>();
        List<Map<String, Object>> matchedRooms = new ArrayList<>();
        List<String> unmatchedTokens = new ArrayList<>();

        if (args.get("scheduleActions") instanceof List<?> actions) {
            for (Object obj : actions) {
                if (!(obj instanceof Map<?, ?> m)) {
                    continue;
                }
                String targetType = asStr(m.get("targetType"));
                if ("BUILDING".equals(targetType)) {
                    String bid = asStr(m.get("buildingId"));
                    BuildingEntity b = buildings.stream().filter(x -> x.getBuildingId().equals(bid))
                            .findFirst().orElse(null);
                    if (b != null) {
                        Map<String, Object> bm = new LinkedHashMap<>();
                        bm.put("buildingId", b.getBuildingId());
                        bm.put("buildingName", b.getBuildingName());
                        bm.put("enabled", b.isEnabled());
                        bm.put("version", b.getVersion());
                        bm.put("requestedEnabled", m.get("enabled"));
                        bm.put("reason", m.get("reason"));
                        bm.put("roomCount", classrooms.stream().filter(c -> c.getBuildingId().equals(bid)).count());
                        matchedBuildings.add(bm);
                    } else if (bid != null) {
                        unmatchedTokens.add(bid);
                    }
                } else if ("CLASSROOM".equals(targetType)) {
                    String token = asStr(m.get("roomToken"));
                    ClassroomEntity c = findRoomByToken(token, classrooms);
                    if (c != null) {
                        Map<String, Object> rm = new LinkedHashMap<>();
                        rm.put("roomId", c.getRoomId());
                        rm.put("buildingId", c.getBuildingId());
                        rm.put("academicVenueName", c.getAcademicVenueName());
                        rm.put("enabled", c.isEnabled());
                        rm.put("temporarilyClosed", c.isTemporarilyClosed());
                        rm.put("version", c.getVersion());
                        rm.put("requestedTemporarilyClosed", m.get("temporarilyClosed"));
                        rm.put("closeReason", m.get("closeReason"));
                        matchedRooms.add(rm);
                    } else if (token != null) {
                        unmatchedTokens.add(token);
                    }
                }
            }
        }

        if (args.get("extractedRooms") instanceof List<?> extracted) {
            String defaultBuilding = asStr(args.get("buildingId"));
            for (Object obj : extracted) {
                if (!(obj instanceof Map<?, ?> m)) {
                    continue;
                }
                String rawToken = asStr(m.get("rawToken"));
                String bHint = asStr(m.get("buildingHint"));
                boolean needsDefaultBuilding = bHint == null && defaultBuilding != null
                        && rawToken != null && !rawToken.contains("-");
                String lookup = needsDefaultBuilding ? defaultBuilding + "-" + rawToken : rawToken;
                ClassroomEntity c = findRoomByToken(lookup, classrooms);
                if (c != null) {
                    if (defaultBuilding != null && !defaultBuilding.equalsIgnoreCase(c.getBuildingId())) {
                        unmatchedTokens.add((rawToken != null ? rawToken : c.getRoomId())
                                + "（归属" + c.getBuildingId() + "，非目标楼栋" + defaultBuilding + "）");
                        continue;
                    }
                    Integer layoutCap = seatLayoutRepository
                            .findFirstByRoomIdAndStatusOrderByLayoutVersionDesc(c.getRoomId(), "PUBLISHED")
                            .map(SeatLayoutEntity::getCapacity)
                            .orElse(null);
                    Map<String, Object> rm = new LinkedHashMap<>();
                    rm.put("rawToken", rawToken);
                    rm.put("roomId", c.getRoomId());
                    rm.put("buildingId", c.getBuildingId());
                    rm.put("floorNo", (int) c.getFloorNo());
                    rm.put("academicVenueName", c.getAcademicVenueName());
                    rm.put("venueCategory", c.getVenueCategory());
                    Object resolvedSeat = m.get("seatCount") != null
                            ? m.get("seatCount")
                            : (layoutCap != null ? layoutCap : DEFAULT_FALLBACK_SEAT_COUNT);
                    rm.put("seatCount", resolvedSeat);
                    rm.put("layoutCapacity", layoutCap);
                    matchedRooms.add(rm);
                } else if (rawToken != null) {
                    unmatchedTokens.add(rawToken);
                }
            }
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("matchedBuildings", matchedBuildings);
        out.put("matchedRooms", matchedRooms);
        out.put("unmatchedTokens", unmatchedTokens);
        return out;
    }

    /** 6. 预演发布或停用/临关操作对范围与资格的影响。 */
    private Map<String, Object> previewPublishImpact(Map<String, Object> args) {
        String buildingId = asStr(args.get("buildingId"));
        LocalDate targetDate = asDate(args.get("targetDate"));
        String periodPair = asStr(args.get("periodPair"));
        String noticeId = asStr(args.get("noticeId"));

        NoticeEntity notice = noticeId != null ? noticeRepository.findByNoticeId(noticeId).orElse(null) : null;
        if (notice != null) {
            buildingId = notice.getBuildingId();
            targetDate = notice.getTargetDate();
            periodPair = notice.getPeriodPair();
        }

        final String bid = buildingId;
        final LocalDate dt = targetDate;
        final String pp = periodPair;

        Optional<NoticeScopeStateEntity> scopeState = (bid != null && dt != null && pp != null)
                ? scopeStateRepository.findAll().stream()
                .filter(s -> bid.equals(s.getBuildingId())
                        && dt.equals(s.getTargetDate())
                        && pp.equals(s.getPeriodPair()))
                .findFirst()
                : Optional.empty();

        long closedOrDisabledCount = bid == null ? 0 : classroomRepository.findByBuildingId(bid).stream()
                .filter(c -> !c.isEnabled() || c.isTemporarilyClosed())
                .count();

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("buildingId", bid);
        out.put("targetDate", dt == null ? null : dt.toString());
        out.put("periodPair", pp);
        out.put("activeNoticeVersion", scopeState.map(NoticeScopeStateEntity::getActiveNoticeVersion).orElse(null));
        out.put("scopeSourceStatus", scopeState.map(NoticeScopeStateEntity::getSourceStatus).orElse("NO_DATA"));
        out.put("activeIsZeroEmpty", scopeState.map(NoticeScopeStateEntity::isActiveIsZeroEmpty).orElse(false));
        out.put("closedOrDisabledRoomCount", closedOrDisabledCount);
        out.put("noticeIsZeroEmpty", notice != null && notice.isZeroEmptyList());
        return out;
    }

    private String detectOtherBuilding(String rawVenue, String currentBuildingId, List<ClassroomEntity> allClassrooms) {
        if (rawVenue == null || rawVenue.isBlank()) {
            return null;
        }
        Matcher m = BUILDING_HINT_PATTERN.matcher(rawVenue);
        if (m.find()) {
            String raw = m.group(1) != null ? m.group(1) : (m.group(2) != null ? m.group(2) : m.group(3));
            String bId = switch (raw) {
                case "1", "一" -> "B1";
                case "2", "二" -> "B2";
                case "3", "三" -> "B3";
                case "4", "四" -> "B4";
                case "5", "五" -> "B5";
                default -> null;
            };
            if (bId != null && !bId.equals(currentBuildingId)) {
                return bId;
            }
        }
        for (ClassroomEntity c : allClassrooms) {
            if (!c.getBuildingId().equals(currentBuildingId) && rawVenue.equalsIgnoreCase(c.getAcademicVenueName())) {
                return c.getBuildingId();
            }
        }
        return null;
    }

    private ClassroomEntity findBestInScopeCandidate(String rawVenue, List<ClassroomEntity> scopeRooms) {
        if (rawVenue == null || rawVenue.isBlank() || scopeRooms.isEmpty()) {
            return null;
        }
        Matcher m = ROOM_NO_PATTERN.matcher(rawVenue);
        if (m.find()) {
            String roomNo = m.group(1).toUpperCase(Locale.ROOT);
            for (ClassroomEntity c : scopeRooms) {
                if (roomNo.equalsIgnoreCase(c.getRoomNo())) {
                    return c;
                }
            }
        }
        String compact = rawVenue.replaceAll("[\\s\\-_—]+", "").toUpperCase(Locale.ROOT);
        for (ClassroomEntity c : scopeRooms) {
            String cCompact = c.getAcademicVenueName().replaceAll("[\\s\\-_—]+", "").toUpperCase(Locale.ROOT);
            if (cCompact.equals(compact)) {
                return c;
            }
        }
        return null;
    }

    private ClassroomEntity findRoomByToken(String token, List<ClassroomEntity> allClassrooms) {
        if (token == null || token.isBlank()) {
            return null;
        }
        String norm = token.trim().toUpperCase(Locale.ROOT);
        String explicitBuilding = extractExplicitBuildingId(norm);
        List<ClassroomEntity> scope = explicitBuilding == null
                ? allClassrooms
                : allClassrooms.stream()
                        .filter(c -> explicitBuilding.equalsIgnoreCase(c.getBuildingId()))
                        .toList();
        if (scope.isEmpty()) {
            return null;
        }
        for (ClassroomEntity c : scope) {
            if (norm.equalsIgnoreCase(c.getRoomId()) || norm.equalsIgnoreCase(c.getAcademicVenueName())) {
                return c;
            }
        }
        Matcher m = ROOM_NO_PATTERN.matcher(norm);
        if (m.find()) {
            String roomNo = m.group(1);
            List<ClassroomEntity> hits = scope.stream()
                    .filter(c -> roomNo.equalsIgnoreCase(c.getRoomNo()))
                    .toList();
            if (hits.size() == 1) {
                return hits.get(0);
            }
        }
        return null;
    }

    /**
     * 提取教室标识中显式指定的楼栋编号；若指定了楼栋，查找时严禁跨楼兜底。
     */
    private static String extractExplicitBuildingId(String normalizedToken) {
        Matcher hm = BUILDING_HINT_PATTERN.matcher(normalizedToken);
        if (hm.find()) {
            String raw = hm.group(1) != null ? hm.group(1) : (hm.group(2) != null ? hm.group(2) : hm.group(3));
            return switch (raw) {
                case "1", "一" -> "B1";
                case "2", "二" -> "B2";
                case "3", "三" -> "B3";
                case "4", "四" -> "B4";
                case "5", "五" -> "B5";
                default -> null;
            };
        }
        Matcher pm = BUILDING_ID_PREFIX_PATTERN.matcher(normalizedToken);
        if (pm.find()) {
            return pm.group(1);
        }
        return null;
    }

    private static String asStr(Object val) {
        if (val == null) {
            return null;
        }
        String s = val.toString().trim();
        return s.isEmpty() ? null : s;
    }

    private static LocalDate asDate(Object val) {
        if (val instanceof LocalDate d) {
            return d;
        }
        String s = asStr(val);
        if (s == null) {
            return null;
        }
        try {
            return LocalDate.parse(s);
        } catch (Exception ex) {
            return null;
        }
    }
}
