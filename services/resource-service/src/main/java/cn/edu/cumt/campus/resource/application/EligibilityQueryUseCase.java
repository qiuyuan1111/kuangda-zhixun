package cn.edu.cumt.campus.resource.application;

import cn.edu.cumt.campus.resource.domain.exception.BizException;
import cn.edu.cumt.campus.resource.domain.exception.ErrorCode;
import cn.edu.cumt.campus.resource.domain.model.ApiTimeFormat;
import cn.edu.cumt.campus.resource.domain.policy.EligibilityPolicy;
import cn.edu.cumt.campus.resource.infrastructure.config.ShowcaseOverrideProvider;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.BuildingEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.ClassroomEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.NoticeScopeStateEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.OpeningRuleEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.RoomSlotEligibilityEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.BuildingRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.ClassroomRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.NoticeScopeStateRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.OpeningRuleRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.RoomSlotEligibilityRepository;
import cn.edu.cumt.campus.resource.infrastructure.security.AuthContext;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;

/**
 * 教室开放资格查询用例：实现 IF-A-01 资格清单分页查询与 IF-A-02 单室实时资格判定。
 */
@Service
public class EligibilityQueryUseCase {

    private static final Logger log = LoggerFactory.getLogger(EligibilityQueryUseCase.class);
    private static final DateTimeFormatter SNAPSHOT_DATE_FMT = DateTimeFormatter.ofPattern("yyyyMMdd");
    private static final String DEFAULT_RULE_VERSION = "RULE-2026-V1.0";
    private static final int MIN_PAGE = 1;
    private static final int MAX_PAGE = 10000;
    private static final int MIN_PAGE_SIZE = 1;
    private static final int MAX_PAGE_SIZE = 100;
    private static final Set<String> ELIGIBILITY_ALLOWED_ROLES = Set.of(
            "SERVICE_B", "SERVICE_C", "SERVICE_D", "SERVICE_E", "RESOURCE_ADMIN"
    );

    private final BuildingRepository buildingRepository;
    private final ClassroomRepository classroomRepository;
    private final NoticeScopeStateRepository scopeStateRepository;
    private final RoomSlotEligibilityRepository roomSlotEligibilityRepository;
    private final OpeningRuleRepository openingRuleRepository;
    private final ObjectMapper objectMapper;
    private final ShowcaseOverrideProvider showcaseOverrideProvider;

    public EligibilityQueryUseCase(BuildingRepository buildingRepository,
                                   ClassroomRepository classroomRepository,
                                   NoticeScopeStateRepository scopeStateRepository,
                                   RoomSlotEligibilityRepository roomSlotEligibilityRepository,
                                   OpeningRuleRepository openingRuleRepository,
                                   ObjectMapper objectMapper,
                                   ShowcaseOverrideProvider showcaseOverrideProvider) {
        this.buildingRepository = buildingRepository;
        this.classroomRepository = classroomRepository;
        this.scopeStateRepository = scopeStateRepository;
        this.roomSlotEligibilityRepository = roomSlotEligibilityRepository;
        this.openingRuleRepository = openingRuleRepository;
        this.objectMapper = objectMapper;
        this.showcaseOverrideProvider = showcaseOverrideProvider;
    }

