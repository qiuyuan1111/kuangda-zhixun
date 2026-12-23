package cn.edu.cumt.campus.resource.application;

import cn.edu.cumt.campus.resource.domain.model.CollectionScope;
import cn.edu.cumt.campus.resource.domain.model.ApiTimeFormat;
import cn.edu.cumt.campus.resource.infrastructure.security.AuthContext;
import cn.edu.cumt.campus.resource.domain.exception.BizException;
import cn.edu.cumt.campus.resource.domain.exception.ErrorCode;
import cn.edu.cumt.campus.resource.domain.port.EventPublisher;
import cn.edu.cumt.campus.resource.domain.port.IdempotencyStore;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.BuildingEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.ClassroomEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.CollectionTaskEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.NoticeDetailEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.NoticeEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.NoticeScopeStateEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.ResourceAuditLogEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.RoomSlotEligibilityEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.SourceFileEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.BuildingRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.ClassroomRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.CollectionTaskRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.NoticeDetailRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.NoticeRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.NoticeScopeStateRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.ResourceAuditLogRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.RoomSlotEligibilityRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.SeatLayoutRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.SourceFileRepository;
import cn.edu.cumt.campus.resource.infrastructure.storage.LocalObjectStorageAdapter;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * 公告人工核验与发布服务：实现 IF-A-10a/b/c/d 与 IF-A-07b。
 * 严格对齐 BR-A-001 / BR-A-006 / BR-A-008 / BR-A-013 / BR-A-016 / BR-A-021。
 */
@Service
public class NoticeReviewUseCase {

    private static final int MIN_PAGE = 1;
    private static final int MIN_PAGE_SIZE = 1;
    private static final int MAX_PAGE_SIZE = 100;
    private static final DateTimeFormatter VER_DATE_FMT = DateTimeFormatter.ofPattern("yyyyMMdd");

    private final NoticeRepository noticeRepository;
    private final NoticeDetailRepository detailRepository;
    private final NoticeScopeStateRepository scopeStateRepository;
    private final RoomSlotEligibilityRepository eligibilityRepository;
    private final CollectionTaskRepository taskRepository;
    private final SourceFileRepository sourceFileRepository;
    private final BuildingRepository buildingRepository;
    private final ClassroomRepository classroomRepository;
    private final SeatLayoutRepository seatLayoutRepository;
    private final EventPublisher eventPublisher;
    private final ResourceAuditLogRepository auditLogRepository;
    private final IdempotencyStore idempotencyService;
    private final cn.edu.cumt.campus.resource.domain.port.ObjectStoragePort storageService;
    private final ObjectMapper objectMapper;

    public NoticeReviewUseCase(NoticeRepository noticeRepository,
                               NoticeDetailRepository detailRepository,
                               NoticeScopeStateRepository scopeStateRepository,
                               RoomSlotEligibilityRepository eligibilityRepository,
                               CollectionTaskRepository taskRepository,
                               SourceFileRepository sourceFileRepository,
                               BuildingRepository buildingRepository,
                               ClassroomRepository classroomRepository,
                               SeatLayoutRepository seatLayoutRepository,
                               EventPublisher eventPublisher,
                               ResourceAuditLogRepository auditLogRepository,
                               IdempotencyStore idempotencyService,
                               cn.edu.cumt.campus.resource.domain.port.ObjectStoragePort storageService,
                               ObjectMapper objectMapper) {
        this.noticeRepository = noticeRepository;
        this.detailRepository = detailRepository;
        this.scopeStateRepository = scopeStateRepository;
        this.eligibilityRepository = eligibilityRepository;
        this.taskRepository = taskRepository;
        this.sourceFileRepository = sourceFileRepository;
        this.buildingRepository = buildingRepository;
        this.classroomRepository = classroomRepository;
        this.seatLayoutRepository = seatLayoutRepository;
        this.eventPublisher = eventPublisher;
        this.auditLogRepository = auditLogRepository;
        this.idempotencyService = idempotencyService;
        this.storageService = storageService;
        this.objectMapper = objectMapper;
    }

    public record DiffSummary(int added, int removed, int seatCountChanged, boolean becameZero) {
    }

    public record NoticeListItem(
            String noticeId,
            String noticeVersion,
            String taskId,
            String roundId,
            String sourceType,
            String date,
            String buildingId,
            String venueCategory,
            String periodPair,
            String status,
            int reviewVersion,
            String comparedNoticeVersion,
            boolean isZeroEmptyList,
            int unresolvedErrorCount,
            int capacityDiffCount,
            DiffSummary diffSummary,
            String capturedAt,
            String reviewDueAt
    ) {
    }

    public record NoticeRowItem(
            String rowId,
            int rowNo,
            String rawVenueName,
            String rawSeatCountText,
            String draftVenueName,
            String matchedRoomId,
            Integer academicSeatCount,
            Integer layoutCapacitySnapshot,
            boolean hasCapacityDiff,
            String rowStatus,
            String errorField,
            String errorReason
    ) {
    }

    public record PatchRowRequest(
            Integer reviewVersion,
            String correctionReason,
            String draftVenueName,
            String matchedRoomId,
            Integer academicSeatCount
    ) {
    }

