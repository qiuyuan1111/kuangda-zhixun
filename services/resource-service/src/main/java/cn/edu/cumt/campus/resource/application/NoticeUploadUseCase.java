package cn.edu.cumt.campus.resource.application;

import cn.edu.cumt.campus.resource.domain.model.CollectionScope;
import cn.edu.cumt.campus.resource.domain.model.ApiTimeFormat;
import cn.edu.cumt.campus.resource.infrastructure.excel.AcademicExcelProcessor;
import cn.edu.cumt.campus.resource.infrastructure.security.AuthContext;
import cn.edu.cumt.campus.resource.domain.exception.BizException;
import cn.edu.cumt.campus.resource.domain.exception.ErrorCode;
import cn.edu.cumt.campus.resource.domain.port.IdempotencyStore;
import cn.edu.cumt.campus.resource.domain.port.ObjectStoragePort;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.BuildingEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.ClassroomEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.CollectionTaskEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.NoticeDetailEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.NoticeEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.NoticeScopeStateEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.OpeningRuleEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.ResourceAuditLogEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.SourceFileEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.BuildingRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.ClassroomRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.CollectionTaskRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.NoticeDetailRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.NoticeRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.NoticeScopeStateRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.OpeningRuleRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.ResourceAuditLogRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.SeatLayoutRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.SourceFileRepository;
import cn.edu.cumt.campus.resource.infrastructure.storage.LocalObjectStorageAdapter;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * IF-A-07a 采集原件/副本上传、交叉校验、自动解析录入与待审清单生成服务。
 * 严格对齐 SRS §3.2.3、FR-A-004/005/006、BR-A-008/013/016/018/019/020。
 */
@Service
public class NoticeUploadUseCase {

    public static final String ENDPOINT_KEY = "POST:/api/v1/resource/notices";
    private static final Logger log = LoggerFactory.getLogger(NoticeUploadUseCase.class);
    private static final ZoneId CAMPUS_ZONE = ZoneId.of("Asia/Shanghai");
    /** 开放规则未给出时段起止时间时的冻结默认值（与 V20261216_002 基线规则一致） */
    private static final Map<String, String[]> DEFAULT_SLOT_TIMES = Map.of(
            "1-2", new String[]{"08:00", "09:50"},
            "3-4", new String[]{"10:10", "12:00"},
            "5-6", new String[]{"14:00", "15:50"},
            "7-8", new String[]{"16:10", "18:00"},
            "9-10", new String[]{"19:00", "20:50"}
    );

    private final AcademicExcelProcessor excelProcessor;
    private final cn.edu.cumt.campus.resource.domain.port.ObjectStoragePort storageService;
    private final IdempotencyStore idempotencyService;
    private final CollectionTaskRepository taskRepository;
    private final BuildingRepository buildingRepository;
    private final ClassroomRepository classroomRepository;
    private final SeatLayoutRepository seatLayoutRepository;
    private final OpeningRuleRepository openingRuleRepository;
    private final NoticeScopeStateRepository scopeStateRepository;
    private final NoticeRepository noticeRepository;
    private final NoticeDetailRepository noticeDetailRepository;
    private final SourceFileRepository sourceFileRepository;
    private final ResourceAuditLogRepository auditLogRepository;
    private final ObjectMapper objectMapper;

    public NoticeUploadUseCase(AcademicExcelProcessor excelProcessor,
                               cn.edu.cumt.campus.resource.domain.port.ObjectStoragePort storageService,
                               IdempotencyStore idempotencyService,
                               CollectionTaskRepository taskRepository,
                               BuildingRepository buildingRepository,
                               ClassroomRepository classroomRepository,
                               SeatLayoutRepository seatLayoutRepository,
                               OpeningRuleRepository openingRuleRepository,
                               NoticeScopeStateRepository scopeStateRepository,
                               NoticeRepository noticeRepository,
                               NoticeDetailRepository noticeDetailRepository,
                               SourceFileRepository sourceFileRepository,
                               ResourceAuditLogRepository auditLogRepository,
                               ObjectMapper objectMapper) {
        this.excelProcessor = excelProcessor;
        this.storageService = storageService;
        this.idempotencyService = idempotencyService;
        this.taskRepository = taskRepository;
        this.buildingRepository = buildingRepository;
        this.classroomRepository = classroomRepository;
        this.seatLayoutRepository = seatLayoutRepository;
        this.openingRuleRepository = openingRuleRepository;
        this.scopeStateRepository = scopeStateRepository;
        this.noticeRepository = noticeRepository;
        this.noticeDetailRepository = noticeDetailRepository;
        this.sourceFileRepository = sourceFileRepository;
        this.auditLogRepository = auditLogRepository;
        this.objectMapper = objectMapper;
    }

