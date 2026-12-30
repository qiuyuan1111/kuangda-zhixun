package cn.edu.cumt.campus.resource.application;

import cn.edu.cumt.campus.resource.domain.exception.BizException;
import cn.edu.cumt.campus.resource.domain.exception.ErrorCode;
import cn.edu.cumt.campus.resource.domain.model.ApiTimeFormat;
import cn.edu.cumt.campus.resource.domain.port.EventPublisher;
import cn.edu.cumt.campus.resource.domain.port.IdempotencyStore;
import cn.edu.cumt.campus.resource.infrastructure.config.ShowcaseOverrideProvider;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.BuildingEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.ClassroomEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.ResourceAuditLogEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.SeatLayoutEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.SeatPositionEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.BuildingRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.ClassroomRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.ResourceAuditLogRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.SeatLayoutRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.SeatPositionRepository;
import cn.edu.cumt.campus.resource.infrastructure.security.AuthContext;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * 楼栋、教室基础台账与无编号座位布局管理用例（IF-A-03 / 08 / 09 / 12 与 A-API-13~16）。
 */
@Service
public class ResourceManagementUseCase {

    private static final int MAX_SMALLINT_UNSIGNED = 65535;
    private static final int DECIMAL_8_4_SCALE = 4;
    private static final BigDecimal MAX_DECIMAL_8_4 = new BigDecimal("9999.9999");
    private static final Set<String> VALID_BUILDING_TYPES = Set.of("DORM", "CANTEEN", "TEACHING");
    private static final Set<String> BUILDING_LIST_ALLOWED_ROLES = Set.of("SERVICE_C", "RESOURCE_ADMIN");
    private static final Set<String> LAYOUT_READ_ALLOWED_ROLES = Set.of(
            "SERVICE_B", "SERVICE_D", "SERVICE_E", "RESOURCE_ADMIN"
    );
    private static final Set<String> CREATE_BUILDING_FIELDS = Set.of(
            "buildingId", "buildingName", "buildingType", "academicBuildingCode", "campus");
    private static final Set<String> PATCH_BUILDING_FIELDS = Set.of("enabled", "version", "reason");
    private static final Set<String> CREATE_CLASSROOM_FIELDS = Set.of(
            "roomId", "buildingId", "floor", "roomNo", "academicVenueName", "venueCategory");
    private static final Set<String> PATCH_ROOM_FIELDS = Set.of(
            "enabled", "temporarilyClosed", "closeReason", "version");
    private static final Set<String> PUBLISH_LAYOUT_FIELDS = Set.of(
            "baseLayoutVersion", "gridRows", "gridCols", "changeSummary", "seats");
    private static final Set<String> SEAT_POSITION_FIELDS = Set.of("posId", "row", "col", "x", "y", "prevPosId");

    private final BuildingRepository buildingRepository;
    private final ClassroomRepository classroomRepository;
    private final SeatLayoutRepository seatLayoutRepository;
    private final SeatPositionRepository seatPositionRepository;
    private final ResourceAuditLogRepository auditLogRepository;
    private final EventPublisher eventPublisher;
    private final IdempotencyStore idempotencyStore;
    private final ObjectMapper objectMapper;
    private final ShowcaseOverrideProvider showcaseOverrideProvider;

    public ResourceManagementUseCase(BuildingRepository buildingRepository,
                                     ClassroomRepository classroomRepository,
                                     SeatLayoutRepository seatLayoutRepository,
                                     SeatPositionRepository seatPositionRepository,
                                     ResourceAuditLogRepository auditLogRepository,
                                     EventPublisher eventPublisher,
                                     IdempotencyStore idempotencyStore,
                                     ObjectMapper objectMapper,
                                     ShowcaseOverrideProvider showcaseOverrideProvider) {
        this.buildingRepository = buildingRepository;
        this.classroomRepository = classroomRepository;
        this.seatLayoutRepository = seatLayoutRepository;
        this.seatPositionRepository = seatPositionRepository;
        this.auditLogRepository = auditLogRepository;
        this.eventPublisher = eventPublisher;
        this.idempotencyStore = idempotencyStore;
        this.objectMapper = objectMapper;
        this.showcaseOverrideProvider = showcaseOverrideProvider;
    }

