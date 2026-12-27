package cn.edu.cumt.campus.resource.application;

import cn.edu.cumt.campus.resource.domain.exception.BizException;
import cn.edu.cumt.campus.resource.domain.exception.ErrorCode;
import cn.edu.cumt.campus.resource.domain.model.ApiTimeFormat;
import cn.edu.cumt.campus.resource.domain.policy.EligibilityPolicy;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.ClassroomEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.CollectionTaskEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.NoticeDetailEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.NoticeEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.OpeningRuleEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.SeatLayoutEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.SeatPositionEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.ClassroomRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.CollectionTaskRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.NoticeDetailRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.NoticeRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.OpeningRuleRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.SeatLayoutRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.SeatPositionRepository;
import cn.edu.cumt.campus.resource.infrastructure.security.AuthContext;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * 方案 A 只读 Agent 业务工具查询用例（A-API-25 ~ A-API-28）：
 * 仅允许 SERVICE_C 与 RESOURCE_ADMIN 调用，严格只读零写入，严禁暴露 posId 与个人/幂等凭据。
 */
@Service
public class AgentToolQueryUseCase {

    private static final Logger log = LoggerFactory.getLogger(AgentToolQueryUseCase.class);
    private static final int MIN_PAGE = 1;
    private static final int MAX_PAGE = 10000;
    private static final int MIN_PAGE_SIZE = 1;
    private static final int MAX_PAGE_SIZE = 100;
    private static final Set<String> ALLOWED_ROLES = Set.of("SERVICE_C", "RESOURCE_ADMIN");
    private static final Set<String> ALLOWED_NOTICE_STATUSES = Set.of(
            "PUBLISHED", "PENDING_REVIEW", "REJECTED", "ARCHIVED", "ALL"
    );
    private static final Set<String> ALLOWED_TASK_STAGES = Set.of(
            "REGISTERED", "FETCHING", "FETCH_RETRYING", "FETCH_FAILED",
            "UPLOADING", "UPLOAD_FAILED", "UPLOADED", "PARSED"
    );
    private static final Set<String> ALLOWED_SOURCE_TYPES = Set.of("ACADEMIC_EXCEL", "WECHAT_IMAGE");

    private final NoticeRepository noticeRepository;
    private final NoticeDetailRepository detailRepository;
    private final ClassroomRepository classroomRepository;
    private final SeatLayoutRepository seatLayoutRepository;
    private final SeatPositionRepository seatPositionRepository;
    private final CollectionTaskRepository taskRepository;
    private final OpeningRuleRepository openingRuleRepository;
    private final ObjectMapper objectMapper;

    /**
     * 构造 Agent 只读工具查询服务。
     */
    public AgentToolQueryUseCase(NoticeRepository noticeRepository,
                                 NoticeDetailRepository detailRepository,
                                 ClassroomRepository classroomRepository,
                                 SeatLayoutRepository seatLayoutRepository,
                                 SeatPositionRepository seatPositionRepository,
                                 CollectionTaskRepository taskRepository,
                                 OpeningRuleRepository openingRuleRepository,
                                 ObjectMapper objectMapper) {
        this.noticeRepository = noticeRepository;
        this.detailRepository = detailRepository;
        this.classroomRepository = classroomRepository;
        this.seatLayoutRepository = seatLayoutRepository;
        this.seatPositionRepository = seatPositionRepository;
        this.taskRepository = taskRepository;
        this.openingRuleRepository = openingRuleRepository;
        this.objectMapper = objectMapper;
    }