    /**
     * IF-A-01：按日期、节次和可选楼栋返回开放资格清单及 unavailableScopes（R02 含 reason=SOURCE_UNAVAILABLE）。
     */
    @Transactional(readOnly = true)
    public Map<String, Object> listRoomEligibility(LocalDate date,
                                                   String slot,
                                                   String buildingId,
                                                   int page,
                                                   int pageSize) {
        requireEligibilityCaller();
        if (date == null) {
            throw new BizException(ErrorCode.BAD_REQUEST, "date 参数不能为空");
        }
        if (page < MIN_PAGE || page > MAX_PAGE) {
            throw new BizException(ErrorCode.BAD_REQUEST, "page 必须在 " + MIN_PAGE + " 到 " + MAX_PAGE + " 之间");
        }
        if (pageSize < MIN_PAGE_SIZE || pageSize > MAX_PAGE_SIZE) {
            throw new BizException(ErrorCode.BAD_REQUEST,
                    "pageSize 必须在 " + MIN_PAGE_SIZE + " 到 " + MAX_PAGE_SIZE + " 之间");
        }

        OpeningRuleEntity activeRule = openingRuleRepository.findFirstByCurrentTrueOrderByVersionSeqDesc().orElse(null);
        String ruleVersion = activeRule != null ? activeRule.getRuleVersion() : DEFAULT_RULE_VERSION;
        String periodPair = EligibilityPolicy.mapSlotToPeriodPair(slot, parseSlotMapping(activeRule));
        List<String> priorityOrder = parseDisablePriorityOrder(activeRule);

        String filterBuildingId = (buildingId != null && !buildingId.isBlank()) ? buildingId.trim() : null;
        if (filterBuildingId != null && filterBuildingId.length() > 16) {
            throw new BizException(ErrorCode.BAD_REQUEST, "building 参数长度超过上限（16）");
        }

        List<ClassroomEntity> classrooms;
        if (filterBuildingId != null) {
            buildingRepository.findByBuildingId(filterBuildingId)
                    .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "楼栋不存在: " + filterBuildingId));
            classrooms = classroomRepository.findByBuildingId(filterBuildingId);
        } else {
            classrooms = classroomRepository.findAll();
        }
        classrooms = classrooms.stream()
                .sorted(Comparator.comparing(ClassroomEntity::getRoomId))
                .toList();

        Map<String, BuildingEntity> buildingMap = buildingRepository.findAll().stream()
                .collect(Collectors.toMap(BuildingEntity::getBuildingId, b -> b, (a, b) -> a));

        List<NoticeScopeStateEntity> scopeStates = scopeStateRepository.findByTargetDateAndPeriodPair(date, periodPair);
        Map<String, NoticeScopeStateEntity> scopeStateMap = new HashMap<>();
        for (NoticeScopeStateEntity state : scopeStates) {
            scopeStateMap.put(scopeKey(state.getCampus(), state.getBuildingId(), state.getVenueCategory()), state);
        }

        List<String> roomIds = classrooms.stream().map(ClassroomEntity::getRoomId).toList();
        Map<String, RoomSlotEligibilityEntity> roomEligMap = roomIds.isEmpty()
                ? Map.of()
                : roomSlotEligibilityRepository.findByRoomIdInAndTargetDateAndPeriodPair(roomIds, date, periodPair)
                .stream()
                .collect(Collectors.toMap(RoomSlotEligibilityEntity::getRoomId, e -> e, (a, b) -> a));

        Instant now = Instant.now();
        List<Map<String, Object>> allItems = new ArrayList<>(classrooms.size());
        Map<String, String> snapshotFingerprints = new TreeMap<>();
        snapshotFingerprints.put("rule", ruleVersion);

        for (ClassroomEntity room : classrooms) {
            BuildingEntity building = buildingMap.get(room.getBuildingId());
            String campus = building != null ? building.getCampus() : "南湖校区";
            String buildingName = building != null ? building.getBuildingName() : room.getBuildingId();
            boolean buildingEnabled = building != null && building.isEnabled();

            String sKey = scopeKey(campus, room.getBuildingId(), room.getVenueCategory());
            NoticeScopeStateEntity scopeState = scopeStateMap.get(sKey);
            if (scopeState != null) {
                snapshotFingerprints.putIfAbsent("scope:" + sKey,
                        scopeState.getVersion() + ":" + scopeState.getSourceStatus() + ":"
                                + scopeState.getActiveNoticeVersion());
            }
            if (building != null) {
                snapshotFingerprints.putIfAbsent("bldg:" + building.getBuildingId(),
                        building.getVersion() + ":" + building.isEnabled());
            }
            snapshotFingerprints.put("room:" + room.getRoomId(),
                    room.getVersion() + ":" + room.isEnabled() + ":" + room.isTemporarilyClosed());

            RoomSlotEligibilityEntity slotElig = roomEligMap.get(room.getRoomId());
            boolean listedAvailable = slotElig != null && slotElig.isListedAvailable();
            EligibilityPolicy.Decision decision;
            if (showcaseOverrideProvider.isAlwaysOpenRoom(room.getRoomId())
                    && buildingEnabled
                    && room.isEnabled()
                    && !room.isTemporarilyClosed()) {
                decision = showcaseOverrideProvider.buildAlwaysOpenDecision(date, now);
                snapshotFingerprints.put("elig:" + room.getRoomId(),
                        "SHOWCASE:" + decision.noticeVersion() + ":"
                                + decision.validFrom() + ":" + decision.validTo());
            } else {
                snapshotFingerprints.put("elig:" + room.getRoomId(), slotElig == null ? "NONE"
                        : slotElig.isListedAvailable() + ":" + slotElig.getNoticeId() + ":"
                        + slotElig.getNoticeVersion() + ":" + slotElig.getCapturedAt() + ":"
                        + slotElig.getValidFrom() + ":" + slotElig.getValidTo());
                decision = EligibilityPolicy.evaluate(
                        buildingEnabled,
                        room.isEnabled(),
                        room.isTemporarilyClosed(),
                        scopeState != null ? scopeState.getSourceStatus() : null,
                        scopeState != null ? scopeState.getActiveNoticeVersion() : null,
                        scopeState != null && scopeState.isActiveIsZeroEmpty(),
                        scopeState != null ? scopeState.getActiveValidFrom() : null,
                        scopeState != null ? scopeState.getActiveValidTo() : null,
                        listedAvailable,
                        now,
                        priorityOrder
                );
            }
            snapshotFingerprints.put("decision:" + room.getRoomId(),
                    decision.eligibility() + ":" + (decision.reason() == null ? "" : decision.reason())
                            + ":" + (decision.noticeVersion() == null ? "" : decision.noticeVersion()));

            Map<String, Object> item = new LinkedHashMap<>();
            item.put("roomId", room.getRoomId());
            item.put("buildingId", room.getBuildingId());
            item.put("buildingName", buildingName);
            item.put("floor", (int) room.getFloorNo());
            item.put("roomNo", room.getRoomNo());
            item.put("venueCategory", room.getVenueCategory());
            item.put("eligibility", decision.eligibility());
            item.put("reason", decision.reason());
            item.put("temporarilyClosed", room.isTemporarilyClosed());
            item.put("noticeVersion", decision.noticeVersion());
            item.put("ruleVersion", ruleVersion);
            item.put("validFrom", formatInstant(decision.validFrom()));
            item.put("validTo", formatInstant(decision.validTo()));
            allItems.add(item);
        }

        List<Map<String, Object>> unavailableScopes = scopeStates.stream()
                .filter(s -> filterBuildingId == null || filterBuildingId.equals(s.getBuildingId()))
                .peek(s -> {
                    String sKey = scopeKey(s.getCampus(), s.getBuildingId(), s.getVenueCategory());
                    snapshotFingerprints.putIfAbsent("scope:" + sKey,
                            s.getVersion() + ":" + s.getSourceStatus() + ":" + s.getActiveNoticeVersion());
                })
                .filter(s -> EligibilityPolicy.REASON_SOURCE_UNAVAILABLE.equals(s.getSourceStatus()))
                .sorted(Comparator.comparing(NoticeScopeStateEntity::getBuildingId)
                        .thenComparing(NoticeScopeStateEntity::getVenueCategory))
                .map(s -> {
                    Map<String, Object> scopeItem = new LinkedHashMap<>();
                    scopeItem.put("campus", s.getCampus());
                    scopeItem.put("buildingId", s.getBuildingId());
                    scopeItem.put("venueCategory", s.getVenueCategory());
                    scopeItem.put("date", s.getTargetDate().toString());
                    scopeItem.put("periodPair", s.getPeriodPair());
                    scopeItem.put("reason", EligibilityPolicy.REASON_SOURCE_UNAVAILABLE);
                    return scopeItem;
                })
                .toList();

        int total = allItems.size();
        long offset = (long) (page - 1) * pageSize;
        int fromIndex = offset >= total ? total : (int) offset;
        int toIndex = (int) Math.min((long) fromIndex + pageSize, total);
        List<Map<String, Object>> pagedItems = allItems.subList(fromIndex, toIndex);

        String snapshotVersion = computeSnapshotVersion(date, periodPair, snapshotFingerprints);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("items", pagedItems);
        result.put("unavailableScopes", unavailableScopes);
        result.put("snapshotVersion", snapshotVersion);
        result.put("page", page);
        result.put("pageSize", pageSize);
        result.put("total", total);
        return result;
    }

    /**
     * IF-A-02：单间教室自习资格校验（严格二态与 6 类原因码）。
     */
    @Transactional(readOnly = true)
    public Map<String, Object> getRoomEligibility(String roomId, LocalDate date, String slot) {
        requireEligibilityCaller();
        if (roomId == null || roomId.isBlank() || roomId.trim().length() > 64) {
            throw new BizException(ErrorCode.BAD_REQUEST, "roomId 不能为空且长度不超过 64");
        }
        if (date == null) {
            throw new BizException(ErrorCode.BAD_REQUEST, "date 参数不能为空");
        }

        OpeningRuleEntity activeRule = openingRuleRepository.findFirstByCurrentTrueOrderByVersionSeqDesc().orElse(null);
        String ruleVersion = activeRule != null ? activeRule.getRuleVersion() : DEFAULT_RULE_VERSION;
        String periodPair = EligibilityPolicy.mapSlotToPeriodPair(slot, parseSlotMapping(activeRule));
        List<String> priorityOrder = parseDisablePriorityOrder(activeRule);
        String normalizedSlot = slot.trim().toUpperCase(Locale.ROOT);

        ClassroomEntity room = classroomRepository.findByRoomId(roomId.trim())
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "教室不存在: " + roomId));
        BuildingEntity building = buildingRepository.findByBuildingId(room.getBuildingId())
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "所属楼栋不存在: " + room.getBuildingId()));

        NoticeScopeStateEntity scopeState = scopeStateRepository
                .findByCampusAndBuildingIdAndVenueCategoryAndTargetDateAndPeriodPair(
                        building.getCampus(), room.getBuildingId(), room.getVenueCategory(), date, periodPair)
                .orElse(null);

        RoomSlotEligibilityEntity slotElig = roomSlotEligibilityRepository
                .findByRoomIdAndTargetDateAndPeriodPair(room.getRoomId(), date, periodPair)
                .orElse(null);

        Instant now = Instant.now();
        EligibilityPolicy.Decision decision;
        if (showcaseOverrideProvider.isAlwaysOpenRoom(room.getRoomId())
                && building.isEnabled()
                && room.isEnabled()
                && !room.isTemporarilyClosed()) {
            decision = showcaseOverrideProvider.buildAlwaysOpenDecision(date, now);
        } else {
            decision = EligibilityPolicy.evaluate(
                    building.isEnabled(),
                    room.isEnabled(),
                    room.isTemporarilyClosed(),
                    scopeState != null ? scopeState.getSourceStatus() : null,
                    scopeState != null ? scopeState.getActiveNoticeVersion() : null,
                    scopeState != null && scopeState.isActiveIsZeroEmpty(),
                    scopeState != null ? scopeState.getActiveValidFrom() : null,
                    scopeState != null ? scopeState.getActiveValidTo() : null,
                    slotElig != null && slotElig.isListedAvailable(),
                    now,
                    priorityOrder
            );
        }

        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("roomId", room.getRoomId());
        detail.put("date", date.toString());
        detail.put("slot", normalizedSlot);
        detail.put("periodPair", periodPair);
        detail.put("eligibility", decision.eligibility());
        detail.put("reason", decision.reason());
        detail.put("noticeVersion", decision.noticeVersion());
        detail.put("ruleVersion", ruleVersion);
        detail.put("validFrom", formatInstant(decision.validFrom()));
        detail.put("validTo", formatInstant(decision.validTo()));
        return detail;
    }

    private void requireEligibilityCaller() {
        AuthContext.Principal principal = AuthContext.get();
        if (principal == null || !principal.hasAnyRole(ELIGIBILITY_ALLOWED_ROLES)) {
            throw new BizException(ErrorCode.FORBIDDEN, "仅内部服务身份（B/C/D/E）或资源管理员可查询开放资格");
        }
    }

    private Map<String, String> parseSlotMapping(OpeningRuleEntity rule) {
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

    /** 解析 disablePolicy.priorityOrder；缺省或非法时回落冻结默认优先级。 */
    private List<String> parseDisablePriorityOrder(OpeningRuleEntity rule) {
        if (rule == null || rule.getDisablePolicyJson() == null || rule.getDisablePolicyJson().isBlank()) {
            return EligibilityPolicy.DEFAULT_PRIORITY_ORDER;
        }
        try {
            JsonNode root = objectMapper.readTree(rule.getDisablePolicyJson());
            JsonNode priorityNode = root.path("priorityOrder");
            if (!priorityNode.isArray() || priorityNode.isEmpty()) {
                return EligibilityPolicy.DEFAULT_PRIORITY_ORDER;
            }
            List<String> tokens = new ArrayList<>();
            priorityNode.forEach(node -> {
                if (node.isTextual()) {
                    tokens.add(node.asText());
                }
            });
            return EligibilityPolicy.normalizePriorityOrder(tokens);
        } catch (Exception e) {
            log.warn("disablePolicy.priorityOrder 解析失败，回落默认优先级: {}", e.getMessage());
            return EligibilityPolicy.DEFAULT_PRIORITY_ORDER;
        }
    }

    private static String computeSnapshotVersion(LocalDate date, String periodPair, Map<String, String> fingerprints) {
        try {
            StringBuilder sb = new StringBuilder();
            for (Map.Entry<String, String> e : fingerprints.entrySet()) {
                sb.append(e.getKey()).append('=').append(e.getValue()).append(';');
            }
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            String digest = HexFormat.of().formatHex(md.digest(sb.toString().getBytes(StandardCharsets.UTF_8)));
            return String.format("SNAP-%s-%s-%s",
                    SNAPSHOT_DATE_FMT.format(date),
                    periodPair.replace("-", ""),
                    digest.substring(0, 12).toUpperCase(Locale.ROOT));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("计算 snapshotVersion 失败", e);
        }
    }

    private static String scopeKey(String campus, String buildingId, String venueCategory) {
        return campus + "|" + buildingId + "|" + venueCategory;
    }

    private static String formatInstant(Instant instant) {
        if (instant == null) {
            return null;
        }
        return ApiTimeFormat.format(instant);
    }
}