    public record PatchRowResponse(
            String noticeId,
            String rowId,
            int reviewVersion,
            NoticeRowItem row,
            int unresolvedErrorCount
    ) {
    }

    public record VerifyResponse(
            String noticeId,
            String status,
            String noticeVersion,
            int reviewVersion,
            String effectiveAt,
            String reviewedAt
    ) {
    }

    public record DownloadedFile(String filename, String contentType, byte[] bytes) {
    }

    /** IF-A-10a：按轮次/状态/日期/楼栋分页查询待审或历史公告清单及差异摘要 */
    public Map<String, Object> listNotices(String status, String roundId, LocalDate date,
                                           String buildingId, int page, int pageSize) {
        if (pageSize > MAX_PAGE_SIZE || pageSize < MIN_PAGE_SIZE || page < MIN_PAGE) {
            throw new BizException(ErrorCode.BAD_REQUEST, "分页参数非法（page>=1, 1<=pageSize<=100）");
        }
        List<NoticeEntity> filtered = noticeRepository.findAll().stream()
                .filter(n -> status == null || status.isBlank() || status.equals(n.getStatus()))
                .filter(n -> roundId == null || roundId.isBlank() || roundId.equals(n.getRoundId()))
                .filter(n -> date == null || date.equals(n.getTargetDate()))
                .filter(n -> buildingId == null || buildingId.isBlank() || buildingId.equals(n.getBuildingId()))
                .sorted(Comparator.comparing(NoticeEntity::getCreatedAt).reversed())
                .toList();

        long offset = (long) (page - 1) * pageSize;
        int from = offset >= filtered.size() ? filtered.size() : (int) offset;
        int to = (int) Math.min((long) from + pageSize, filtered.size());
        List<NoticeListItem> items = filtered.subList(from, to).stream()
                .map(this::toNoticeListItem)
                .toList();

        return Map.of(
                "items", items,
                "page", page,
                "pageSize", pageSize,
                "total", filtered.size()
        );
    }

    /** IF-A-10b：查看单份待审/历史公告详情（含任务条件、双件元数据与明细行） */
    public Map<String, Object> getNoticeDetail(String noticeId) {
        NoticeEntity notice = noticeRepository.findByNoticeId(noticeId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "公告清单不存在: " + noticeId));
        CollectionTaskEntity task = taskRepository.findByTaskId(notice.getTaskId()).orElse(null);
        List<SourceFileEntity> files = sourceFileRepository.findByNoticeId(noticeId);
        List<NoticeDetailEntity> rows = detailRepository.findByNoticeIdOrderByRowNoAsc(noticeId);

        CollectionScope scope = new CollectionScope(
                task != null ? task.getTermCode() : "",
                notice.getCampus(),
                task != null ? task.getAcademicWeek() : 0,
                task != null ? task.getWeekday() : 0,
                notice.getBuildingId(),
                notice.getVenueCategory(),
                CollectionScope.parsePeriodPair(notice.getPeriodPair())
        );

