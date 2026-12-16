package cn.edu.cumt.campus.resource.application;

import cn.edu.cumt.campus.resource.domain.exception.BizException;
import cn.edu.cumt.campus.resource.domain.exception.ErrorCode;
import cn.edu.cumt.campus.resource.domain.policy.EligibilityPolicy;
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
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

@Service
public class EligibilityQueryUseCase {

    private static final ZoneId CAMPUS_ZONE = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter SNAPSHOT_DATE_FMT = DateTimeFormatter.ofPattern("yyyyMMdd");
    private static final String DEFAULT_RULE_VERSION = "RULE-2026-V1.0";
    private static final Set<String> ELIGIBILITY_ALLOWED_ROLES = Set.of(
            "SERVICE", "SERVICE_B", "SERVICE_C", "SERVICE_D", "SERVICE_E", "RESOURCE_ADMIN"
    );

    private final BuildingRepository buildingRepository;
    private final ClassroomRepository classroomRepository;
    private final NoticeScopeStateRepository scopeStateRepository;
    private final RoomSlotEligibilityRepository roomSlotEligibilityRepository;
    private final OpeningRuleRepository openingRuleRepository;

    public EligibilityQueryUseCase(BuildingRepository buildingRepository,
                                   ClassroomRepository classroomRepository,
                                   NoticeScopeStateRepository scopeStateRepository,
                                   RoomSlotEligibilityRepository roomSlotEligibilityRepository,
                                   OpeningRuleRepository openingRuleRepository) {
        this.buildingRepository = buildingRepository;
        this.classroomRepository = classroomRepository;
        this.scopeStateRepository = scopeStateRepository;
        this.roomSlotEligibilityRepository = roomSlotEligibilityRepository;
        this.openingRuleRepository = openingRuleRepository;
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
        if (page < 1) {
            throw new BizException(ErrorCode.BAD_REQUEST, "page 必须大于等于 1");
        }
        if (pageSize < 1 || pageSize > 100) {
            throw new BizException(ErrorCode.BAD_REQUEST, "pageSize 必须在 1 到 100 之间");
        }

        String periodPair = EligibilityPolicy.mapSlotToPeriodPair(slot);
        String filterBuildingId = (buildingId != null && !buildingId.isBlank()) ? buildingId.trim() : null;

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

        String ruleVersion = currentRuleVersion();
        Instant now = Instant.now();

        List<Map<String, Object>> allItems = new ArrayList<>(classrooms.size());
        long maxVersionSum = 0L;
        for (ClassroomEntity room : classrooms) {
            BuildingEntity building = buildingMap.get(room.getBuildingId());
            String campus = building != null ? building.getCampus() : "南湖校区";
            String buildingName = building != null ? building.getBuildingName() : room.getBuildingId();
            boolean buildingEnabled = building != null && building.isEnabled();

            NoticeScopeStateEntity scopeState = scopeStateMap.get(
                    scopeKey(campus, room.getBuildingId(), room.getVenueCategory()));
            if (scopeState != null && scopeState.getVersion() != null) {
                maxVersionSum += scopeState.getVersion();
            }
            RoomSlotEligibilityEntity slotElig = roomEligMap.get(room.getRoomId());
            boolean listedAvailable = slotElig != null && slotElig.isListedAvailable();

            EligibilityPolicy.Decision decision = EligibilityPolicy.evaluate(
                    buildingEnabled,
                    room.isEnabled(),
                    room.isTemporarilyClosed(),
                    scopeState != null ? scopeState.getSourceStatus() : null,
                    scopeState != null ? scopeState.getActiveNoticeVersion() : null,
                    scopeState != null && scopeState.isActiveIsZeroEmpty(),
                    scopeState != null ? scopeState.getActiveValidFrom() : null,
                    scopeState != null ? scopeState.getActiveValidTo() : null,
                    listedAvailable,
                    now
            );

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
                .filter(s -> EligibilityPolicy.REASON_SOURCE_UNAVAILABLE.equals(s.getSourceStatus()))
                .filter(s -> filterBuildingId == null || filterBuildingId.equals(s.getBuildingId()))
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
        int fromIndex = Math.min((page - 1) * pageSize, total);
        int toIndex = Math.min(fromIndex + pageSize, total);
        List<Map<String, Object>> pagedItems = allItems.subList(fromIndex, toIndex);

        String snapshotVersion = String.format("SNAP-%s-%s-%05d",
                SNAPSHOT_DATE_FMT.format(date),
                periodPair.replace("-", ""),
                maxVersionSum);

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
        if (roomId == null || roomId.isBlank()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "roomId 不能为空");
        }
        if (date == null) {
            throw new BizException(ErrorCode.BAD_REQUEST, "date 参数不能为空");
        }

        String periodPair = EligibilityPolicy.mapSlotToPeriodPair(slot);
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

        EligibilityPolicy.Decision decision = EligibilityPolicy.evaluate(
                building.isEnabled(),
                room.isEnabled(),
                room.isTemporarilyClosed(),
                scopeState != null ? scopeState.getSourceStatus() : null,
                scopeState != null ? scopeState.getActiveNoticeVersion() : null,
                scopeState != null && scopeState.isActiveIsZeroEmpty(),
                scopeState != null ? scopeState.getActiveValidFrom() : null,
                scopeState != null ? scopeState.getActiveValidTo() : null,
                slotElig != null && slotElig.isListedAvailable(),
                Instant.now()
        );

        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("roomId", room.getRoomId());
        detail.put("date", date.toString());
        detail.put("slot", slot.trim());
        detail.put("periodPair", periodPair);
        detail.put("eligibility", decision.eligibility());
        detail.put("reason", decision.reason());
        detail.put("noticeVersion", decision.noticeVersion());
        detail.put("ruleVersion", currentRuleVersion());
        detail.put("validFrom", formatInstant(decision.validFrom()));
        detail.put("validTo", formatInstant(decision.validTo()));
        return detail;
    }

    private void requireEligibilityCaller() {
        AuthContext.Principal principal = AuthContext.get();
        if (principal == null || !ELIGIBILITY_ALLOWED_ROLES.contains(principal.role())) {
            throw new BizException(ErrorCode.FORBIDDEN, "仅内部服务身份（B/C/D/E）或资源管理员可查询开放资格");
        }
    }

    private String currentRuleVersion() {
        return openingRuleRepository.findFirstByCurrentTrueOrderByVersionSeqDesc()
                .map(OpeningRuleEntity::getRuleVersion)
                .orElse(DEFAULT_RULE_VERSION);
    }

    private static String scopeKey(String campus, String buildingId, String venueCategory) {
        return campus + "|" + buildingId + "|" + venueCategory;
    }

    private static String formatInstant(Instant instant) {
        if (instant == null) {
            return null;
        }
        return instant.atZone(CAMPUS_ZONE).toOffsetDateTime().toString();
    }
}