    /**
     * A-API-25：公告只读分页查询（默认仅返回 PUBLISHED）。
     */
    @Transactional(readOnly = true)
    public Map<String, Object> listNotices(LocalDate date,
                                           LocalDate from,
                                           LocalDate to,
                                           String slot,
                                           String periodPair,
                                           String buildingId,
                                           String roomId,
                                           String venueCategory,
                                           String status,
                                           int page,
                                           int pageSize) {
        AuthContext.Principal principal = requireAllowedCaller();
        boolean isAdmin = principal.hasRole("RESOURCE_ADMIN");
        validatePaging(page, pageSize);
        if (from != null && to != null && from.isAfter(to)) {
            throw new BizException(ErrorCode.BAD_REQUEST, "from 不能晚于 to");
        }

        String normalizedStatus = normalizeOptionalUpper(status);
        if (normalizedStatus == null) {
            normalizedStatus = "PUBLISHED";
        }
        if (!ALLOWED_NOTICE_STATUSES.contains(normalizedStatus)) {
            throw new BizException(ErrorCode.BAD_REQUEST, "不支持的公告状态筛选: " + status);
        }
        if (!isAdmin && !"PUBLISHED".equals(normalizedStatus)) {
            throw new BizException(ErrorCode.FORBIDDEN,
                    "SERVICE_C 仅允许查询已发布公告（status=PUBLISHED）");
        }

        String filterBuilding = normalizeOptional(buildingId, 16, "buildingId");
        String filterRoom = normalizeOptional(roomId, 64, "roomId");
        String filterVenue = normalizeOptional(venueCategory, 32, "venueCategory");
        Map<String, String> slotMapping = parseSlotMapping();
        String filterPeriodPair = resolveFilterPeriodPair(slot, periodPair, slotMapping);
        ClassroomEntity filterClassroom = filterRoom == null
                ? null
                : classroomRepository.findByRoomId(filterRoom).orElse(null);

        final String targetStatus = normalizedStatus;
        List<NoticeEntity> matched = noticeRepository.findAll().stream()
                .filter(n -> "ALL".equals(targetStatus) || targetStatus.equals(n.getStatus()))
                .filter(n -> date == null || date.equals(n.getTargetDate()))
                .filter(n -> from == null || !n.getTargetDate().isBefore(from))
                .filter(n -> to == null || !n.getTargetDate().isAfter(to))
                .filter(n -> filterPeriodPair == null || filterPeriodPair.equals(n.getPeriodPair()))
                .filter(n -> filterBuilding == null || filterBuilding.equals(n.getBuildingId()))
                .filter(n -> filterVenue == null || filterVenue.equals(n.getVenueCategory()))
                .sorted(Comparator.comparing(NoticeEntity::getCapturedAt,
                                Comparator.nullsLast(Comparator.reverseOrder()))
                        .thenComparing(NoticeEntity::getUpdatedAt,
                                Comparator.nullsLast(Comparator.reverseOrder()))
                        .thenComparing(NoticeEntity::getNoticeId))
                .toList();

        List<Map<String, Object>> itemsAll = new ArrayList<>();
        Map<String, List<String>> pairToSlots = buildPairToSlots(slotMapping);
        for (NoticeEntity notice : matched) {
            List<NoticeDetailEntity> rows = detailRepository.findByNoticeIdOrderByRowNoAsc(notice.getNoticeId());
            if (filterRoom != null && !matchesRoom(notice, rows, filterRoom, filterClassroom)) {
                continue;
            }
            itemsAll.add(toNoticeSummaryItem(notice, rows, pairToSlots, isAdmin));
        }

        return paginate(itemsAll, page, pageSize);
    }

    /**
     * A-API-26：公告只读详情与结构化异常/容量差摘要。
     */
    @Transactional(readOnly = true)
    public Map<String, Object> getNoticeDetail(String noticeId) {
        AuthContext.Principal principal = requireAllowedCaller();
        boolean isAdmin = principal.hasRole("RESOURCE_ADMIN");
        String normalizedId = normalizeRequired(noticeId, 36, "noticeId");
        NoticeEntity notice = noticeRepository.findByNoticeId(normalizedId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "公告清单不存在: " + normalizedId));
        if (!isAdmin && !"PUBLISHED".equals(notice.getStatus())) {
            throw new BizException(ErrorCode.FORBIDDEN, "SERVICE_C 仅允许查看已发布公告详情");
        }
        List<NoticeDetailEntity> rows = detailRepository.findByNoticeIdOrderByRowNoAsc(notice.getNoticeId());
        Map<String, List<String>> pairToSlots = buildPairToSlots(parseSlotMapping());

