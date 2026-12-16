package cn.edu.cumt.campus.resource.application;

import cn.edu.cumt.campus.resource.domain.model.CollectionScope;
import cn.edu.cumt.campus.resource.infrastructure.excel.AcademicExcelProcessor;
import cn.edu.cumt.campus.resource.infrastructure.security.AuthContext;
import cn.edu.cumt.campus.resource.domain.exception.BizException;
import cn.edu.cumt.campus.resource.domain.exception.ErrorCode;
import cn.edu.cumt.campus.resource.domain.port.IdempotencyStore;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.*;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.*;
import cn.edu.cumt.campus.resource.infrastructure.storage.LocalObjectStorageAdapter;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;

/**
 * IF-A-07a 采集原件/副本上传、交叉校验、自动解析录入与待审清单生成服务。
 * 严格对齐 SRS §3.2.3、FR-A-004/005/006、BR-A-008/013/016/018/019/020。
 */
@Service
public class NoticeUploadUseCase {

    public static final String ENDPOINT_KEY = "POST:/api/v1/resource/notices";
    private static final Logger log = LoggerFactory.getLogger(NoticeUploadUseCase.class);
    private static final ZoneId CAMPUS_ZONE = ZoneId.of("Asia/Shanghai");
    /** 正规实体教室命名正则（博1~博5 + 房间号），用于自动识别并忽略“线上教室”等非实体场地 */
    private static final java.util.regex.Pattern PHYSICAL_ROOM_PATTERN =
            java.util.regex.Pattern.compile("^博[1-5]-[A-Za-z]\\d{3}[A-Za-z]?$");

    private final AcademicExcelProcessor excelProcessor;
    private final cn.edu.cumt.campus.resource.domain.port.ObjectStoragePort storageService;
    private final IdempotencyStore idempotencyService;
    private final CollectionTaskRepository taskRepository;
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

    @Transactional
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
            boolean validMime = ct.startsWith("image/png") || ct.startsWith("image/jpeg") || ct.startsWith("image/webp");
            boolean validExt = fn.endsWith(".png") || fn.endsWith(".jpg") || fn.endsWith(".jpeg") || fn.endsWith(".webp");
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
        Instant validFrom = dayStart.toInstant();
        Instant validTo = dayStart.plusDays(1).minusSeconds(1).toInstant();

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
                reviewDueAt.atZone(CAMPUS_ZONE).toOffsetDateTime().toString()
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
            // 核对任务与上传条件归属一致（TC-A-022）
            if (!task.getTargetDate().equals(cmd.targetDate())
                    || !task.getBuildingId().equals(cmd.scope().buildingId())
                    || !task.getPeriodPair().equals(periodPair)
                    || !task.getVenueCategory().equals(cmd.scope().venueCategory())) {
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
                return existing.get();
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
        manual.setUploadIdempotencyKey(cmd.idempotencyKey());
        return taskRepository.save(manual);
    }

    private void verifyAnnotatedCopyConsistency(Map<String, String> meta, UploadCommand cmd,
                                                CollectionTaskEntity task, String periodPair) {
        if (!Objects.equals(meta.get("taskId"), task.getTaskId())
                || !Objects.equals(meta.get("targetDate"), cmd.targetDate().toString())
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

        // 1.5 非实体教室（如“博5-BC区线上教室”）留痕但自动标记 REMOVED，不进入推荐也不阻断整单核验
        if (row.rawVenueName() != null && !row.rawVenueName().isBlank()
                && !PHYSICAL_ROOM_PATTERN.matcher(row.rawVenueName().trim()).matches()) {
            d.setRowStatus("REMOVED");
            d.setErrorReason("非实体自习教室，已自动过滤: " + row.rawVenueName().trim());
            return d;
        }

        // 2. 在本楼宇 + 场地类别范围内唯一匹配教室
        Optional<ClassroomEntity> matchedOpt = (row.rawVenueName() == null || row.rawVenueName().isBlank())
                ? Optional.empty()
                : classroomRepository.findByBuildingIdAndVenueCategoryAndAcademicVenueName(
                        scope.buildingId(), scope.venueCategory(), row.rawVenueName().trim());

        if (matchedOpt.isEmpty()) {
            d.setRowStatus("ERROR");
            d.setErrorField("VENUE_NAME");
            d.setErrorReason("在范围(" + scope.buildingId() + "/" + scope.venueCategory() + ")内无法匹配教室: " + row.rawVenueName());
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
        cn.edu.cumt.campus.resource.domain.port.ObjectStoragePort.StoredObject stored = storageService.putObject(key, bytes);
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
            } catch (Exception ignored) {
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
                String.valueOf(cmd.expectedRowCount()),
                origHash,
                annHash
        );
        return LocalObjectStorageAdapter.sha256Hex(raw.getBytes(StandardCharsets.UTF_8));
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