        List<Map<String, Object>> fileMetas = files.stream().map(f -> Map.<String, Object>of(
                "fileId", f.getFileId(),
                "fileRole", f.getFileRole(),
                "originalFilename", f.getOriginalFilename(),
                "contentType", f.getContentType(),
                "fileSizeBytes", f.getFileSizeBytes(),
                "sha256Checksum", f.getSha256Checksum(),
                "uploadMode", f.getUploadMode(),
                "createdAt", toIso(f.getCreatedAt())
        )).toList();

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("notice", toNoticeListItem(notice));
        result.put("scope", scope);
        result.put("expectedRowCount", task != null ? task.getExpectedRowCount() : null);
        result.put("files", fileMetas);
        result.put("rows", rows.stream().map(this::toRowItem).toList());
        return result;
    }

    /** IF-A-10c：下载归档原件或副本（仅资源管理员） */
    public DownloadedFile downloadOriginal(String noticeId, String fileRole) {
        noticeRepository.findByNoticeId(noticeId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "公告清单不存在: " + noticeId));
        List<SourceFileEntity> files = sourceFileRepository.findByNoticeId(noticeId);
        if (files.isEmpty()) {
            throw new BizException(ErrorCode.NOT_FOUND, "未找到归档原件: " + noticeId);
        }
        SourceFileEntity target;
        if (fileRole != null && !fileRole.isBlank()) {
            target = files.stream().filter(f -> fileRole.equals(f.getFileRole())).findFirst()
                    .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "未找到指定角色的归档文件: " + fileRole));
        } else {
            target = files.stream()
                    .filter(f -> "ACADEMIC_ORIGINAL".equals(f.getFileRole())
                            || "WECHAT_ORIGINAL_IMAGE".equals(f.getFileRole()))
                    .findFirst().orElse(files.get(0));
        }
        byte[] bytes = storageService.getObject(target.getObsObjectKey());
        return new DownloadedFile(target.getOriginalFilename(), target.getContentType(), bytes);
    }

    private static final Set<String> PATCH_ROW_ALLOWED_FIELDS = Set.of(
            "reviewVersion", "correctionReason", "draftVenueName", "matchedRoomId", "academicSeatCount"
    );

    public PatchRowRequest parsePatchRowRequest(JsonNode rawBody) {
        if (rawBody == null || !rawBody.isObject()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "请求体必须为 JSON 对象");
        }
        Iterator<String> fieldNames = rawBody.fieldNames();
        while (fieldNames.hasNext()) {
            String fieldName = fieldNames.next();
            if (!PATCH_ROW_ALLOWED_FIELDS.contains(fieldName)) {
                throw new BizException(ErrorCode.BAD_REQUEST, "存在未知请求字段: " + fieldName);
            }
        }
        int reviewVersion = requirePositiveIntField(rawBody, "reviewVersion");
        String correctionReason = requireBoundedTextField(rawBody, "correctionReason", 255);
        String draftVenueName = optionalStrictBoundedTextField(rawBody, "draftVenueName", 128);
        String matchedRoomId = optionalBoundedTextField(rawBody, "matchedRoomId", 64);
        Integer academicSeatCount = null;
        if (rawBody.has("academicSeatCount")) {
            JsonNode seatNode = rawBody.get("academicSeatCount");
            if (seatNode == null || seatNode.isNull()
                    || !seatNode.isIntegralNumber() || !seatNode.canConvertToInt() || seatNode.intValue() < 0) {
                throw new BizException(ErrorCode.BAD_REQUEST, "academicSeatCount 必须为非负整数且不可为 null");
            }
            academicSeatCount = seatNode.intValue();
        }
        return new PatchRowRequest(reviewVersion, correctionReason, draftVenueName, matchedRoomId, academicSeatCount);
    }

    /** IF-A-10d：手工修正待审明细行并重新校验（原值只读，递增 reviewVersion，冲突返 40901，支持 Idempotency-Key 幂等） */
    @Transactional(rollbackFor = Exception.class)
    public PatchRowResponse patchNoticeRow(String noticeId, String rowId, PatchRowRequest req,
                                           String idempotencyKey,
                                           String operatorId, String operatorRole, String traceId) {
        if (req == null || req.reviewVersion() == null || req.reviewVersion() < 1
                || req.correctionReason() == null || req.correctionReason().isBlank()
                || req.correctionReason().length() > 255) {
            throw new BizException(ErrorCode.BAD_REQUEST, "reviewVersion(正整数) 与 correctionReason(1..255) 为必填项");
        }
        if (req.draftVenueName() != null && req.draftVenueName().length() > 128) {
            throw new BizException(ErrorCode.BAD_REQUEST, "draftVenueName 长度超过上限（128）");
        }
        if (req.matchedRoomId() != null && req.matchedRoomId().length() > 64) {
            throw new BizException(ErrorCode.BAD_REQUEST, "matchedRoomId 长度超过上限（64）");
        }
        String endpointKey = "PATCH:/api/v1/resource/notices/" + noticeId + "/rows/" + rowId;
        String reqHash = idempotencyService.canonicalHash(req);
        Optional<PatchRowResponse> cached = idempotencyService.findExisting(
                operatorId, endpointKey, idempotencyKey, reqHash, PatchRowResponse.class);
        if (cached.isPresent()) {
            return cached.get();
        }

        NoticeEntity notice = noticeRepository.findByNoticeId(noticeId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "公告清单不存在: " + noticeId));
        if (!"PENDING_REVIEW".equals(notice.getStatus())) {
            throw new BizException(ErrorCode.CONFLICT, "公告已终审，禁止修改明细（40901）");
        }
        if (notice.getReviewVersion() != req.reviewVersion()) {
            throw new BizException(ErrorCode.CONFLICT,
                    "草稿版本已变化（当前=" + notice.getReviewVersion() + "，传入=" + req.reviewVersion() + "）");
        }

        NoticeDetailEntity row = detailRepository.findByNoticeIdAndRowId(noticeId, rowId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "明细行不存在: " + rowId));

        if (req.draftVenueName() != null) {
            row.setDraftVenueName(req.draftVenueName().trim());
        }
        if (req.academicSeatCount() != null) {
            if (req.academicSeatCount() < 0) {
                throw new BizException(ErrorCode.BAD_REQUEST, "座位数必须为非负整数");
            }
            row.setAcademicSeatCount(req.academicSeatCount());
        }

        // 重新匹配教室（支持显式指定 matchedRoomId 或按 draftVenueName 范围匹配）
        ClassroomEntity matchedRoom = null;
        if (req.matchedRoomId() != null && !req.matchedRoomId().isBlank()) {
            ClassroomEntity candidate = classroomRepository.findByRoomId(req.matchedRoomId().trim()).orElse(null);
            if (candidate != null
                    && candidate.getBuildingId().equals(notice.getBuildingId())
                    && candidate.getVenueCategory().equals(notice.getVenueCategory())) {
                matchedRoom = candidate;
            }
        } else if (row.getDraftVenueName() != null && !row.getDraftVenueName().isBlank()) {
            matchedRoom = classroomRepository.findByBuildingIdAndVenueCategoryAndAcademicVenueName(
                    notice.getBuildingId(), notice.getVenueCategory(), row.getDraftVenueName()).orElse(null);
        }

        // 校验同清单教室去重
        List<NoticeDetailEntity> allRows = detailRepository.findByNoticeIdOrderByRowNoAsc(noticeId);
        boolean duplicate = false;
        if (matchedRoom != null) {
            String rid = matchedRoom.getRoomId();
            duplicate = allRows.stream()
                    .filter(other -> !other.getRowId().equals(rowId))
                    .filter(other -> !"REMOVED".equals(other.getRowStatus()))
                    .anyMatch(other -> rid.equals(other.getMatchedRoomId()));
        }

        if (matchedRoom == null) {
            row.setMatchedRoomId(null);
            row.setHasCapacityDiff(false);
            row.setLayoutCapacitySnapshot(null);
            row.setRowStatus("ERROR");
            row.setErrorField("VENUE_NAME");
            row.setErrorReason("在当前楼栋与场地类别范围内无法匹配教室");
        } else if (duplicate) {
            row.setMatchedRoomId(matchedRoom.getRoomId());
            row.setHasCapacityDiff(false);
            row.setLayoutCapacitySnapshot(null);
            row.setRowStatus("ERROR");
            row.setErrorField("DUPLICATE_ROOM");
            row.setErrorReason("同一清单中重复出现教室: " + matchedRoom.getRoomId());
        } else if (row.getAcademicSeatCount() == null || row.getAcademicSeatCount() < 0) {
            row.setMatchedRoomId(matchedRoom.getRoomId());
            row.setHasCapacityDiff(false);
            row.setLayoutCapacitySnapshot(null);
            row.setRowStatus("ERROR");
            row.setErrorField("SEAT_COUNT");
            row.setErrorReason("座位数缺失或非合法非负整数");
        } else {
            row.setMatchedRoomId(matchedRoom.getRoomId());
            row.setRowStatus("FIXED");
            row.setErrorField(null);
            row.setErrorReason(null);
            row.setHasCapacityDiff(false);
            row.setLayoutCapacitySnapshot(null);
            if (matchedRoom.getCurrentLayoutVersion() != null) {
                seatLayoutRepository.findByRoomIdAndLayoutVersion(
                        matchedRoom.getRoomId(), matchedRoom.getCurrentLayoutVersion()
                ).ifPresent(layout -> {
                    row.setLayoutCapacitySnapshot(layout.getCapacity());
                    row.setHasCapacityDiff(!Objects.equals(layout.getCapacity(), row.getAcademicSeatCount()));
                });
            }
        }

        Instant now = Instant.now();
        row.setCorrectedBy(operatorId);
        row.setCorrectedAt(now);
        row.setCorrectionReason(req.correctionReason());
        row.setUpdatedAt(now);
        detailRepository.save(row);

        // 先查询 scopeState 计算差异摘要，避免修改 notice 后因查询触发二次 flush 导致 @Version 跳号
        NoticeScopeStateEntity curScopeState = scopeStateRepository
                .findByCampusAndBuildingIdAndVenueCategoryAndTargetDateAndPeriodPair(
                        notice.getCampus(), notice.getBuildingId(), notice.getVenueCategory(),
                        notice.getTargetDate(), notice.getPeriodPair())
                .orElse(null);
        DiffSummary updatedDiff = computeDiffSummary(notice, curScopeState);
        String diffJson;
        try {
            diffJson = objectMapper.writeValueAsString(updatedDiff);
        } catch (Exception e) {
            throw new IllegalStateException("序列化差异摘要失败", e);
        }

        // 重算整单错误数、容量差数、空列表标记、差异摘要与统一内容摘要（@Version 单次递增 reviewVersion）
        int unresolved = (int) allRows.stream().filter(r -> "ERROR".equals(r.getRowStatus())).count();
        int capDiff = (int) allRows.stream().filter(NoticeDetailEntity::isHasCapacityDiff).count();
        long validCount = allRows.stream().filter(r -> !"REMOVED".equals(r.getRowStatus())).count();
        notice.setUnresolvedErrorCount(unresolved);
        notice.setCapacityDiffCount(capDiff);
        notice.setZeroEmptyList(validCount == 0);
        notice.setContentSha256(cn.edu.cumt.campus.resource.domain.policy.NoticeContentHash.compute(
                allRows.stream()
                        .map(r -> new cn.edu.cumt.campus.resource.domain.policy.NoticeContentHash.RowEntry(
                                r.getRowStatus(), r.getMatchedRoomId(), r.getAcademicSeatCount()))
                        .toList()
        ));
        notice.setDiffSummaryJson(diffJson);
        notice.setUpdatedAt(now);
        NoticeEntity savedNotice = noticeRepository.saveAndFlush(notice);

        writeAudit("NOTICE_REVIEW", "NOTICE_ROW_PATCH", "NOTICE", noticeId, noticeId, savedNotice.getTaskId(),
                operatorId, operatorRole, traceId,
                Map.of("rowId", rowId, "reviewVersion", savedNotice.getReviewVersion(),
                        "rowStatus", row.getRowStatus(), "reason", req.correctionReason()));

        PatchRowResponse resp = new PatchRowResponse(
                noticeId, rowId, savedNotice.getReviewVersion(), toRowItem(row), unresolved);
        idempotencyService.saveRecord(operatorId, endpointKey, idempotencyKey, reqHash, resp);
        return resp;
    }

    /**
     * IF-A-07b：人工核验确认发布（CONFIRM）或整份驳回（REJECT）。
     * 覆盖 TC-A-006 / TC-A-013 / TC-A-017 / TC-A-019 / TC-A-025 / TC-A-027 / TC-A-028。
     */
    @Transactional(rollbackFor = Exception.class)
    public VerifyResponse verifyNotice(String noticeId, JsonNode body, String idempotencyKey,
                                       String operatorId, String operatorRole, String traceId) {
        if (!"RESOURCE_ADMIN".equals(operatorRole)) {
            throw new BizException(ErrorCode.FORBIDDEN, "仅资源管理员可核验发布或驳回公告（40301）");
        }
        if (body == null || !body.isObject()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "请求体必须为 JSON 对象");
        }
        JsonNode actionNode = body.get("action");
        String action = (actionNode != null && actionNode.isTextual()) ? actionNode.asText() : null;
        if (!"CONFIRM".equals(action) && !"REJECT".equals(action)) {
            throw new BizException(ErrorCode.BAD_REQUEST, "action 必须为 CONFIRM 或 REJECT");
        }
        int reviewVersion = requirePositiveIntField(body, "reviewVersion");
        String remark = optionalBoundedTextField(body, "remark", 512);

        // 幂等检查（优先于状态与版本校验，确保同键重试返回首次结果；使用键序无关规范摘要）
        String endpointKey = "POST:/api/v1/resource/notices/" + noticeId + "/verify";
        String reqHash = idempotencyService.canonicalHash(objectMapper.convertValue(body, Map.class));
        Optional<VerifyResponse> cached = idempotencyService.findExisting(
                operatorId, endpointKey, idempotencyKey, reqHash, VerifyResponse.class);
        if (cached.isPresent()) {
            return cached.get();
        }

        NoticeEntity notice = noticeRepository.findByNoticeId(noticeId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "公告清单不存在: " + noticeId));

        if (!"PENDING_REVIEW".equals(notice.getStatus())) {
            throw new BizException(ErrorCode.CONFLICT, "清单已终审（当前状态=" + notice.getStatus() + "），禁止重复核验");
        }
        if (notice.getReviewVersion() != reviewVersion) {
            throw new BizException(ErrorCode.CONFLICT,
                    "草稿版本已变化（当前=" + notice.getReviewVersion() + "，传入=" + reviewVersion + "）");
        }

        Instant now = Instant.now();
        VerifyResponse response;

        if ("REJECT".equals(action)) {
            // TC-A-028：REJECT 允许有错误行、无需 comparedNoticeVersion，现行已发布公告继续生效
            notice.setStatus("REJECTED");
            notice.setReviewedBy(operatorId);
            notice.setReviewedAt(now);
            notice.setReviewRemark(remark);
            notice.setUpdatedAt(now);
            noticeRepository.save(notice);

            writeAudit("NOTICE_REVIEW", "NOTICE_REJECT", "NOTICE", noticeId, noticeId, notice.getTaskId(),
                    operatorId, operatorRole, traceId,
                    Map.of("status", "REJECTED", "remark", remark == null ? "" : remark));

            response = new VerifyResponse(noticeId, "REJECTED", null, notice.getReviewVersion(), null, toIso(now));
        } else {
            // CONFIRM 必须显式传 comparedNoticeVersion（无现行版传 null，漏传返 40001，TC-A-027）
            if (!body.has("comparedNoticeVersion")) {
                throw new BizException(ErrorCode.BAD_REQUEST, "CONFIRM 确认发布时必须显式传入 comparedNoticeVersion（无现行版传 null）");
            }
            if (notice.getUnresolvedErrorCount() > 0) {
                throw new BizException(ErrorCode.BAD_REQUEST,
                        "清单仍有 " + notice.getUnresolvedErrorCount() + " 行未解决错误，阻断发布（40001）");
            }
            // 公众号原图没有人工录入明细接口：未录入任何明细的图片草稿禁止发布，避免空集合把该范围全部教室写成未列出；
            // ACADEMIC_EXCEL 的合法 0 间空表（isZeroEmptyList=true）仍允许按 BR-A-013 撤下全部教室。
            if ("WECHAT_IMAGE".equals(notice.getSourceType())
                    && detailRepository.findByNoticeIdOrderByRowNoAsc(noticeId).isEmpty()) {
                throw new BizException(ErrorCode.BAD_REQUEST,
                        "公众号原图尚未录入明细行，禁止确认发布（会撤下该范围全部教室）；请先补充明细或驳回");
            }
            // 防御：公告校区必须与楼栋台账归属一致，禁止在错误校区名下发布并覆盖同楼栋教室资格
            BuildingEntity noticeBuilding = buildingRepository.findByBuildingId(notice.getBuildingId())
                    .orElseThrow(() -> new BizException(ErrorCode.BAD_REQUEST,
                            "公告范围楼栋不存在: " + notice.getBuildingId()));
            if (!Objects.equals(noticeBuilding.getCampus(), notice.getCampus())) {
                throw new BizException(ErrorCode.BAD_REQUEST,
                        "公告校区与楼栋归属不一致，禁止发布: notice.campus=" + notice.getCampus()
                                + ", building.campus=" + noticeBuilding.getCampus());
            }

            String comparedNoticeVersion = optionalBoundedTextField(body, "comparedNoticeVersion", 36);
            String baseVersion = optionalBoundedTextField(body, "baseVersion", 36);

            NoticeScopeStateEntity scopeState = scopeStateRepository
                    .findByCampusAndBuildingIdAndVenueCategoryAndTargetDateAndPeriodPair(
                            notice.getCampus(), notice.getBuildingId(), notice.getVenueCategory(),
                            notice.getTargetDate(), notice.getPeriodPair())
                    .orElseGet(() -> {
                        NoticeScopeStateEntity s = new NoticeScopeStateEntity();
                        s.setCampus(notice.getCampus());
                        s.setBuildingId(notice.getBuildingId());
                        s.setVenueCategory(notice.getVenueCategory());
                        s.setTargetDate(notice.getTargetDate());
                        s.setPeriodPair(notice.getPeriodPair());
                        return s;
                    });

            // 1. 对照现行版本乐观锁校验（TC-A-027）
            if (!Objects.equals(scopeState.getActiveNoticeVersion(), comparedNoticeVersion)) {
                throw new BizException(ErrorCode.CONFLICT,
                        "同范围现行发布版本已变化（当前=" + scopeState.getActiveNoticeVersion()
                                + "，所见对照=" + comparedNoticeVersion + "），请刷新差异后重审（40901）");
            }

            // 2. BR-A-006 逐室防旧覆盖检查
            List<ClassroomEntity> scopeRooms = classroomRepository.findByBuildingIdAndVenueCategory(
                    notice.getBuildingId(), notice.getVenueCategory());
            List<String> scopeRoomIds = scopeRooms.stream().map(ClassroomEntity::getRoomId).toList();
            List<RoomSlotEligibilityEntity> existingEligs = scopeRoomIds.isEmpty()
                    ? List.of()
                    : eligibilityRepository.findByRoomIdInAndTargetDateAndPeriodPair(
                            scopeRoomIds, notice.getTargetDate(), notice.getPeriodPair());

            for (RoomSlotEligibilityEntity existing : existingEligs) {
                if (existing.getCapturedAt().isAfter(notice.getCapturedAt())) {
                    throw new BizException(ErrorCode.CONFLICT,
                            "教室 " + existing.getRoomId() + " 已有更新的已发布数据，拒绝旧版覆盖整单（40901）");
                }
            }

            // 同 capturedAt 更正校验 baseVersion（BR-A-006 / TC-A-013）
            if (scopeState.getActiveNoticeId() != null
                    && scopeState.getActiveCapturedAt() != null
                    && scopeState.getActiveCapturedAt().equals(notice.getCapturedAt())) {
                NoticeEntity activeNotice = noticeRepository.findByNoticeId(scopeState.getActiveNoticeId())
                        .orElse(null);
                if (activeNotice != null && activeNotice.getContentSha256().equals(notice.getContentSha256())) {
                    // 同范围、同时间、同内容：复用当前版本并记录审计
                    notice.setStatus("ARCHIVED");
                    notice.setReviewedBy(operatorId);
                    notice.setReviewedAt(now);
                    notice.setReviewRemark("同时间同内容复用现行版 " + activeNotice.getNoticeVersion());
                    NoticeEntity archived = noticeRepository.saveAndFlush(notice);
                    writeAudit("NOTICE_REVIEW", "NOTICE_REUSE_ARCHIVE", "NOTICE", noticeId, noticeId,
                            notice.getTaskId(),
                            operatorId, operatorRole, traceId,
                            Map.of("status", "ARCHIVED", "reusedNoticeVersion", activeNotice.getNoticeVersion()));
                    response = new VerifyResponse(noticeId, "PUBLISHED", activeNotice.getNoticeVersion(),
                            archived.getReviewVersion(), toIso(now), toIso(now));
                    idempotencyService.saveRecord(operatorId, endpointKey, idempotencyKey, reqHash, response);
                    return response;
                }
                if (!Objects.equals(baseVersion, scopeState.getActiveNoticeVersion())) {
                    throw new BizException(ErrorCode.CONFLICT,
                            "同一原始时间更正必须传入匹配当前生效版本的 baseVersion（40901）");
                }
            }

            // 3. 归档旧版，正式发布新版
            if (scopeState.getActiveNoticeId() != null) {
                noticeRepository.findByNoticeId(scopeState.getActiveNoticeId()).ifPresent(old -> {
                    old.setStatus("ARCHIVED");
                    old.setUpdatedAt(now);
                    noticeRepository.save(old);
                });
            }

            String newVersion = "NTC-" + notice.getTargetDate().format(VER_DATE_FMT) + "-"
                    + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
            notice.setNoticeVersion(newVersion);
            notice.setBaseVersion(baseVersion);
            notice.setComparedNoticeVersion(comparedNoticeVersion);
            notice.setStatus("PUBLISHED");
            notice.setReviewedBy(operatorId);
            notice.setReviewedAt(now);
            notice.setReviewRemark(remark);
            notice.setUpdatedAt(now);
            noticeRepository.save(notice);

            scopeState.setActiveNoticeId(noticeId);
            scopeState.setActiveNoticeVersion(newVersion);
            scopeState.setActiveSourceType(notice.getSourceType());
            scopeState.setActiveIsZeroEmpty(notice.isZeroEmptyList());
            scopeState.setActiveCapturedAt(notice.getCapturedAt());
            scopeState.setActiveValidFrom(notice.getValidFrom());
            scopeState.setActiveValidTo(notice.getValidTo());
            scopeState.setSourceStatus("VALID");
            scopeState.setUpdatedAt(now);
            scopeState = scopeStateRepository.saveAndFlush(scopeState);

            // 4. 全量更新本范围教室物化覆盖表（含 0 间合法空表撤下 BR-A-013 / TC-A-017）
            Set<String> listedRoomIds = detailRepository.findByNoticeIdOrderByRowNoAsc(noticeId).stream()
                    .filter(d -> "VALID".equals(d.getRowStatus()) || "FIXED".equals(d.getRowStatus()))
                    .map(NoticeDetailEntity::getMatchedRoomId)
                    .filter(Objects::nonNull)
                    .collect(Collectors.toSet());

            Map<String, RoomSlotEligibilityEntity> existingMap = existingEligs.stream()
                    .collect(Collectors.toMap(RoomSlotEligibilityEntity::getRoomId, e -> e));

            for (ClassroomEntity room : scopeRooms) {
                RoomSlotEligibilityEntity rse = existingMap.getOrDefault(
                        room.getRoomId(), new RoomSlotEligibilityEntity());
                rse.setRoomId(room.getRoomId());
                rse.setTargetDate(notice.getTargetDate());
                rse.setPeriodPair(notice.getPeriodPair());
                rse.setListedAvailable(listedRoomIds.contains(room.getRoomId()));
                rse.setNoticeId(noticeId);
                rse.setNoticeVersion(newVersion);
                rse.setSourceType(notice.getSourceType());
                rse.setCapturedAt(notice.getCapturedAt());
                rse.setValidFrom(notice.getValidFrom());
                rse.setValidTo(notice.getValidTo());
                rse.setUpdatedAt(now);
                eligibilityRepository.save(rse);
            }

            // 5. 同事务写 Outbox 事件（IF-A-05 room.eligibility.changed）与审计日志，使用范围级单调水位 scopeState.version
            enqueueEligibilityChanged(notice, newVersion, scopeState.getVersion(), now, traceId);
            writeAudit("NOTICE_REVIEW", "NOTICE_CONFIRM", "NOTICE", noticeId, noticeId, notice.getTaskId(),
                    operatorId, operatorRole, traceId,
                    Map.of("noticeVersion", newVersion, "isZeroEmptyList", notice.isZeroEmptyList(),
                            "listedCount", listedRoomIds.size()));

            response = new VerifyResponse(noticeId, "PUBLISHED", newVersion,
                    notice.getReviewVersion(), toIso(now), toIso(now));
        }

        idempotencyService.saveRecord(operatorId, endpointKey, idempotencyKey, reqHash, response);
        return response;
    }

    private NoticeListItem toNoticeListItem(NoticeEntity n) {
        NoticeScopeStateEntity scopeState = scopeStateRepository
                .findByCampusAndBuildingIdAndVenueCategoryAndTargetDateAndPeriodPair(
                        n.getCampus(), n.getBuildingId(), n.getVenueCategory(),
                        n.getTargetDate(), n.getPeriodPair())
                .orElse(null);

        String comparedVer = "PENDING_REVIEW".equals(n.getStatus())
                ? (scopeState != null ? scopeState.getActiveNoticeVersion() : null)
                : n.getComparedNoticeVersion();

        DiffSummary diff = computeDiffSummary(n, scopeState);
        return new NoticeListItem(
                n.getNoticeId(),
                n.getNoticeVersion(),
                n.getTaskId(),
                n.getRoundId(),
                n.getSourceType(),
                n.getTargetDate().toString(),
                n.getBuildingId(),
                n.getVenueCategory(),
                n.getPeriodPair(),
                n.getStatus(),
                n.getReviewVersion(),
                comparedVer,
                n.isZeroEmptyList(),
                n.getUnresolvedErrorCount(),
                n.getCapacityDiffCount(),
                diff,
                toIso(n.getCapturedAt()),
                toIso(n.getReviewDueAt())
        );
    }

    private DiffSummary computeDiffSummary(NoticeEntity draft, NoticeScopeStateEntity scopeState) {
        Map<String, Integer> draftMap = detailRepository.findByNoticeIdOrderByRowNoAsc(draft.getNoticeId()).stream()
                .filter(d -> ("VALID".equals(d.getRowStatus()) || "FIXED".equals(d.getRowStatus()))
                        && d.getMatchedRoomId() != null)
                .collect(Collectors.toMap(NoticeDetailEntity::getMatchedRoomId,
                        d -> d.getAcademicSeatCount() == null ? 0 : d.getAcademicSeatCount(), (a, b) -> a));

        Map<String, Integer> activeMap = new HashMap<>();
        if (scopeState != null && scopeState.getActiveNoticeId() != null
                && !scopeState.getActiveNoticeId().equals(draft.getNoticeId())) {
            detailRepository.findByNoticeIdOrderByRowNoAsc(scopeState.getActiveNoticeId()).stream()
                    .filter(d -> ("VALID".equals(d.getRowStatus()) || "FIXED".equals(d.getRowStatus()))
                            && d.getMatchedRoomId() != null)
                    .forEach(d -> activeMap.put(d.getMatchedRoomId(),
                            d.getAcademicSeatCount() == null ? 0 : d.getAcademicSeatCount()));
        }

        int added = 0;
        int removed = 0;
        int seatChanged = 0;
        for (Map.Entry<String, Integer> e : draftMap.entrySet()) {
            if (!activeMap.containsKey(e.getKey())) {
                added++;
            } else if (!Objects.equals(activeMap.get(e.getKey()), e.getValue())) {
                seatChanged++;
            }
        }
        for (String oldRoom : activeMap.keySet()) {
            if (!draftMap.containsKey(oldRoom)) {
                removed++;
            }
        }
        boolean becameZero = !activeMap.isEmpty() && draftMap.isEmpty();
        return new DiffSummary(added, removed, seatChanged, becameZero);
    }

    private NoticeRowItem toRowItem(NoticeDetailEntity d) {
        return new NoticeRowItem(
                d.getRowId(), d.getRowNo(), d.getRawVenueName(), d.getRawSeatCountText(),
                d.getDraftVenueName(), d.getMatchedRoomId(), d.getAcademicSeatCount(),
                d.getLayoutCapacitySnapshot(), d.isHasCapacityDiff(), d.getRowStatus(),
                d.getErrorField(), d.getErrorReason()
        );
    }

    private void enqueueEligibilityChanged(NoticeEntity notice, String newVersion,
                                           Long scopeVersion, Instant now, String traceId) {
        long monotonicVersion = (scopeVersion != null && scopeVersion >= 1L) ? scopeVersion : 1L;
        eventPublisher.publishRoomEligibilityChanged(
                "NOTICE", notice.getBuildingId(), null, notice.getCampus(), notice.getVenueCategory(),
                notice.getTargetDate(), notice.getPeriodPair(), null,
                monotonicVersion, "NOTICE_PUBLISHED:" + newVersion, now, traceId);
    }

    private void writeAudit(String category, String actionType, String targetType, String targetId,
                            String noticeId, String taskId, String operatorId, String operatorRole,
                            String traceId, Object afterObj) {
        try {
            ResourceAuditLogEntity logEntity = new ResourceAuditLogEntity();
            logEntity.setAuditId(UUID.randomUUID().toString());
            logEntity.setEventCategory(category);
            logEntity.setActionType(actionType);
            logEntity.setTargetType(targetType);
            logEntity.setTargetId(targetId);
            logEntity.setNoticeId(noticeId);
            logEntity.setTaskId(taskId);
            logEntity.setAfterSnapshot(objectMapper.writeValueAsString(afterObj));
            logEntity.setResultCode(0);
            logEntity.setOperatorId(operatorId);
            logEntity.setOperatorRole(operatorRole);
            logEntity.setTraceId(traceId != null ? traceId : UUID.randomUUID().toString());
            AuthContext.Principal p = AuthContext.get();
            logEntity.setClientIp(p != null ? p.clientIp() : "127.0.0.1");
            auditLogRepository.save(logEntity);
        } catch (Exception e) {
            throw new IllegalStateException("写入核验审计日志失败", e);
        }
    }

    private static int requirePositiveIntField(JsonNode body, String field) {
        JsonNode node = body.get(field);
        if (node == null || !node.isIntegralNumber() || !node.canConvertToInt() || node.intValue() < 1) {
            throw new BizException(ErrorCode.BAD_REQUEST, field + " 必须为正整数");
        }
        return node.intValue();
    }

    private static String requireBoundedTextField(JsonNode body, String field, int maxLen) {
        JsonNode node = body.get(field);
        if (node == null || !node.isTextual() || node.asText().isBlank()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "缺少必填字符串字段: " + field);
        }
        String val = node.asText();
        if (val.length() > maxLen) {
            throw new BizException(ErrorCode.BAD_REQUEST, field + " 长度超过上限（" + maxLen + "）");
        }
        return val;
    }

    private static String optionalStrictBoundedTextField(JsonNode body, String field, int maxLen) {
        if (!body.has(field)) {
            return null;
        }
        JsonNode node = body.get(field);
        if (node == null || node.isNull() || !node.isTextual()) {
            throw new BizException(ErrorCode.BAD_REQUEST, field + " 必须为非 null 字符串");
        }
        String val = node.asText();
        if (val.length() > maxLen) {
            throw new BizException(ErrorCode.BAD_REQUEST, field + " 长度超过上限（" + maxLen + "）");
        }
        return val;
    }

    private static String optionalTextField(JsonNode body, String field) {
        if (!body.has(field) || body.get(field).isNull()) {
            return null;
        }
        JsonNode node = body.get(field);
        if (!node.isTextual()) {
            throw new BizException(ErrorCode.BAD_REQUEST, field + " 必须为字符串或 null");
        }
        return node.asText();
    }

    private static String optionalBoundedTextField(JsonNode body, String field, int maxLen) {
        String val = optionalTextField(body, field);
        if (val != null && val.length() > maxLen) {
            throw new BizException(ErrorCode.BAD_REQUEST, field + " 长度超过上限（" + maxLen + "）");
        }
        return val;
    }

    private String toIso(Instant instant) {
        return ApiTimeFormat.format(instant);
    }
}