        Map<String, Object> result = toNoticeSummaryItem(notice, rows, pairToSlots, isAdmin);
        result.put("abnormalSummary", buildAbnormalSummary(notice, rows, pairToSlots));
        return result;
    }

    /**
     * A-API-27：教室已发布布局脱敏摘要（严禁返回 posId / prevPosId）。
     */
    @Transactional(readOnly = true)
    public Map<String, Object> getRoomLayoutSummary(String roomId) {
        requireAllowedCaller();
        String normalizedRoomId = normalizeRequired(roomId, 64, "roomId");
        classroomRepository.findByRoomId(normalizedRoomId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "教室不存在: " + normalizedRoomId));
        SeatLayoutEntity layout = seatLayoutRepository
                .findFirstByRoomIdAndStatusOrderByLayoutVersionDesc(normalizedRoomId, "PUBLISHED")
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "教室尚无已发布布局: " + normalizedRoomId));

        List<SeatPositionEntity> positions = seatPositionRepository
                .findByRoomIdAndLayoutVersionOrderByRowNoAscColNoAsc(normalizedRoomId, layout.getLayoutVersion());

        TreeSet<Integer> occupiedCols = new TreeSet<>();
        for (SeatPositionEntity pos : positions) {
            occupiedCols.add(pos.getColNo());
        }
        List<Integer> aisleCols = new ArrayList<>();
        for (int col = 1; col <= layout.getGridCols(); col++) {
            if (!occupiedCols.contains(col)) {
                aisleCols.add(col);
            }
        }

        List<Map<String, Object>> zones = buildZones(occupiedCols, positions);
        Map<String, Object> grid = new LinkedHashMap<>();
        grid.put("rows", layout.getGridRows());
        grid.put("cols", layout.getGridCols());

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("roomId", layout.getRoomId());
        result.put("layoutVersion", layout.getLayoutVersion());
        result.put("status", layout.getStatus());
        result.put("updatedAt", formatInstant(layout.getUpdatedAt()));
        result.put("publishedAt", formatInstant(layout.getPublishedAt()));
        result.put("changeSummary", layout.getChangeSummary());
        result.put("grid", grid);
        result.put("totalSeats", positions.isEmpty() ? layout.getCapacity() : positions.size());
        result.put("aisleCols", aisleCols);
        result.put("zones", zones);
        return result;
    }

    /**
     * A-API-28：采集任务只读查询（脱敏，不含个人信息与 uploadIdempotencyKey）。
     */
    @Transactional(readOnly = true)
    public Map<String, Object> listCollectionTasks(String roundId,
                                                   LocalDate date,
                                                   String buildingId,
                                                   String stage,
                                                   String sourceType,
                                                   int page,
                                                   int pageSize) {
        requireAllowedCaller();
        validatePaging(page, pageSize);

        String filterRound = normalizeOptional(roundId, 32, "roundId");
        String filterBuilding = normalizeOptional(buildingId, 16, "buildingId");
        String filterStage = normalizeOptionalUpper(stage);
        if (filterStage != null && !ALLOWED_TASK_STAGES.contains(filterStage)) {
            throw new BizException(ErrorCode.BAD_REQUEST, "不支持的采集阶段筛选: " + stage);
        }
        String filterSourceType = normalizeOptionalUpper(sourceType);
        if (filterSourceType != null && !ALLOWED_SOURCE_TYPES.contains(filterSourceType)) {
            throw new BizException(ErrorCode.BAD_REQUEST, "不支持的来源类型筛选: " + sourceType);
        }

        List<Map<String, Object>> itemsAll = taskRepository.findAll().stream()
                .filter(t -> filterRound == null || filterRound.equals(t.getRoundId()))
                .filter(t -> date == null || date.equals(t.getTargetDate()))
                .filter(t -> filterBuilding == null || filterBuilding.equals(t.getBuildingId()))
                .filter(t -> filterStage == null || filterStage.equals(t.getStage()))
                .filter(t -> filterSourceType == null || filterSourceType.equals(t.getSourceType()))
                .sorted(Comparator.comparing(CollectionTaskEntity::getUpdatedAt,
                                Comparator.nullsLast(Comparator.reverseOrder()))
                        .thenComparing(CollectionTaskEntity::getScheduledAt,
                                Comparator.nullsLast(Comparator.reverseOrder()))
                        .thenComparing(CollectionTaskEntity::getTaskId))
                .map(this::toCollectionTaskItem)
                .toList();

        return paginate(itemsAll, page, pageSize);
    }

    private Map<String, Object> toNoticeSummaryItem(NoticeEntity notice,
                                                    List<NoticeDetailEntity> rows,
                                                    Map<String, List<String>> pairToSlots,
                                                    boolean isAdmin) {
        List<String> roomIds = rows.stream()
                .filter(AgentToolQueryUseCase::isEffectiveRow)
                .map(NoticeDetailEntity::getMatchedRoomId)
                .filter(id -> id != null && !id.isBlank())
                .distinct()
                .sorted()
                .toList();

        Map<String, Object> scope = new LinkedHashMap<>();
        scope.put("campus", notice.getCampus());
        scope.put("buildingId", notice.getBuildingId());
        scope.put("venueCategory", notice.getVenueCategory());
        scope.put("roomIds", roomIds);

        String periodPair = notice.getPeriodPair();
        List<String> slots = resolveSlots(periodPair, pairToSlots);
        boolean isPublishedLike = "PUBLISHED".equals(notice.getStatus()) || "ARCHIVED".equals(notice.getStatus());
        String reason;
        if (isAdmin) {
            reason = (notice.getReviewRemark() != null && !notice.getReviewRemark().isBlank())
                    ? notice.getReviewRemark()
                    : (notice.isZeroEmptyList() ? "本时段无开放空教室（0间空表）" : null);
        } else {
            reason = notice.isZeroEmptyList() ? "本时段无开放空教室（0间空表）" : null;
        }

        Map<String, Object> item = new LinkedHashMap<>();
        item.put("noticeId", notice.getNoticeId());
        item.put("noticeType", notice.getSourceType());
        item.put("title", buildNoticeTitle(notice));
        item.put("reason", reason);
        item.put("date", notice.getTargetDate().toString());
        item.put("validFrom", formatInstant(notice.getValidFrom()));
        item.put("validTo", formatInstant(notice.getValidTo()));
        item.put("scope", scope);
        item.put("periodPairs", List.of(periodPair));
        item.put("slots", slots);
        item.put("status", notice.getStatus());
        item.put("noticeVersion", notice.getNoticeVersion());
        item.put("isZeroEmptyList", notice.isZeroEmptyList());
        item.put("publishedAt", isPublishedLike ? formatInstant(notice.getReviewedAt()) : null);
        item.put("updatedAt", formatInstant(notice.getUpdatedAt()));
        return item;
    }

    private Map<String, Object> buildAbnormalSummary(NoticeEntity notice,
                                                     List<NoticeDetailEntity> rows,
                                                     Map<String, List<String>> pairToSlots) {
        TreeSet<String> errorTypes = new TreeSet<>();
        List<Map<String, Object>> errorItems = new ArrayList<>();
        List<Map<String, Object>> capacityDiffItems = new ArrayList<>();
        int validRowCount = 0;

        for (NoticeDetailEntity row : rows) {
            if (isEffectiveRow(row)) {
                validRowCount++;
            }
            if ("ERROR".equals(row.getRowStatus())) {
                if (row.getErrorField() != null && !row.getErrorField().isBlank()) {
                    errorTypes.add(row.getErrorField().trim());
                }
                Map<String, Object> errItem = new LinkedHashMap<>();
                errItem.put("rowNo", row.getRowNo());
                errItem.put("rawVenueName", row.getRawVenueName());
                errItem.put("errorField", row.getErrorField());
                errItem.put("errorReason", row.getErrorReason());
                errorItems.add(errItem);
            }
            if (row.isHasCapacityDiff()) {
                Integer academic = row.getAcademicSeatCount();
                Integer layoutCap = row.getLayoutCapacitySnapshot();
                int delta = (academic != null && layoutCap != null) ? (academic - layoutCap) : 0;
                String direction = delta > 0 ? "ACADEMIC_HIGHER" : (delta < 0 ? "LAYOUT_HIGHER" : "EQUAL");
                String displayRoomId = row.getMatchedRoomId() != null && !row.getMatchedRoomId().isBlank()
                        ? row.getMatchedRoomId()
                        : (row.getRawVenueName() != null ? row.getRawVenueName() : "");
                if (displayRoomId.length() > 64) {
                    displayRoomId = displayRoomId.substring(0, 64);
                }

                Map<String, Object> diffItem = new LinkedHashMap<>();
                diffItem.put("roomId", displayRoomId);
                diffItem.put("academicSeatCount", academic);
                diffItem.put("layoutCapacity", layoutCap);
                diffItem.put("delta", delta);
                diffItem.put("direction", direction);
                capacityDiffItems.add(diffItem);
            }
        }

        boolean hasAbnormal = notice.getUnresolvedErrorCount() > 0
                || notice.getCapacityDiffCount() > 0
                || !errorItems.isEmpty()
                || !capacityDiffItems.isEmpty();

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("hasAbnormal", hasAbnormal);
        summary.put("unresolvedErrorCount", notice.getUnresolvedErrorCount());
        summary.put("errorTypes", new ArrayList<>(errorTypes));
        summary.put("errorItems", errorItems);
        summary.put("affectedDate", notice.getTargetDate().toString());
        summary.put("affectedPeriodPair", notice.getPeriodPair());
        summary.put("affectedSlots", resolveSlots(notice.getPeriodPair(), pairToSlots));
        summary.put("capacityDiffCount", notice.getCapacityDiffCount());
        summary.put("capacityDiffItems", capacityDiffItems);
        summary.put("diffSummary", parseDiffSummary(notice.getDiffSummaryJson()));
        summary.put("totalRowCount", notice.getTotalRowCount());
        summary.put("validRowCount", validRowCount);
        summary.put("isZeroEmptyList", notice.isZeroEmptyList());
        return summary;
    }

    private Map<String, Object> toCollectionTaskItem(CollectionTaskEntity task) {
        String sourceType = task.getSourceType();
        String sourceSystem = "ACADEMIC_EXCEL".equals(sourceType) ? "ACADEMIC_JWXT" : "WECHAT_OFFICIAL_ACCOUNT";
        String taskName = String.format("%s %s %s %s 采集任务",
                task.getTargetDate(), task.getBuildingId(), task.getVenueCategory(), task.getPeriodPair());
        Instant lastRunAt = latestInstant(task.getFetchFinishedAt(), task.getUploadFinishedAt(), task.getUpdatedAt());
        boolean succeeded = "UPLOADED".equals(task.getStage()) || "PARSED".equals(task.getStage());

        Map<String, Object> item = new LinkedHashMap<>();
        item.put("taskId", task.getTaskId());
        item.put("taskName", taskName);
        item.put("sourceSystem", sourceSystem);
        item.put("sourceType", sourceType);
        item.put("triggerMode", task.getTriggerMode());
        item.put("roundId", task.getRoundId());
        item.put("targetDate", task.getTargetDate().toString());
        item.put("buildingId", task.getBuildingId());
        item.put("venueCategory", task.getVenueCategory());
        item.put("periodPair", task.getPeriodPair());
        item.put("stage", task.getStage());
        item.put("fallbackStrategy", task.getFallbackStrategy());
        item.put("fetchAttemptCount", task.getFetchAttemptCount());
        item.put("uploadAttemptCount", task.getUploadAttemptCount());
        item.put("scheduledAt", formatInstant(task.getScheduledAt()));
        item.put("lastRunAt", formatInstant(lastRunAt));
        item.put("lastSuccessAt", succeeded ? formatInstant(task.getUploadFinishedAt()) : null);
        item.put("lastErrorCode", task.getLastErrorCode());
        return item;
    }

    private List<Map<String, Object>> buildZones(TreeSet<Integer> occupiedCols,
                                                 List<SeatPositionEntity> positions) {
        List<int[]> bands = new ArrayList<>();
        Integer start = null;
        Integer prev = null;
        for (int col : occupiedCols) {
            if (start == null) {
                start = col;
                prev = col;
            } else if (col == prev + 1) {
                prev = col;
            } else {
                bands.add(new int[]{start, prev});
                start = col;
                prev = col;
            }
        }
        if (start != null) {
            bands.add(new int[]{start, prev});
        }

        List<Map<String, Object>> zones = new ArrayList<>(bands.size());
        for (int i = 0; i < bands.size(); i++) {
            int bandMinCol = bands.get(i)[0];
            int bandMaxCol = bands.get(i)[1];
            int seatCount = 0;
            int minRow = Integer.MAX_VALUE;
            int maxRow = Integer.MIN_VALUE;
            for (SeatPositionEntity pos : positions) {
                if (pos.getColNo() >= bandMinCol && pos.getColNo() <= bandMaxCol) {
                    seatCount++;
                    minRow = Math.min(minRow, pos.getRowNo());
                    maxRow = Math.max(maxRow, pos.getRowNo());
                }
            }
            if (seatCount == 0) {
                continue;
            }
            String[] label = resolveZoneLabel(bands.size(), i);
            Map<String, Object> zone = new LinkedHashMap<>();
            zone.put("zoneCode", label[0]);
            zone.put("zoneName", label[1]);
            zone.put("totalSeats", seatCount);
            zone.put("minRow", minRow);
            zone.put("maxRow", maxRow);
            zone.put("minCol", bandMinCol);
            zone.put("maxCol", bandMaxCol);
            zones.add(zone);
        }
        return zones;
    }

    private static String[] resolveZoneLabel(int bandCount, int index) {
        if (bandCount == 1) {
            return new String[]{"MAIN", "主区"};
        }
        if (bandCount == 2) {
            return index == 0 ? new String[]{"L", "左区"} : new String[]{"R", "右区"};
        }
        if (bandCount == 3) {
            return switch (index) {
                case 0 -> new String[]{"W", "左区"};
                case 1 -> new String[]{"M", "中区"};
                default -> new String[]{"R", "右区"};
            };
        }
        return new String[]{"Z" + (index + 1), "分区" + (index + 1)};
    }

    private Map<String, Object> parseDiffSummary(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            JsonNode node = objectMapper.readTree(json);
            if (!node.isObject()) {
                return null;
            }
            Map<String, Object> diff = new LinkedHashMap<>();
            diff.put("added", node.path("added").asInt(0));
            diff.put("removed", node.path("removed").asInt(0));
            diff.put("seatCountChanged", node.path("seatCountChanged").asInt(0));
            diff.put("becameZero", node.path("becameZero").asBoolean(false));
            return diff;
        } catch (Exception ex) {
            log.warn("解析 notice.diff_summary_json 失败: {}", ex.getMessage());
            return null;
        }
    }

    private boolean matchesRoom(NoticeEntity notice,
                                List<NoticeDetailEntity> rows,
                                String roomId,
                                ClassroomEntity classroom) {
        boolean listed = rows.stream()
                .filter(AgentToolQueryUseCase::isEffectiveRow)
                .anyMatch(r -> roomId.equals(r.getMatchedRoomId()));
        if (listed) {
            return true;
        }
        return classroom != null
                && notice.getBuildingId().equals(classroom.getBuildingId())
                && notice.getVenueCategory().equals(classroom.getVenueCategory());
    }

    private String resolveFilterPeriodPair(String slot, String periodPair, Map<String, String> slotMapping) {
        String normalizedSlot = normalizeOptional(slot, 16, "slot");
        String normalizedPair = normalizeOptional(periodPair, 16, "periodPair");
        String fromSlot = normalizedSlot != null
                ? EligibilityPolicy.mapSlotToPeriodPair(normalizedSlot, slotMapping)
                : null;
        String fromPair = normalizedPair != null
                ? EligibilityPolicy.mapSlotToPeriodPair(normalizedPair, slotMapping)
                : null;
        if (fromSlot != null && fromPair != null && !fromSlot.equals(fromPair)) {
            throw new BizException(ErrorCode.BAD_REQUEST,
                    "slot 与 periodPair 映射不一致: " + normalizedSlot + " vs " + normalizedPair);
        }
        return fromSlot != null ? fromSlot : fromPair;
    }

    private Map<String, String> parseSlotMapping() {
        OpeningRuleEntity rule = openingRuleRepository.findFirstByCurrentTrueOrderByVersionSeqDesc().orElse(null);
        if (rule == null || rule.getSlotMappingJson() == null || rule.getSlotMappingJson().isBlank()) {
            return Map.of();
        }
        try {
            JsonNode root = objectMapper.readTree(rule.getSlotMappingJson());
            JsonNode doubleSlots = root.path("doubleSlots");
            if (!doubleSlots.isObject() || doubleSlots.isEmpty()) {
                return Map.of();
            }
            Map<String, String> map = new HashMap<>();
            doubleSlots.fields().forEachRemaining(entry -> {
                String pair = entry.getKey().trim().toUpperCase(Locale.ROOT);
                map.put(pair, pair);
                JsonNode slots = entry.getValue().path("slots");
                if (slots.isArray()) {
                    for (JsonNode s : slots) {
                        if (s.isTextual()) {
                            map.put(s.asText().trim().toUpperCase(Locale.ROOT), pair);
                        }
                    }
                }
            });
            return map;
        } catch (Exception ex) {
            log.warn("解析 opening_rule.slot_mapping_json 失败，回退默认双节段映射 ruleVersion={}",
                    rule.getRuleVersion(), ex);
            return Map.of();
        }
    }

    private static Map<String, List<String>> buildPairToSlots(Map<String, String> slotMapping) {
        Map<String, TreeSet<String>> grouped = new HashMap<>();
        for (Map.Entry<String, String> e : slotMapping.entrySet()) {
            String key = e.getKey();
            String pair = e.getValue();
            if (!key.equals(pair)) {
                grouped.computeIfAbsent(pair, k -> new TreeSet<>()).add(key);
            }
        }
        Map<String, List<String>> result = new HashMap<>();
        for (Map.Entry<String, TreeSet<String>> e : grouped.entrySet()) {
            result.put(e.getKey(), new ArrayList<>(e.getValue()));
        }
        return result;
    }

    private static List<String> resolveSlots(String periodPair, Map<String, List<String>> pairToSlots) {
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

    private static boolean isEffectiveRow(NoticeDetailEntity row) {
        return "VALID".equals(row.getRowStatus()) || "FIXED".equals(row.getRowStatus());
    }

    private static String buildNoticeTitle(NoticeEntity notice) {
        return String.format("%s %s %s %s 空闲教室公告",
                notice.getTargetDate(), notice.getBuildingId(), notice.getVenueCategory(), notice.getPeriodPair());
    }

    private static Instant latestInstant(Instant a, Instant b, Instant fallback) {
        Instant best = a;
        if (b != null && (best == null || b.isAfter(best))) {
            best = b;
        }
        return best != null ? best : fallback;
    }

    private static Map<String, Object> paginate(List<Map<String, Object>> all, int page, int pageSize) {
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

    private static AuthContext.Principal requireAllowedCaller() {
        AuthContext.Principal principal = AuthContext.get();
        if (principal == null || !principal.hasAnyRole(ALLOWED_ROLES)) {
            throw new BizException(ErrorCode.FORBIDDEN, "仅 SERVICE_C 与 RESOURCE_ADMIN 可调用 Agent 只读工具接口");
        }
        return principal;
    }

    private static void validatePaging(int page, int pageSize) {
        if (page < MIN_PAGE || page > MAX_PAGE) {
            throw new BizException(ErrorCode.BAD_REQUEST, "page 必须在 " + MIN_PAGE + " 到 " + MAX_PAGE + " 之间");
        }
        if (pageSize < MIN_PAGE_SIZE || pageSize > MAX_PAGE_SIZE) {
            throw new BizException(ErrorCode.BAD_REQUEST,
                    "pageSize 必须在 " + MIN_PAGE_SIZE + " 到 " + MAX_PAGE_SIZE + " 之间");
        }
    }

    private static String normalizeRequired(String raw, int maxLen, String name) {
        String value = normalizeOptional(raw, maxLen, name);
        if (value == null) {
            throw new BizException(ErrorCode.BAD_REQUEST, name + " 不能为空");
        }
        return value;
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
}