    public record UploadCommand(
            byte[] originalFileBytes,
            String originalFilename,
            String originalContentType,
            byte[] annotatedFileBytes,
            String annotatedFilename,
            String annotatedContentType,
            String sourceType,
            LocalDate targetDate,
            OffsetDateTime capturedAt,
            CollectionScope scope,
            String taskId,
            String roundId,
            Integer expectedRowCount,
            String idempotencyKey,
            String operatorId,
            String operatorRole,
            String traceId
    ) {
    }

    public record UploadResult(
            String noticeId,
            String taskId,
            String status,
            int reviewVersion,
            String comparedNoticeVersion,
            boolean isZeroEmptyList,
            int totalRowCount,
            int unresolvedErrorCount,
            int capacityDiffCount,
            String reviewDueAt
    ) {
    }

    @Transactional(rollbackFor = Exception.class)
    public UploadResult uploadAndIngest(UploadCommand cmd) {
        // 1. 角色权限与 sourceType 校验（TC-A-004）
        if (!"ACADEMIC_EXCEL".equals(cmd.sourceType()) && !"WECHAT_IMAGE".equals(cmd.sourceType())) {
            throw new BizException(ErrorCode.BAD_REQUEST, "未定义的 sourceType: " + cmd.sourceType());
        }
        boolean isCollector = "COLLECTOR_SVC".equals(cmd.operatorRole());
        boolean isAdmin = "RESOURCE_ADMIN".equals(cmd.operatorRole());
        if (!isCollector && !isAdmin) {
            throw new BizException(ErrorCode.FORBIDDEN, "当前角色无权上传公告原件");
        }
        if (isCollector && !"ACADEMIC_EXCEL".equals(cmd.sourceType())) {
            throw new BizException(ErrorCode.FORBIDDEN, "采集服务身份禁止上传公众号原图（40301）");
        }
        if (cmd.originalFileBytes() == null || cmd.originalFileBytes().length == 0) {
            throw new BizException(ErrorCode.BAD_REQUEST, "原件 file 不能为空");
        }
        if (cmd.scope() == null || cmd.targetDate() == null || cmd.capturedAt() == null) {
            throw new BizException(ErrorCode.BAD_REQUEST, "缺少必需元数据 date / capturedAt / scope");
        }
        validateScopeOwnership(cmd);

        // 2. 幂等校验（SRS §3.2.1 / BR-A-020 / TC-A-004 / TC-A-024）
        String requestHash = computeRequestHash(cmd);
        Optional<UploadResult> cached = idempotencyService.findExisting(
                cmd.operatorId(), ENDPOINT_KEY, cmd.idempotencyKey(), requestHash, UploadResult.class);
        if (cached.isPresent()) {
            return cached.get();
        }

        String periodPair = cmd.scope().toPeriodPair();
        CollectionTaskEntity task = resolveOrCreateTask(cmd, isCollector, periodPair);

        if ("WECHAT_IMAGE".equals(cmd.sourceType())) {
            String ct = cmd.originalContentType() != null ? cmd.originalContentType().toLowerCase(Locale.ROOT) : "";
            String fn = cmd.originalFilename() != null ? cmd.originalFilename().toLowerCase(Locale.ROOT) : "";
            boolean validMime = ct.startsWith("image/png") || ct.startsWith("image/jpeg")
                    || ct.startsWith("image/webp");
            boolean validExt = fn.endsWith(".png") || fn.endsWith(".jpg")
                    || fn.endsWith(".jpeg") || fn.endsWith(".webp");
            if ((!validMime && !validExt) || !hasValidImageMagicBytes(cmd.originalFileBytes())) {
                throw new BizException(ErrorCode.BAD_REQUEST, "公众号原图必须为合法的 PNG/JPG/WEBP 图片（魔数校验未通过）");
            }
        }
        // 3. 教务 Excel 专项校验与解析
        AcademicExcelProcessor.ParsedWorkbook parsed = null;
        Map<String, String> queryInfoMeta = null;
        if ("ACADEMIC_EXCEL".equals(cmd.sourceType())) {
            if (isCollector && (cmd.annotatedFileBytes() == null || cmd.annotatedFileBytes().length == 0)) {
                throw new BizException(ErrorCode.BAD_REQUEST, "自动教务上传必须同时提交 annotatedFile 副本");
            }
            parsed = excelProcessor.parseOriginal(cmd.originalFileBytes());
            Integer expected = cmd.expectedRowCount() != null ? cmd.expectedRowCount() : task.getExpectedRowCount();
            excelProcessor.verifyExpectedRowCount(parsed, expected);

            if (cmd.annotatedFileBytes() != null && cmd.annotatedFileBytes().length > 0) {
                queryInfoMeta = excelProcessor.parseQueryInfoSheet(cmd.annotatedFileBytes());
                verifyAnnotatedCopyConsistency(queryInfoMeta, cmd, task, periodPair);
            }
        }

        // 4. 构造待审 Notice 与明细行（BR-A-008 / BR-A-013 / BR-A-016）
        OpeningRuleEntity activeRule = openingRuleRepository.findFirstByCurrentTrueOrderByVersionSeqDesc()
                .orElseGet(this::defaultFallbackRule);

        String comparedVersion = scopeStateRepository
                .findByCampusAndBuildingIdAndVenueCategoryAndTargetDateAndPeriodPair(
                        cmd.scope().campus(), cmd.scope().buildingId(), cmd.scope().venueCategory(),
                        cmd.targetDate(), periodPair)
                .map(NoticeScopeStateEntity::getActiveNoticeVersion)
                .orElse(null);

        String noticeId = "NTC-" + UUID.randomUUID().toString().substring(0, 18).toUpperCase();
        Instant capturedInstant = cmd.capturedAt().toInstant();
        Instant reviewDueAt = task.getScheduledAt().plus(Duration.ofMinutes(activeRule.getReviewTimeoutMinutes()));
        ZonedDateTime dayStart = cmd.targetDate().atStartOfDay(CAMPUS_ZONE);
        ValidityWindow validityWindow = resolveValidityWindow(
                activeRule, cmd.targetDate(), periodPair, dayStart, capturedInstant);
        Instant validFrom = validityWindow.validFrom();
        Instant validTo = validityWindow.validTo();

        List<NoticeDetailEntity> detailEntities = new ArrayList<>();
        int errorCount = 0;
        int capacityDiffCount = 0;
        StringBuilder canonicalContent = new StringBuilder();

        if (parsed != null) {
            Set<String> seenRoomIds = new HashSet<>();
            for (AcademicExcelProcessor.ParsedRow row : parsed.rows()) {
                NoticeDetailEntity d = buildDetailEntity(noticeId, row, cmd.scope(), seenRoomIds);
                if ("ERROR".equals(d.getRowStatus())) {
                    errorCount++;
                }
                if (d.isHasCapacityDiff()) {
                    capacityDiffCount++;
                }
                detailEntities.add(d);
                canonicalContent.append(d.getMatchedRoomId()).append(':')
                        .append(d.getAcademicSeatCount()).append(';');
            }
        }

        NoticeEntity notice = new NoticeEntity();
        notice.setNoticeId(noticeId);
        notice.setTaskId(task.getTaskId());
        notice.setRoundId(task.getRoundId());
        notice.setSourceType(cmd.sourceType());
        notice.setCampus(cmd.scope().campus());
        notice.setBuildingId(cmd.scope().buildingId());
        notice.setVenueCategory(cmd.scope().venueCategory());
        notice.setTargetDate(cmd.targetDate());
        notice.setPeriodPair(periodPair);
        notice.setStatus("PENDING_REVIEW");
        notice.setReviewVersion(1);
        notice.setComparedNoticeVersion(comparedVersion);
        notice.setZeroEmptyList(parsed != null && parsed.isZeroEmptyList());
        notice.setTotalRowCount(detailEntities.size());
        notice.setUnresolvedErrorCount(errorCount);
        notice.setCapacityDiffCount(capacityDiffCount);
        notice.setCapturedAt(capturedInstant);
        notice.setValidFrom(validFrom);
        notice.setValidTo(validTo);
        notice.setReviewDueAt(reviewDueAt);
        notice.setContentSha256(cn.edu.cumt.campus.resource.domain.policy.NoticeContentHash.compute(
                detailEntities.stream()
                        .map(d -> new cn.edu.cumt.campus.resource.domain.policy.NoticeContentHash.RowEntry(
                                d.getRowStatus(), d.getMatchedRoomId(), d.getAcademicSeatCount()))
                        .toList()
        ));
        notice.setRuleVersion(activeRule.getRuleVersion());
        noticeRepository.save(notice);

        if (!detailEntities.isEmpty()) {
            noticeDetailRepository.saveAll(detailEntities);
        }

        // 5. 归档原件与副本至 OBS（本地模拟）并登记 source_file（FR-A-004）
        String uploadMode = isCollector ? "AUTO_COLLECT"
                : ("WECHAT_IMAGE".equals(cmd.sourceType()) ? "MANUAL_WECHAT" : "MANUAL_REUPLOAD");

        String origRole = "WECHAT_IMAGE".equals(cmd.sourceType())
                ? "WECHAT_ORIGINAL_IMAGE" : "ACADEMIC_ORIGINAL";
        archiveFile(task.getTaskId(), noticeId, origRole,
                cmd.originalFilename() != null ? cmd.originalFilename() : (task.getTaskId() + "_raw.xlsx"),
                cmd.originalContentType() != null ? cmd.originalContentType() : "application/octet-stream",
                cmd.originalFileBytes(), null, cmd.operatorId(), uploadMode);

        if (cmd.annotatedFileBytes() != null && cmd.annotatedFileBytes().length > 0) {
            archiveFile(task.getTaskId(), noticeId, "ACADEMIC_ANNOTATED_COPY",
                    cmd.annotatedFilename() != null ? cmd.annotatedFilename() : (task.getTaskId() + "_annotated.xlsx"),
                    cmd.annotatedContentType() != null ? cmd.annotatedContentType()
                            : "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                    cmd.annotatedFileBytes(), queryInfoMeta, cmd.operatorId(), uploadMode);
        }

        // 6. 更新采集任务状态为 PARSED
        task.setActualRowCount(detailEntities.size());
        task.setRowCountVerified(true);
        task.setCapturedAt(capturedInstant);
        task.setStage("PARSED");
        task.setUploadFinishedAt(Instant.now());
        task.setUpdatedAt(Instant.now());
        taskRepository.save(task);

        UploadResult result = new UploadResult(
                noticeId,
                task.getTaskId(),
                notice.getStatus(),
                notice.getReviewVersion(),
                notice.getComparedNoticeVersion(),
                notice.isZeroEmptyList(),
                notice.getTotalRowCount(),
                notice.getUnresolvedErrorCount(),
                notice.getCapacityDiffCount(),
                ApiTimeFormat.format(reviewDueAt)
        );

        idempotencyService.saveRecord(cmd.operatorId(), ENDPOINT_KEY, cmd.idempotencyKey(), requestHash, result);
        writeUploadAudit(cmd, notice);
        return result;
    }

    private CollectionTaskEntity resolveOrCreateTask(UploadCommand cmd, boolean isCollector, String periodPair) {
        if (isCollector) {
            if (cmd.taskId() == null || cmd.taskId().isBlank()) {
                throw new BizException(ErrorCode.BAD_REQUEST, "自动采集上传必须传入已登记的 taskId");
            }
            CollectionTaskEntity task = taskRepository.findByTaskId(cmd.taskId())
                    .orElseThrow(() -> new BizException(ErrorCode.BAD_REQUEST, "未找到已登记的采集任务: " + cmd.taskId()));
            String scopeCampus = cmd.scope().campus() == null ? "" : cmd.scope().campus().trim();
            String scopeTerm = cmd.scope().term() == null ? "" : cmd.scope().term().trim();
            // 核对任务与上传条件归属一致（TC-A-022，含校区/学期/周次/星期避免跨校区误覆盖）
            if (!Objects.equals(task.getTargetDate(), cmd.targetDate())
                    || !Objects.equals(task.getCampus(), scopeCampus)
                    || !Objects.equals(task.getTermCode(), scopeTerm)
                    || task.getAcademicWeek() != cmd.scope().week()
                    || task.getWeekday() != cmd.scope().weekday()
                    || !Objects.equals(task.getBuildingId(), cmd.scope().buildingId().trim())
                    || !Objects.equals(task.getPeriodPair(), periodPair)
                    || !Objects.equals(task.getVenueCategory(), cmd.scope().venueCategory().trim())) {
                throw new BizException(ErrorCode.BAD_REQUEST, "上传范围与已登记采集任务条件不匹配");
            }
            if (cmd.expectedRowCount() != null) {
                task.setExpectedRowCount(cmd.expectedRowCount());
            }
            return task;
        }
        // 管理员人工补传：若传了既有 taskId 则关联，否则自动登记一条 MANUAL_UPLOAD 任务
        if (cmd.taskId() != null && !cmd.taskId().isBlank()) {
            Optional<CollectionTaskEntity> existing = taskRepository.findByTaskId(cmd.taskId());
            if (existing.isPresent()) {
                CollectionTaskEntity existingTask = existing.get();
                boolean sameScope = Objects.equals(existingTask.getTargetDate(), cmd.targetDate())
                        && Objects.equals(existingTask.getCampus(), cmd.scope().campus().trim())
                        && Objects.equals(existingTask.getTermCode(), cmd.scope().term().trim())
                        && existingTask.getAcademicWeek() == cmd.scope().week()
                        && existingTask.getWeekday() == cmd.scope().weekday()
                        && Objects.equals(existingTask.getBuildingId(), cmd.scope().buildingId().trim())
                        && Objects.equals(existingTask.getVenueCategory(), cmd.scope().venueCategory().trim())
                        && Objects.equals(existingTask.getPeriodPair(), periodPair);
                if (!sameScope) {
                    throw new BizException(ErrorCode.BAD_REQUEST,
                            "管理员补传关联的 taskId 与上传范围不匹配: " + cmd.taskId());
                }
                return existingTask;
            }
        }
        CollectionTaskEntity manual = new CollectionTaskEntity();
        String tid = (cmd.taskId() != null && !cmd.taskId().isBlank())
                ? cmd.taskId() : "MANUAL-" + UUID.randomUUID().toString().substring(0, 16);
        manual.setTaskId(tid);
        manual.setRoundId(cmd.roundId() != null ? cmd.roundId() : "MANUAL-" + cmd.targetDate());
        manual.setTriggerMode("MANUAL_UPLOAD");
        manual.setSourceType(cmd.sourceType());
        manual.setTargetDate(cmd.targetDate());
        manual.setTermCode(cmd.scope().term());
        manual.setAcademicWeek(cmd.scope().week());
        manual.setWeekday(cmd.scope().weekday());
        manual.setCampus(cmd.scope().campus());
        manual.setBuildingId(cmd.scope().buildingId());
        manual.setVenueCategory(cmd.scope().venueCategory());
        manual.setPeriodPair(periodPair);
        manual.setStage("UPLOADING");
        manual.setExpectedRowCount(cmd.expectedRowCount());
        manual.setUploadIdempotencyKey(idempotencyService.deriveUploadTaskKey(
                cmd.operatorId(), ENDPOINT_KEY, cmd.idempotencyKey()));
        return taskRepository.save(manual);
    }

    private void verifyAnnotatedCopyConsistency(Map<String, String> meta, UploadCommand cmd,
                                                CollectionTaskEntity task, String periodPair) {
        if (!Objects.equals(meta.get("taskId"), task.getTaskId())
                || !Objects.equals(meta.get("targetDate"), cmd.targetDate().toString())
                || !Objects.equals(meta.get("term"), cmd.scope().term())
                || !Objects.equals(meta.get("week"), String.valueOf(cmd.scope().week()))
                || !Objects.equals(meta.get("weekday"), String.valueOf(cmd.scope().weekday()))
                || !Objects.equals(meta.get("campus"), cmd.scope().campus())
                || !Objects.equals(meta.get("buildingId"), cmd.scope().buildingId())
                || !Objects.equals(meta.get("periodPair"), periodPair)
                || !Objects.equals(meta.get("venueCategory"), cmd.scope().venueCategory())) {
            throw new BizException(ErrorCode.BAD_REQUEST,
                    "Excel 副本“查询信息”工作表与上传任务范围/归属不匹配（TC-A-022）");
        }
    }

    private NoticeDetailEntity buildDetailEntity(String noticeId, AcademicExcelProcessor.ParsedRow row,
                                                 CollectionScope scope, Set<String> seenRoomIds) {
        NoticeDetailEntity d = new NoticeDetailEntity();
        d.setRowId("ROW-" + UUID.randomUUID().toString().substring(0, 16));
        d.setNoticeId(noticeId);
        d.setRowNo(row.rowNo());
        d.setRawVenueName(row.rawVenueName());
        d.setRawSeatCountText(row.rawSeatCountText());
        d.setDraftVenueName(row.rawVenueName());

        // 1. 解析座位数（非负整数，含数字文本 BR-A-008）
        Integer parsedSeat = parseNonNegativeInt(row.rawSeatCountText());
        d.setAcademicSeatCount(parsedSeat);

        // 2. 在本楼宇 + 场地类别范围内唯一匹配教室（按台账动态匹配，支持零代码新增楼栋/教室）
        Optional<ClassroomEntity> matchedOpt = (row.rawVenueName() == null || row.rawVenueName().isBlank())
                ? Optional.empty()
                : classroomRepository.findByBuildingIdAndVenueCategoryAndAcademicVenueName(
                        scope.buildingId(), scope.venueCategory(), row.rawVenueName().trim());

        if (matchedOpt.isEmpty()) {
            // 仅“线上教室”等非实体场地自动留痕过滤；其余无法匹配的场地按 ERROR(VENUE_NAME) 阻断核验，禁止静默丢弃
            if (row.rawVenueName() != null && row.rawVenueName().contains("线上")) {
                d.setRowStatus("REMOVED");
                d.setErrorReason("非实体自习教室，已自动过滤: " + row.rawVenueName().trim());
                return d;
            }
            d.setRowStatus("ERROR");
            d.setErrorField("VENUE_NAME");
            d.setErrorReason("在范围(" + scope.buildingId() + "/" + scope.venueCategory() + ")内无法匹配教室: "
                    + row.rawVenueName());
            return d;
        }
        ClassroomEntity room = matchedOpt.get();
        if (!seenRoomIds.add(room.getRoomId())) {
            d.setMatchedRoomId(room.getRoomId());
            d.setRowStatus("ERROR");
            d.setErrorField("DUPLICATE_ROOM");
            d.setErrorReason("同一清单中重复出现教室: " + room.getRoomId());
            return d;
        }
        d.setMatchedRoomId(room.getRoomId());

        if (parsedSeat == null) {
            d.setRowStatus("ERROR");
            d.setErrorField("SEAT_COUNT");
            d.setErrorReason("座位数缺失或非合法非负整数: " + row.rawSeatCountText());
            return d;
        }

        // 3. 比对已发布布局容量（BR-A-016 / TC-A-020：仅提示不阻断发布）
        if (room.getCurrentLayoutVersion() != null) {
            seatLayoutRepository.findByRoomIdAndLayoutVersion(room.getRoomId(), room.getCurrentLayoutVersion())
                    .ifPresent(layout -> {
                        d.setLayoutCapacitySnapshot(layout.getCapacity());
                        d.setHasCapacityDiff(!Objects.equals(layout.getCapacity(), parsedSeat));
                    });
        }
        d.setRowStatus("VALID");
        return d;
    }

    private Integer parseNonNegativeInt(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        String trimmed = text.trim();
        if (!trimmed.matches("^\\d+$")) {
            return null;
        }
        try {
            return Integer.parseInt(trimmed);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private void archiveFile(String taskId, String noticeId, String fileRole, String filename,
                             String contentType, byte[] bytes, Map<String, String> queryInfoMeta,
                             String uploadedBy, String uploadMode) {
        String safeExt = extractSafeExtension(filename);
        String key = String.format("notices/%s/%s/%s%s", noticeId, fileRole.toLowerCase(Locale.ROOT),
                UUID.randomUUID(), safeExt);
        ObjectStoragePort.StoredObject stored = storageService.putObject(key, bytes);
        // 仅在确定事务回滚时补偿删除已落盘对象；状态未知时留待后续对账，避免误删可能已提交的对象
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            String uploadedKey = stored.objectKey();
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    if (status == STATUS_ROLLED_BACK) {
                        storageService.deleteObject(uploadedKey);
                    } else if (status == STATUS_UNKNOWN) {
                        log.warn("Notice upload transaction completion status unknown; skipping blind delete key={}",
                                uploadedKey);
                    }
                }
            });
        }