    /**
     * IF-A-12：获取启用楼栋名称与类型清单（严禁返回坐标与楼栋总层数）。
     */
    @Transactional(readOnly = true)
    public Map<String, Object> listBuildings(boolean includeDisabled) {
        AuthContext.Principal principal = requireRole(BUILDING_LIST_ALLOWED_ROLES, "无权访问楼栋名称清单");
        if (includeDisabled && !principal.hasRole("RESOURCE_ADMIN")) {
            throw new BizException(ErrorCode.FORBIDDEN, "仅 RESOURCE_ADMIN 允许传 includeDisabled=true");
        }
        List<Map<String, Object>> items = buildingRepository.findAll().stream()
                .filter(b -> includeDisabled || b.isEnabled())
                .sorted(Comparator.comparing(BuildingEntity::getBuildingId))
                .map(b -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("buildingId", b.getBuildingId());
                    m.put("buildingName", b.getBuildingName());
                    m.put("buildingType", b.getBuildingType());
                    return m;
                })
                .toList();
        return Map.of("items", items);
    }

    /**
     * A-API-13：新增楼栋基础信息（带 Idempotency-Key 幂等与审计）。
     */
    @Transactional(rollbackFor = Exception.class)
    @SuppressWarnings("unchecked")
    public Map<String, Object> createBuilding(Map<String, Object> body, String idempotencyKey) {
        AuthContext.Principal principal = requireAdmin();
        requireIdempotencyKey(idempotencyKey);

        String requestHash = hashObject(body);
        Optional<Map> existing = idempotencyStore.findExisting(
                principal.operatorId(), "POST:/api/v1/resource/buildings", idempotencyKey, requestHash, Map.class);
        if (existing.isPresent()) {
            return existing.get();
        }

        rejectUnknownFields(body, CREATE_BUILDING_FIELDS, "A-API-13");
        String buildingId = requireNonBlankString(body, "buildingId", 16);
        String buildingName = requireNonBlankString(body, "buildingName", 64);
        String buildingType = requireNonBlankString(body, "buildingType", 16);
        if (!VALID_BUILDING_TYPES.contains(buildingType)) {
            throw new BizException(ErrorCode.BAD_REQUEST, "buildingType 必须是 DORM / CANTEEN / TEACHING");
        }
        String academicCode = body.get("academicBuildingCode") != null
                ? body.get("academicBuildingCode").toString().trim() : null;
        if (academicCode != null && academicCode.isEmpty()) {
            academicCode = null;
        }
        if (academicCode != null && academicCode.length() > 32) {
            throw new BizException(ErrorCode.BAD_REQUEST, "academicBuildingCode 长度不能超过 32");
        }
        String campus = body.get("campus") != null && !body.get("campus").toString().isBlank()
                ? body.get("campus").toString().trim() : "南湖校区";
        if (campus.length() > 32) {
            throw new BizException(ErrorCode.BAD_REQUEST, "campus 长度不能超过 32");
        }

        if (buildingRepository.findByBuildingId(buildingId).isPresent()) {
            throw new BizException(ErrorCode.CONFLICT, "buildingId 已存在: " + buildingId);
        }
        if (academicCode != null
                && buildingRepository.findByCampusAndAcademicBuildingCode(campus, academicCode).isPresent()) {
            throw new BizException(ErrorCode.CONFLICT,
                    "同校区下 academicBuildingCode 已存在: " + campus + "/" + academicCode);
        }

        Instant now = Instant.now();
        BuildingEntity entity = new BuildingEntity();
        entity.setBuildingId(buildingId);
        entity.setBuildingName(buildingName);
        entity.setBuildingType(buildingType);
        entity.setAcademicBuildingCode(academicCode);
        entity.setCampus(campus);
        entity.setEnabled(true);
        entity.setVersion(1L);
        entity.setEffectiveAt(now);
        entity.setCreatedAt(now);
        entity.setUpdatedAt(now);
        buildingRepository.saveAndFlush(entity);

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("buildingId", entity.getBuildingId());
        response.put("buildingName", entity.getBuildingName());
        response.put("buildingType", entity.getBuildingType());
        response.put("enabled", entity.isEnabled());
        response.put("version", entity.getVersion());
        response.put("createdAt", toIso(entity.getCreatedAt()));

        writeAudit("RESOURCE", "CREATE_BUILDING", "BUILDING", buildingId, null, response, principal);
        idempotencyStore.saveRecord(principal.operatorId(), "POST:/api/v1/resource/buildings",
                idempotencyKey, requestHash, response);
        return response;
    }

    /**
     * IF-A-08：教学楼停用或重新启用（R12 强校验必填 version 乐观锁 + 同事务 Outbox）。
     */
    @Transactional(rollbackFor = Exception.class)
    @SuppressWarnings("unchecked")
    public Map<String, Object> patchBuildingStatus(String buildingId, Map<String, Object> body, String idempotencyKey) {
        AuthContext.Principal principal = requireAdmin();
        requireIdempotencyKey(idempotencyKey);

        String endpoint = "PATCH:/api/v1/resource/buildings/" + buildingId;
        String requestHash = hashObject(body);
        Optional<Map> existing = idempotencyStore.findExisting(
                principal.operatorId(), endpoint, idempotencyKey, requestHash, Map.class);
        if (existing.isPresent()) {
            return existing.get();
        }

        rejectUnknownFields(body, PATCH_BUILDING_FIELDS, "IF-A-08");
        Boolean enabled = requireBoolean(body, "enabled");
        Long expectedVersion = requireVersion(body);
        String reason = body.get("reason") != null ? body.get("reason").toString().trim() : null;
        if (reason != null && reason.length() > 255) {
            throw new BizException(ErrorCode.BAD_REQUEST, "reason 长度不能超过 255");
        }

        BuildingEntity entity = buildingRepository.findByBuildingId(buildingId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "楼栋不存在: " + buildingId));
        if (!expectedVersion.equals(entity.getVersion())) {
            throw new BizException(ErrorCode.CONFLICT,
                    "楼栋版本冲突，期望 version=" + expectedVersion + "，当前 version=" + entity.getVersion());
        }

        Map<String, Object> before = Map.of("enabled", entity.isEnabled(), "version", entity.getVersion());
        Instant now = Instant.now();
        entity.setEnabled(enabled);
        entity.setEffectiveAt(now);
        entity.setUpdatedAt(now);
        BuildingEntity saved = buildingRepository.saveAndFlush(entity);

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("buildingId", saved.getBuildingId());
        response.put("enabled", saved.isEnabled());
        response.put("version", saved.getVersion());
        response.put("effectiveAt", toIso(saved.getEffectiveAt()));

        writeAudit("RESOURCE", enabled ? "ENABLE_BUILDING" : "DISABLE_BUILDING",
                "BUILDING", buildingId, before, response, principal);
        eventPublisher.publishRoomEligibilityChanged(
                "BUILDING", buildingId, null, null, null, null, null, null,
                saved.getVersion(), reason != null ? reason : (enabled ? "楼栋启用" : "楼栋停用"),
                now, principal.traceId()
        );
        idempotencyStore.saveRecord(principal.operatorId(), endpoint, idempotencyKey, requestHash, response);
        return response;
    }

    /**
     * A-API-14：新增教室基础台账（校验同楼宇 roomNo 唯一及教务场地名唯一）。
     */
    @Transactional(rollbackFor = Exception.class)
    @SuppressWarnings("unchecked")
    public Map<String, Object> createClassroom(Map<String, Object> body, String idempotencyKey) {
        AuthContext.Principal principal = requireAdmin();
        requireIdempotencyKey(idempotencyKey);

        String requestHash = hashObject(body);
        Optional<Map> existing = idempotencyStore.findExisting(
                principal.operatorId(), "POST:/api/v1/resource/rooms", idempotencyKey, requestHash, Map.class);
        if (existing.isPresent()) {
            return existing.get();
        }

        rejectUnknownFields(body, CREATE_CLASSROOM_FIELDS, "A-API-14");
        String roomId = requireNonBlankString(body, "roomId", 64);
        String buildingId = requireNonBlankString(body, "buildingId", 16);
        int floor = requireExactIntInRange(body, "floor", Short.MIN_VALUE, Short.MAX_VALUE);
        String roomNo = requireNonBlankString(body, "roomNo", 32);
        String academicVenueName = requireNonBlankString(body, "academicVenueName", 64);
        String venueCategory = requireNonBlankString(body, "venueCategory", 32);

        buildingRepository.findByBuildingId(buildingId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "所属楼栋不存在: " + buildingId));
        if (classroomRepository.findByRoomId(roomId).isPresent()) {
            throw new BizException(ErrorCode.CONFLICT, "roomId 已存在: " + roomId);
        }
        if (classroomRepository.existsByBuildingIdAndRoomNo(buildingId, roomNo)) {
            throw new BizException(ErrorCode.CONFLICT, "同楼宇 roomNo 已存在: " + buildingId + "/" + roomNo);
        }
        if (classroomRepository.findByBuildingIdAndVenueCategoryAndAcademicVenueName(
                buildingId, venueCategory, academicVenueName).isPresent()) {
            throw new BizException(ErrorCode.CONFLICT, "同楼宇同场地类别下教务场地名已存在: " + academicVenueName);
        }

        Instant now = Instant.now();
        ClassroomEntity room = new ClassroomEntity();
        room.setRoomId(roomId);
        room.setBuildingId(buildingId);
        room.setFloorNo((short) floor);
        room.setRoomNo(roomNo);
        room.setAcademicVenueName(academicVenueName);
        room.setVenueCategory(venueCategory);
        room.setEnabled(true);
        room.setTemporarilyClosed(false);
        room.setVersion(1L);
        room.setEffectiveAt(now);
        room.setCreatedAt(now);
        room.setUpdatedAt(now);
        classroomRepository.saveAndFlush(room);

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("roomId", room.getRoomId());
        response.put("buildingId", room.getBuildingId());
        response.put("floor", (int) room.getFloorNo());
        response.put("roomNo", room.getRoomNo());
        response.put("venueCategory", room.getVenueCategory());
        response.put("enabled", room.isEnabled());
        response.put("temporarilyClosed", room.isTemporarilyClosed());
        response.put("version", room.getVersion());

        writeAudit("RESOURCE", "CREATE_CLASSROOM", "ROOM", roomId, null, response, principal);
        idempotencyStore.saveRecord(principal.operatorId(), "POST:/api/v1/resource/rooms",
                idempotencyKey, requestHash, response);
        return response;
    }

    /**
     * IF-A-09：教室启停与临时关闭/恢复管理（R12 强校验必填 version + 同事务 Outbox）。
     */
    @Transactional(rollbackFor = Exception.class)
    @SuppressWarnings("unchecked")
    public Map<String, Object> patchRoomStatus(String roomId, Map<String, Object> body, String idempotencyKey) {
        AuthContext.Principal principal = requireAdmin();
        requireIdempotencyKey(idempotencyKey);

        String endpoint = "PATCH:/api/v1/resource/rooms/" + roomId;
        String requestHash = hashObject(body);
        Optional<Map> existing = idempotencyStore.findExisting(
                principal.operatorId(), endpoint, idempotencyKey, requestHash, Map.class);
        if (existing.isPresent()) {
            return existing.get();
        }

        rejectUnknownFields(body, PATCH_ROOM_FIELDS, "IF-A-09");
        Long expectedVersion = requireVersion(body);
        Boolean enabled = body.containsKey("enabled") ? requireBoolean(body, "enabled") : null;
        Boolean temporarilyClosed = body.containsKey("temporarilyClosed")
                ? requireBoolean(body, "temporarilyClosed") : null;
        if (enabled == null && temporarilyClosed == null) {
            throw new BizException(ErrorCode.BAD_REQUEST, "enabled 与 temporarilyClosed 至少需要传一项");
        }
        if (body.get("closeReason") != null && body.get("closeReason").toString().trim().length() > 255) {
            throw new BizException(ErrorCode.BAD_REQUEST, "closeReason 长度不能超过 255");
        }

        ClassroomEntity room = classroomRepository.findByRoomId(roomId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "教室不存在: " + roomId));
        if (!expectedVersion.equals(room.getVersion())) {
            throw new BizException(ErrorCode.CONFLICT,
                    "教室版本冲突，期望 version=" + expectedVersion + "，当前 version=" + room.getVersion());
        }

        Map<String, Object> before = Map.of(
                "enabled", room.isEnabled(),
                "temporarilyClosed", room.isTemporarilyClosed(),
                "version", room.getVersion()
        );

        Instant now = Instant.now();
        if (enabled != null) {
            room.setEnabled(enabled);
        }
        if (body.containsKey("closeReason")) {
            Object cr = body.get("closeReason");
            room.setCloseReason(cr == null ? null : cr.toString().trim());
        }
        if (temporarilyClosed != null) {
            room.setTemporarilyClosed(temporarilyClosed);
            if (Boolean.FALSE.equals(temporarilyClosed)) {
                room.setCloseReason(null);
            }
        }
        room.setEffectiveAt(now);
        room.setUpdatedAt(now);
        ClassroomEntity saved = classroomRepository.saveAndFlush(room);

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("roomId", saved.getRoomId());
        response.put("enabled", saved.isEnabled());
        response.put("temporarilyClosed", saved.isTemporarilyClosed());
        response.put("version", saved.getVersion());
        response.put("effectiveAt", toIso(saved.getEffectiveAt()));

        String actionReason = saved.getCloseReason() != null ? saved.getCloseReason()
                : (saved.isTemporarilyClosed() ? "教室临时关闭" : (saved.isEnabled() ? "教室状态恢复" : "教室停用"));
        writeAudit("RESOURCE", "PATCH_ROOM_STATUS", "ROOM", roomId, before, response, principal);
        eventPublisher.publishRoomEligibilityChanged(
                "ROOM", saved.getBuildingId(), saved.getRoomId(), null, null,
                null, null, null, saved.getVersion(), actionReason, now, principal.traceId()
        );
        idempotencyStore.saveRecord(principal.operatorId(), endpoint, idempotencyKey, requestHash, response);
        return response;
    }

    /**
     * IF-A-03：获取教室座位布局与内部位置标识（严禁普通学生访问）。
     */
    @Transactional(readOnly = true)
    public Map<String, Object> getRoomLayout(String roomId, Integer version) {
        requireRole(LAYOUT_READ_ALLOWED_ROLES, "严禁普通学生直接访问含 posId 的座位布局");
        classroomRepository.findByRoomId(roomId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "教室不存在: " + roomId));

        if (version != null && version < 1) {
            throw new BizException(ErrorCode.BAD_REQUEST, "version 必须是正整数");
        }
        Optional<Map<String, Object>> showcaseLayout = showcaseOverrideProvider.getShowcaseLayout(roomId, version);
        if (showcaseLayout.isPresent()) {
            return showcaseLayout.get();
        }

        SeatLayoutEntity layout;
        if (version != null) {
            layout = seatLayoutRepository.findByRoomIdAndLayoutVersion(roomId, version)
                    .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND,
                            "未找到指定布局版本: " + roomId + " v" + version));
        } else {
            layout = seatLayoutRepository.findFirstByRoomIdAndStatusOrderByLayoutVersionDesc(roomId, "PUBLISHED")
                    .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "教室尚无已发布布局: " + roomId));
        }

        List<SeatPositionEntity> positions = seatPositionRepository
                .findByRoomIdAndLayoutVersionOrderByRowNoAscColNoAsc(roomId, layout.getLayoutVersion());
        return buildRoomLayoutData(layout, positions);
    }

    /**
     * A-API-15：查询教室座位布局版本历史。
     */
    @Transactional(readOnly = true)
    public Map<String, Object> listRoomLayouts(String roomId) {
        requireRole(LAYOUT_READ_ALLOWED_ROLES, "无权查看教室布局版本历史");
        classroomRepository.findByRoomId(roomId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "教室不存在: " + roomId));

        List<Map<String, Object>> items = seatLayoutRepository.findByRoomIdOrderByLayoutVersionDesc(roomId)
                .stream()
                .map(l -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("layoutVersion", l.getLayoutVersion());
                    m.put("capacity", l.getCapacity());
                    m.put("status", l.getStatus());
                    m.put("changeSummary", l.getChangeSummary());
                    m.put("publishedAt", l.getPublishedAt() == null ? null : toIso(l.getPublishedAt()));
                    return m;
                })
                .toList();

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("roomId", roomId);
        result.put("items", items);
        return result;
    }

    /**
     * A-API-16：发布新版无编号座位布局（旧版置 ARCHIVED 不覆盖，同事务写 campus.layout.changed.v1 Outbox）。
     */
    @Transactional(rollbackFor = Exception.class)
    @SuppressWarnings("unchecked")
    public Map<String, Object> publishRoomLayout(String roomId, Map<String, Object> body, String idempotencyKey) {
        AuthContext.Principal principal = requireAdmin();
        requireIdempotencyKey(idempotencyKey);

        String endpoint = "POST:/api/v1/resource/rooms/" + roomId + "/layouts";
        String requestHash = hashObject(body);
        Optional<Map> existing = idempotencyStore.findExisting(
                principal.operatorId(), endpoint, idempotencyKey, requestHash, Map.class);
        if (existing.isPresent()) {
            return existing.get();
        }

        rejectUnknownFields(body, PUBLISH_LAYOUT_FIELDS, "A-API-16");
        ClassroomEntity room = classroomRepository.findByRoomId(roomId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "教室不存在: " + roomId));

        if (!body.containsKey("baseLayoutVersion")) {
            throw new BizException(ErrorCode.BAD_REQUEST, "baseLayoutVersion 必传（首版传 null）");
        }
        Object rawBase = body.get("baseLayoutVersion");
        Integer baseVersion;
        if (rawBase == null) {
            baseVersion = null;
        } else if ((rawBase instanceof Integer || rawBase instanceof Long)
                && ((Number) rawBase).longValue() >= 1L
                && ((Number) rawBase).longValue() <= Integer.MAX_VALUE) {
            baseVersion = ((Number) rawBase).intValue();
        } else {
            throw new BizException(ErrorCode.BAD_REQUEST, "baseLayoutVersion 必须为正整数或 null");
        }

        Optional<SeatLayoutEntity> currentPublished = seatLayoutRepository
                .findFirstByRoomIdAndStatusOrderByLayoutVersionDesc(roomId, "PUBLISHED");
        Integer currentVersion = currentPublished.map(SeatLayoutEntity::getLayoutVersion).orElse(null);
        if ((baseVersion == null && currentVersion != null)
                || (baseVersion != null && !baseVersion.equals(currentVersion))) {
            throw new BizException(ErrorCode.CONFLICT,
                    "布局基线版本冲突，期望 baseLayoutVersion=" + baseVersion + "，当前已发布版本=" + currentVersion);
        }

        int gridRows = requireExactIntInRange(body, "gridRows", 1, MAX_SMALLINT_UNSIGNED);
        int gridCols = requireExactIntInRange(body, "gridCols", 1, MAX_SMALLINT_UNSIGNED);
        String changeSummary = requireNonBlankString(body, "changeSummary", 255);
        Object seatsObj = body.get("seats");
        if (!(seatsObj instanceof List<?> rawSeats) || rawSeats.isEmpty()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "seats 不能为空");
        }

        int nextVersion = (currentVersion == null) ? 1 : currentVersion + 1;
        Set<String> seenPosIds = new HashSet<>();
        Set<String> seenGridCoords = new HashSet<>();
        List<SeatPositionEntity> positions = new ArrayList<>(rawSeats.size());
        Instant now = Instant.now();

        for (Object itemObj : rawSeats) {
            if (!(itemObj instanceof Map<?, ?> seatMap)) {
                throw new BizException(ErrorCode.BAD_REQUEST, "seats 元素格式错误");
            }
            Map<String, Object> seat = (Map<String, Object>) seatMap;
            rejectUnknownFields(seat, SEAT_POSITION_FIELDS, "A-API-16.seats");
            String posId = requireNonBlankString(seat, "posId", 64);
            int row = requireExactIntInRange(seat, "row", 1, gridRows);
            int col = requireExactIntInRange(seat, "col", 1, gridCols);
            BigDecimal x = requireDecimal(seat, "x");
            BigDecimal y = requireDecimal(seat, "y");
            if (!seenPosIds.add(posId)) {
                throw new BizException(ErrorCode.CONFLICT, "版本内 posId 重复: " + posId);
            }
            String gridKey = row + ":" + col;
            if (!seenGridCoords.add(gridKey)) {
                throw new BizException(ErrorCode.CONFLICT, "版本内行列坐标重复: " + gridKey);
            }

            SeatPositionEntity pos = new SeatPositionEntity();
            pos.setRoomId(roomId);
            pos.setLayoutVersion(nextVersion);
            pos.setPosId(posId);
            pos.setRowNo(row);
            pos.setColNo(col);
            pos.setCoordX(x);
            pos.setCoordY(y);
            Object prev = seat.get("prevPosId");
            String prevPosId = prev == null ? null : prev.toString().trim();
            if (prevPosId != null && prevPosId.length() > 64) {
                throw new BizException(ErrorCode.BAD_REQUEST, "prevPosId 长度不能超过 64");
            }
            pos.setPrevPosId(prevPosId);
            pos.setCreatedAt(now);
            positions.add(pos);
        }

        // 旧版归档，不覆盖历史版本（BR-A-011）
        if (currentPublished.isPresent()) {
            SeatLayoutEntity oldLayout = currentPublished.get();
            oldLayout.setStatus("ARCHIVED");
            oldLayout.setUpdatedAt(now);
            seatLayoutRepository.save(oldLayout);
        }

        SeatLayoutEntity newLayout = new SeatLayoutEntity();
        newLayout.setRoomId(roomId);
        newLayout.setLayoutVersion(nextVersion);
        newLayout.setCapacity(positions.size());
        newLayout.setGridRows(gridRows);
        newLayout.setGridCols(gridCols);
        newLayout.setStatus("PUBLISHED");
        newLayout.setChangeSummary(changeSummary);
        newLayout.setPublishedBy(principal.operatorId());
        newLayout.setPublishedAt(now);
        newLayout.setCreatedAt(now);
        newLayout.setUpdatedAt(now);
        seatLayoutRepository.saveAndFlush(newLayout);
        seatPositionRepository.saveAll(positions);
        seatPositionRepository.flush();

        room.setCurrentLayoutVersion(nextVersion);
        room.setUpdatedAt(now);
        classroomRepository.save(room);

        positions.sort(Comparator.comparingInt(SeatPositionEntity::getRowNo)
                .thenComparingInt(SeatPositionEntity::getColNo));
        Map<String, Object> response = buildRoomLayoutData(newLayout, positions);

        writeAudit("RESOURCE", "PUBLISH_LAYOUT", "LAYOUT", roomId + ":v" + nextVersion,
                currentVersion == null ? null : Map.of("layoutVersion", currentVersion),
                Map.of("layoutVersion", nextVersion, "capacity", positions.size()), principal);
        eventPublisher.publishLayoutChanged(roomId, nextVersion, now, principal.traceId());
        idempotencyStore.saveRecord(principal.operatorId(), endpoint, idempotencyKey, requestHash, response);
        return response;
    }

    private Map<String, Object> buildRoomLayoutData(SeatLayoutEntity layout, List<SeatPositionEntity> positions) {
        List<Map<String, Object>> seats = positions.stream().map(p -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("posId", p.getPosId());
            m.put("row", p.getRowNo());
            m.put("col", p.getColNo());
            m.put("x", p.getCoordX());
            m.put("y", p.getCoordY());
            m.put("prevPosId", p.getPrevPosId());
            return m;
        }).toList();

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("roomId", layout.getRoomId());
        data.put("layoutVersion", layout.getLayoutVersion());
        data.put("capacity", layout.getCapacity());
        data.put("gridRows", layout.getGridRows());
        data.put("gridCols", layout.getGridCols());
        data.put("seats", seats);
        data.put("publishedAt", toIso(layout.getPublishedAt()));
        return data;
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

    private static Long requireVersion(Map<String, Object> body) {
        Object v = body.get("version");
        if (!(v instanceof Integer || v instanceof Long) || ((Number) v).longValue() < 1L) {
            throw new BizException(ErrorCode.BAD_REQUEST, "缺少或非法的必填乐观锁字段 version");
        }
        return ((Number) v).longValue();
    }

    private static String requireNonBlankString(Map<String, Object> body, String key) {
        Object v = body.get(key);
        if (v == null || v.toString().isBlank()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "缺少必填字段: " + key);
        }
        return v.toString().trim();
    }

    private static String requireNonBlankString(Map<String, Object> body, String key, int maxLength) {
        String value = requireNonBlankString(body, key);
        if (value.length() > maxLength) {
            throw new BizException(ErrorCode.BAD_REQUEST, "字段 " + key + " 长度不能超过 " + maxLength);
        }
        return value;
    }

    /** 按契约 additionalProperties:false 拒绝未登记字段，统一返回 40001。 */
    private static void rejectUnknownFields(Map<String, Object> body, Set<String> allowed, String api) {
        if (body == null) {
            return;
        }
        List<String> unknown = body.keySet().stream()
                .filter(key -> !allowed.contains(key))
                .sorted()
                .toList();
        if (!unknown.isEmpty()) {
            throw new BizException(ErrorCode.BAD_REQUEST,
                    api + " 存在未登记字段: " + unknown);
        }
    }

    private static Boolean requireBoolean(Map<String, Object> body, String key) {
        Object v = body.get(key);
        if (!(v instanceof Boolean b)) {
            throw new BizException(ErrorCode.BAD_REQUEST, "字段必须为布尔值: " + key);
        }
        return b;
    }

    private static int requireExactIntInRange(Map<String, Object> body, String key, int min, int max) {
        Object v = body.get(key);
        if (!(v instanceof Integer || v instanceof Long || v instanceof Short || v instanceof Byte)) {
            throw new BizException(ErrorCode.BAD_REQUEST, "字段必须为精确整数: " + key);
        }
        long val = ((Number) v).longValue();
        if (val < min || val > max) {
            throw new BizException(ErrorCode.BAD_REQUEST,
                    "字段 " + key + " 超出允许范围 [" + min + ", " + max + "]");
        }
        return (int) val;
    }

    private static BigDecimal requireDecimal(Map<String, Object> body, String key) {
        Object v = body.get(key);
        if (!(v instanceof Number n)) {
            throw new BizException(ErrorCode.BAD_REQUEST, "字段必须为数值: " + key);
        }
        if ((n instanceof Double d && !Double.isFinite(d)) || (n instanceof Float f && !Float.isFinite(f))) {
            throw new BizException(ErrorCode.BAD_REQUEST, "字段必须为有限数值: " + key);
        }
        try {
            BigDecimal bd = new BigDecimal(n.toString()).stripTrailingZeros();
            if (bd.scale() > DECIMAL_8_4_SCALE) {
                throw new BizException(ErrorCode.BAD_REQUEST, "字段小数位超过 4 位限制(DECIMAL(8,4)): " + key);
            }
            if (bd.abs().compareTo(MAX_DECIMAL_8_4) > 0) {
                throw new BizException(ErrorCode.BAD_REQUEST,
                        "字段数值超出范围 [-9999.9999, 9999.9999]: " + key);
            }
            return bd.setScale(DECIMAL_8_4_SCALE, RoundingMode.UNNECESSARY);
        } catch (NumberFormatException | ArithmeticException ex) {
            throw new BizException(ErrorCode.BAD_REQUEST, "字段数值格式或精度非法: " + key);
        }
    }

    private void writeAudit(String category, String action, String targetType, String targetId,
                            Object beforeObj, Object afterObj, AuthContext.Principal principal) {
        try {
            ResourceAuditLogEntity log = new ResourceAuditLogEntity();
            log.setAuditId(UUID.randomUUID().toString());
            log.setEventCategory(category);
            log.setActionType(action);
            log.setTargetType(targetType);
            log.setTargetId(targetId);
            log.setBeforeSnapshot(beforeObj == null ? null : objectMapper.writeValueAsString(beforeObj));
            log.setAfterSnapshot(afterObj == null ? null : objectMapper.writeValueAsString(afterObj));
            log.setResultCode(0);
            log.setOperatorId(principal.operatorId());
            log.setOperatorRole(principal.role());
            log.setTraceId(principal.traceId() != null ? principal.traceId() : UUID.randomUUID().toString());
            log.setClientIp(principal.clientIp());
            log.setCreatedAt(Instant.now());
            auditLogRepository.save(log);
        } catch (Exception e) {
            throw new IllegalStateException("写入审计日志失败", e);
        }
    }

    private String hashObject(Object obj) {
        return idempotencyStore.canonicalHash(obj);
    }

    private static String toIso(Instant instant) {
        if (instant == null) {
            return null;
        }
        return ApiTimeFormat.format(instant);
    }
}