        SourceFileEntity sf = new SourceFileEntity();
        sf.setFileId("FILE-" + UUID.randomUUID().toString().substring(0, 16));
        sf.setTaskId(taskId);
        sf.setNoticeId(noticeId);
        sf.setFileRole(fileRole);
        sf.setObsBucket(stored.bucket());
        sf.setObsObjectKey(stored.objectKey());
        sf.setOriginalFilename(filename);
        sf.setContentType(contentType);
        sf.setFileSizeBytes(stored.sizeBytes());
        sf.setSha256Checksum(stored.sha256());
        if (queryInfoMeta != null) {
            try {
                sf.setQueryInfoMeta(objectMapper.writeValueAsString(queryInfoMeta));
            } catch (JsonProcessingException ex) {
                log.warn("序列化 queryInfoMeta 失败 taskId={} noticeId={}", taskId, noticeId, ex);
            }
        }
        sf.setUploadedBy(uploadedBy);
        sf.setUploadMode(uploadMode);
        sourceFileRepository.save(sf);
    }

    private String computeRequestHash(UploadCommand cmd) {
        String origHash = LocalObjectStorageAdapter.sha256Hex(cmd.originalFileBytes());
        String annHash = (cmd.annotatedFileBytes() != null && cmd.annotatedFileBytes().length > 0)
                ? LocalObjectStorageAdapter.sha256Hex(cmd.annotatedFileBytes()) : "";
        String raw = String.join("|",
                cmd.sourceType(),
                String.valueOf(cmd.targetDate()),
                cmd.capturedAt().toInstant().toString(),
                String.valueOf(cmd.scope()),
                String.valueOf(cmd.taskId()),
                String.valueOf(cmd.roundId()),
                String.valueOf(cmd.expectedRowCount()),
                origHash,
                annHash
        );
        return LocalObjectStorageAdapter.sha256Hex(raw.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * 上传入口统一校验 scope：范围字段必须为规范值（必填、长度上限、无首尾空白），
     * 且校区必须与楼栋台账归属一致；后续摘要、任务登记、查询与公告写入均使用同一规范值，
     * 避免带空白的校区绕过归属校验后在另一校区名下写入公告/覆盖同楼栋教室资格。
     */
    private void validateScopeOwnership(UploadCommand cmd) {
        CollectionScope scope = cmd.scope();
        requireCanonicalScopeString(scope.term(), "term", 32);
        String campus = requireCanonicalScopeString(scope.campus(), "campus", 32);
        String buildingId = requireCanonicalScopeString(scope.buildingId(), "buildingId", 16);
        requireCanonicalScopeString(scope.venueCategory(), "venueCategory", 32);
        if (scope.week() < 1 || scope.week() > 255) {
            throw new BizException(ErrorCode.BAD_REQUEST, "scope.week 必须在 1..255 之间");
        }
        if (scope.weekday() < 1 || scope.weekday() > 7) {
            throw new BizException(ErrorCode.BAD_REQUEST, "scope.weekday 必须在 1..7 之间");
        }
        scope.toPeriodPair();
        BuildingEntity building = buildingRepository.findByBuildingId(buildingId)
                .orElseThrow(() -> new BizException(ErrorCode.BAD_REQUEST, "上传范围楼栋不存在: " + buildingId));
        if (!Objects.equals(building.getCampus(), campus)) {
            throw new BizException(ErrorCode.BAD_REQUEST,
                    "上传 scope 校区与楼栋归属不一致: scope=" + campus + ", building=" + building.getCampus());
        }
    }

    private static String requireCanonicalScopeString(String value, String field, int maxLength) {
        if (value == null || value.isBlank()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "scope." + field + " 必填");
        }
        if (value.length() > maxLength) {
            throw new BizException(ErrorCode.BAD_REQUEST, "scope." + field + " 长度不能超过 " + maxLength);
        }
        if (!value.equals(value.trim())) {
            throw new BizException(ErrorCode.BAD_REQUEST, "scope." + field + " 不能包含首尾空白");
        }
        return value;
    }

    private record ValidityWindow(Instant validFrom, Instant validTo) {
    }

    /**
     * 公告有效期计算：读取开放规则 slotMapping.doubleSlots.{periodPair}.start/end 与
     * validityPolicy.expireAtSlotEnd。expireAtSlotEnd=true 时 validTo 为时段结束，
     * validFrom 为 min(max(capturedAt, 目标日-1天 00:00:00), 时段开始)，既确保预采的当日后续
     * 时段与次日预取公告发布后立即可查，也防止异常回溯的 capturedAt 将生效时间过度提前，
     * 且严格在时段结束时过期；false 时整日有效 [当日 00:00:00, 当日 23:59:59]；
     * 规则缺失时段时回落整日有效期。
     */
    private ValidityWindow resolveValidityWindow(OpeningRuleEntity activeRule, LocalDate targetDate,
                                                 String periodPair, ZonedDateTime dayStart,
                                                 Instant capturedInstant) {
        Instant dayStartInstant = dayStart.toInstant();
        Instant dayEndInstant = dayStart.plusDays(1).minusSeconds(1).toInstant();
        boolean expireAtSlotEnd = parseExpireAtSlotEnd(
                activeRule != null ? activeRule.getValidityPolicyJson() : null);
        if (!expireAtSlotEnd) {
            return new ValidityWindow(dayStartInstant, dayEndInstant);
        }
        String[] times = resolveSlotTimes(
                activeRule != null ? activeRule.getSlotMappingJson() : null, periodPair);
        if (times == null) {
            return new ValidityWindow(dayStartInstant, dayEndInstant);
        }
        try {
            LocalTime start = LocalTime.parse(times[0].trim());
            LocalTime end = LocalTime.parse(times[1].trim());
            Instant slotStart = targetDate.atTime(start).atZone(CAMPUS_ZONE).toInstant();
            Instant slotEnd = targetDate.atTime(end).atZone(CAMPUS_ZONE).toInstant();
            Instant earliestAllowed = dayStart.minusDays(1).toInstant();
            Instant effectiveCaptured = capturedInstant.isBefore(earliestAllowed)
                    ? earliestAllowed : capturedInstant;
            Instant validFrom = effectiveCaptured.isBefore(slotStart) ? effectiveCaptured : slotStart;
            return new ValidityWindow(validFrom, slotEnd);
        } catch (Exception e) {
            log.warn("开放规则时段起止时间格式非法，回落整日有效期 periodPair={} times={}",
                    periodPair, Arrays.toString(times), e);
            return new ValidityWindow(dayStartInstant, dayEndInstant);
        }
    }

    private boolean parseExpireAtSlotEnd(String validityPolicyJson) {
        if (validityPolicyJson == null || validityPolicyJson.isBlank()) {
            return true;
        }
        try {
            JsonNode flag = objectMapper.readTree(validityPolicyJson).path("expireAtSlotEnd");
            if (flag.isBoolean()) {
                return flag.asBoolean();
            }
        } catch (Exception e) {
            log.warn("validityPolicy.expireAtSlotEnd 解析失败，回落默认 true: {}", e.getMessage());
        }
        return true;
    }

    private String[] resolveSlotTimes(String slotMappingJson, String periodPair) {
        if (slotMappingJson != null && !slotMappingJson.isBlank()) {
            try {
                JsonNode slot = objectMapper.readTree(slotMappingJson).path("doubleSlots").path(periodPair);
                JsonNode start = slot.path("start");
                JsonNode end = slot.path("end");
                if (start.isTextual() && end.isTextual()
                        && !start.asText().isBlank() && !end.asText().isBlank()) {
                    return new String[]{start.asText(), end.asText()};
                }
            } catch (Exception e) {
                log.warn("slotMapping.doubleSlots 解析失败 periodPair={}: {}", periodPair, e.getMessage());
            }
        }
        return DEFAULT_SLOT_TIMES.get(periodPair);
    }

    private OpeningRuleEntity defaultFallbackRule() {
        OpeningRuleEntity rule = new OpeningRuleEntity();
        rule.setRuleVersion("RULE-2026-V1.0");
        rule.setReviewTimeoutMinutes(60);
        return rule;
    }

    private void writeUploadAudit(UploadCommand cmd, NoticeEntity notice) {
        try {
            ResourceAuditLogEntity logEntity = new ResourceAuditLogEntity();
            logEntity.setAuditId(UUID.randomUUID().toString());
            logEntity.setEventCategory("COLLECTION");
            logEntity.setActionType("NOTICE_SOURCE_UPLOAD");
            logEntity.setTargetType("NOTICE");
            logEntity.setTargetId(notice.getNoticeId());
            logEntity.setNoticeId(notice.getNoticeId());
            logEntity.setTaskId(notice.getTaskId());
            logEntity.setAfterSnapshot(objectMapper.writeValueAsString(Map.of(
                    "status", notice.getStatus(),
                    "totalRowCount", notice.getTotalRowCount(),
                    "unresolvedErrorCount", notice.getUnresolvedErrorCount(),
                    "isZeroEmptyList", notice.isZeroEmptyList()
            )));
            logEntity.setResultCode(0);
            logEntity.setOperatorId(cmd.operatorId());
            logEntity.setOperatorRole(cmd.operatorRole());
            logEntity.setTraceId(cmd.traceId() != null ? cmd.traceId() : UUID.randomUUID().toString());
            AuthContext.Principal p = AuthContext.get();
            logEntity.setClientIp(p != null ? p.clientIp() : "127.0.0.1");
            auditLogRepository.save(logEntity);
        } catch (Exception e) {
            throw new IllegalStateException("写入上传审计日志失败", e);
        }
    }

    private static boolean hasValidImageMagicBytes(byte[] bytes) {
        if (bytes == null || bytes.length < 12) {
            return false;
        }
        // PNG: 89 50 4E 47 0D 0A 1A 0A
        boolean isPng = (bytes[0] & 0xFF) == 0x89 && bytes[1] == 0x50 && bytes[2] == 0x4E && bytes[3] == 0x47
                && bytes[4] == 0x0D && bytes[5] == 0x0A && bytes[6] == 0x1A && bytes[7] == 0x0A;
        // JPEG: FF D8 FF
        boolean isJpeg = (bytes[0] & 0xFF) == 0xFF && (bytes[1] & 0xFF) == 0xD8 && (bytes[2] & 0xFF) == 0xFF;
        // WEBP: RIFF....WEBP
        boolean isWebp = bytes[0] == 'R' && bytes[1] == 'I' && bytes[2] == 'F' && bytes[3] == 'F'
                && bytes[8] == 'W' && bytes[9] == 'E' && bytes[10] == 'B' && bytes[11] == 'P';
        return isPng || isJpeg || isWebp;
    }

    private static String extractSafeExtension(String filename) {
        if (filename == null) {
            return ".bin";
        }
        int dot = filename.lastIndexOf('.');
        if (dot < 0 || dot == filename.length() - 1) {
            return ".bin";
        }
        String ext = filename.substring(dot).toLowerCase(Locale.ROOT);
        return ext.matches("^\\.[a-z0-9]{1,8}$") ? ext : ".bin";
    }
}
