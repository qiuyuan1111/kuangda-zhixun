package cn.edu.cumt.campus.resource.application;

import cn.edu.cumt.campus.resource.domain.model.CollectionScope;
import cn.edu.cumt.campus.resource.domain.model.ApiTimeFormat;
import cn.edu.cumt.campus.resource.infrastructure.security.AuthContext;
import cn.edu.cumt.campus.resource.domain.exception.BizException;
import cn.edu.cumt.campus.resource.domain.exception.ErrorCode;
import cn.edu.cumt.campus.resource.domain.port.EventPublisher;
import cn.edu.cumt.campus.resource.domain.port.IdempotencyStore;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.CollectionTaskEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.NoticeScopeStateEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.ResourceAuditLogEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.CollectionTaskRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.NoticeScopeStateRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.ResourceAuditLogRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * 采集任务台账与双阶段状态推进服务（对齐 A-API-17 / A-API-18 / A-API-19 与 BR-A-014/017/020）。
 */
@Service
public class CollectionTaskUseCase {

    private static final int MIN_PAGE = 1;
    private static final int MIN_PAGE_SIZE = 1;
    private static final int MAX_PAGE_SIZE = 100;
    private static final Set<String> TRIGGER_MODES = Set.of("SCHEDULED", "MANUAL_TRIGGER", "MANUAL_UPLOAD");
    private static final Set<String> SOURCE_TYPES = Set.of("ACADEMIC_EXCEL", "WECHAT_IMAGE");
    private static final Set<String> STAGES = Set.of(
            "REGISTERED", "FETCHING", "FETCH_RETRYING", "FETCH_FAILED",
            "UPLOADING", "UPLOAD_FAILED", "UPLOADED", "PARSED"
    );

    private final CollectionTaskRepository taskRepository;
    private final NoticeScopeStateRepository scopeStateRepository;
    private final EventPublisher eventPublisher;
    private final IdempotencyStore idempotencyStore;
    private final ResourceAuditLogRepository auditLogRepository;
    private final ObjectMapper objectMapper;

    public CollectionTaskUseCase(CollectionTaskRepository taskRepository,
                                 NoticeScopeStateRepository scopeStateRepository,
                                 EventPublisher eventPublisher,
                                 IdempotencyStore idempotencyStore,
                                 ResourceAuditLogRepository auditLogRepository,
                                 ObjectMapper objectMapper) {
        this.taskRepository = taskRepository;
        this.scopeStateRepository = scopeStateRepository;
        this.eventPublisher = eventPublisher;
        this.idempotencyStore = idempotencyStore;
        this.auditLogRepository = auditLogRepository;
        this.objectMapper = objectMapper;
    }

    public record CreateTaskRequest(
            String taskId,
            String roundId,
            String triggerMode,
            String sourceType,
            LocalDate targetDate,
            CollectionScope scope,
            OffsetDateTime scheduledAt
    ) {
    }

    public record CreateTaskResponse(String taskId, String stage, String createdAt) {
    }

    public record ReportStageRequest(
            String stage,
            Integer fetchAttemptCount,
            Integer uploadAttemptCount,
            Integer expectedRowCount,
            String uploadIdempotencyKey,
            String errorCode,
            String errorMessage
    ) {
    }

    public record ReportStageResponse(
            String taskId,
            String stage,
            String fallbackStrategy,
            boolean fallbackHandled
    ) {
    }

    @Transactional(rollbackFor = Exception.class)
    public CreateTaskResponse registerTask(CreateTaskRequest req,
                                           String operatorId,
                                           String operatorRole,
                                           String traceId) {
        String internalKey = "INTERNAL-REG-" + (req != null && req.taskId() != null ? req.taskId() : UUID.randomUUID());
        return registerTask(req, internalKey, operatorId, operatorRole, traceId);
    }

    @Transactional(rollbackFor = Exception.class)
    public CreateTaskResponse registerTask(CreateTaskRequest req, String idempotencyKey,
                                           String operatorId, String operatorRole, String traceId) {
        if (req == null || req.taskId() == null || req.taskId().isBlank()
                || req.scope() == null || req.targetDate() == null) {
            throw new BizException(ErrorCode.BAD_REQUEST, "缺少必需的采集任务参数");
        }
        String taskId = req.taskId().trim();
        if (taskId.length() > 36) {
            throw new BizException(ErrorCode.BAD_REQUEST, "taskId 长度不能超过 36");
        }
        String roundId = req.roundId() == null ? "" : req.roundId().trim();
        if (roundId.isEmpty() || roundId.length() > 32) {
            throw new BizException(ErrorCode.BAD_REQUEST, "roundId 必填且长度不能超过 32");
        }
        String triggerMode = req.triggerMode() == null ? "" : req.triggerMode().trim();
        if (!TRIGGER_MODES.contains(triggerMode)) {
            throw new BizException(ErrorCode.BAD_REQUEST,
                    "triggerMode 必须为 SCHEDULED / MANUAL_TRIGGER / MANUAL_UPLOAD");
        }
        String sourceType = req.sourceType() == null ? "" : req.sourceType().trim();
        if (!SOURCE_TYPES.contains(sourceType)) {
            throw new BizException(ErrorCode.BAD_REQUEST, "sourceType 必须为 ACADEMIC_EXCEL / WECHAT_IMAGE");
        }
        validateScope(req.scope());
        String endpoint = "POST:/api/v1/resource/collection-tasks";
        String requestHash = idempotencyStore.canonicalHash(req);
        Optional<CreateTaskResponse> cached = idempotencyStore.findExisting(
                operatorId, endpoint, idempotencyKey, requestHash, CreateTaskResponse.class);
        if (cached.isPresent()) {
            return cached.get();
        }

        Optional<CollectionTaskEntity> existing = taskRepository.findByTaskId(taskId);
        if (existing.isPresent()) {
            CollectionTaskEntity t = existing.get();
            boolean sameScope = Objects.equals(t.getRoundId(), roundId)
                    && Objects.equals(t.getTargetDate(), req.targetDate())
                    && Objects.equals(t.getBuildingId(), req.scope().buildingId())
                    && Objects.equals(t.getPeriodPair(), req.scope().toPeriodPair());
            if (!sameScope) {
                throw new BizException(ErrorCode.CONFLICT, "taskId 已被不同范围任务占用: " + taskId);
            }
            CreateTaskResponse reused = new CreateTaskResponse(t.getTaskId(), t.getStage(),
                    ApiTimeFormat.format(t.getCreatedAt()));
            idempotencyStore.saveRecord(operatorId, endpoint, idempotencyKey, requestHash, reused);
            return reused;
        }

        CollectionScope s = req.scope();
        CollectionTaskEntity entity = new CollectionTaskEntity();
        entity.setTaskId(taskId);
        entity.setRoundId(roundId);
        entity.setTriggerMode(triggerMode);
        entity.setSourceType(sourceType);
        entity.setTargetDate(req.targetDate());
        entity.setTermCode(s.term().trim());
        entity.setAcademicWeek(s.week());
        entity.setWeekday(s.weekday());
        entity.setCampus(s.campus().trim());
        entity.setBuildingId(s.buildingId().trim());
        entity.setVenueCategory(s.venueCategory().trim());
        entity.setPeriodPair(s.toPeriodPair());
        entity.setStage("REGISTERED");
        entity.setUploadIdempotencyKey("IDEM-UP-" + taskId);
        entity.setScheduledAt(req.scheduledAt() != null ? req.scheduledAt().toInstant() : Instant.now());
        taskRepository.save(entity);

        writeAudit("COLLECTION", "TASK_REGISTER", "TASK", entity.getTaskId(), null, entity.getTaskId(),
                operatorId, operatorRole, traceId, Map.of("stage", "REGISTERED", "roundId", entity.getRoundId()));

        CreateTaskResponse resp = new CreateTaskResponse(entity.getTaskId(), entity.getStage(),
                ApiTimeFormat.format(entity.getCreatedAt()));
        idempotencyStore.saveRecord(operatorId, endpoint, idempotencyKey, requestHash, resp);
        return resp;
    }

    @Transactional(rollbackFor = Exception.class)
    public ReportStageResponse reportStage(String taskId, ReportStageRequest req,
                                           String operatorId, String operatorRole, String traceId) {
        String internalKey = "INTERNAL-STG-" + taskId + "-" + (req != null ? req.stage() : "UNKNOWN")
                + "-" + UUID.randomUUID().toString().substring(0, 8);
        return reportStage(taskId, req, internalKey, operatorId, operatorRole, traceId);
    }

    /**
     * A-API-18：上报采集阶段推进、取数失败幂等兜底与续传状态。
     */
    @Transactional(rollbackFor = Exception.class)
    public ReportStageResponse reportStage(String taskId, ReportStageRequest req, String idempotencyKey,
                                           String operatorId, String operatorRole, String traceId) {
        if (req == null || req.stage() == null || req.stage().isBlank()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "stage 不能为空");
        }
        String stage = req.stage().trim();
        if (!STAGES.contains(stage)) {
            throw new BizException(ErrorCode.BAD_REQUEST,
                    "stage 必须为 REGISTERED/FETCHING/FETCH_RETRYING/FETCH_FAILED/"
                            + "UPLOADING/UPLOAD_FAILED/UPLOADED/PARSED");
        }
        if (req.fetchAttemptCount() != null && req.fetchAttemptCount() < 0) {
            throw new BizException(ErrorCode.BAD_REQUEST, "fetchAttemptCount 不能为负数");
        }
        if (req.uploadAttemptCount() != null && req.uploadAttemptCount() < 0) {
            throw new BizException(ErrorCode.BAD_REQUEST, "uploadAttemptCount 不能为负数");
        }
        if (req.expectedRowCount() != null && req.expectedRowCount() < 0) {
            throw new BizException(ErrorCode.BAD_REQUEST, "expectedRowCount 不能为负数");
        }
        String uploadIdempotencyKey = req.uploadIdempotencyKey() == null ? null : req.uploadIdempotencyKey().trim();
        if (uploadIdempotencyKey != null && uploadIdempotencyKey.isEmpty()) {
            uploadIdempotencyKey = null;
        }
        if (uploadIdempotencyKey != null && uploadIdempotencyKey.length() > 64) {
            throw new BizException(ErrorCode.BAD_REQUEST, "uploadIdempotencyKey 长度不能超过 64");
        }
        if (req.errorCode() != null && req.errorCode().length() > 32) {
            throw new BizException(ErrorCode.BAD_REQUEST, "errorCode 长度不能超过 32");
        }
        if (req.errorMessage() != null && req.errorMessage().length() > 512) {
            throw new BizException(ErrorCode.BAD_REQUEST, "errorMessage 长度不能超过 512");
        }
        String endpoint = "PATCH:/api/v1/resource/collection-tasks/" + taskId + "/stage";
        String requestHash = idempotencyStore.canonicalHash(req);
        Optional<ReportStageResponse> cached = idempotencyStore.findExisting(
                operatorId, endpoint, idempotencyKey, requestHash, ReportStageResponse.class);
        if (cached.isPresent()) {
            return cached.get();
        }

        CollectionTaskEntity task = taskRepository.findByTaskId(taskId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "采集任务不存在: " + taskId));

        if (req.fetchAttemptCount() != null) {
            task.setFetchAttemptCount(req.fetchAttemptCount());
        }
        if (req.uploadAttemptCount() != null) {
            task.setUploadAttemptCount(req.uploadAttemptCount());
        }
        if (req.expectedRowCount() != null) {
            task.setExpectedRowCount(req.expectedRowCount());
        }
        if (uploadIdempotencyKey != null) {
            Optional<CollectionTaskEntity> occupied = taskRepository.findByUploadIdempotencyKey(uploadIdempotencyKey);
            if (occupied.isPresent() && !occupied.get().getTaskId().equals(taskId)) {
                throw new BizException(ErrorCode.CONFLICT,
                        "uploadIdempotencyKey 已被其他任务占用: " + uploadIdempotencyKey);
            }
            task.setUploadIdempotencyKey(uploadIdempotencyKey);
        }
        task.setLastErrorCode(req.errorCode());
        task.setLastErrorMsg(req.errorMessage());
        task.setStage(stage);
        task.setUpdatedAt(Instant.now());

        if ("FETCH_FAILED".equals(stage)) {
            task.setFetchFinishedAt(Instant.now());
            handleFetchFailureFallbackIdempotently(task, traceId);
        } else if ("UPLOADING".equals(stage) && task.getFetchFinishedAt() == null) {
            task.setFetchFinishedAt(Instant.now());
        } else if ("UPLOAD_FAILED".equals(stage)) {
            // BR-A-020：仅记录上传异常并告警，绝不修改 notice_scope_state 或切历史；healthType 严格使用契约枚举 FETCH_FAILED
            enqueueHealthNotice(task, "FETCH_FAILED", "UPLOAD_FAILED", traceId);
        } else if ("UPLOADED".equals(stage) || "PARSED".equals(stage)) {
            task.setUploadFinishedAt(Instant.now());
        }

        taskRepository.save(task);
        writeAudit("COLLECTION", "TASK_STAGE_" + stage, "TASK", task.getTaskId(), null, task.getTaskId(),
                operatorId, operatorRole, traceId,
                Map.of("stage", task.getStage(), "fallbackStrategy", task.getFallbackStrategy()));

        ReportStageResponse resp = new ReportStageResponse(
                task.getTaskId(),
                task.getStage(),
                task.getFallbackStrategy(),
                task.isFallbackHandled()
        );
        idempotencyStore.saveRecord(operatorId, endpoint, idempotencyKey, requestHash, resp);
        return resp;
    }

    /** A-API-17 ScopeObject 字段校验（范围、枚举与长度对齐契约/数据库约束）。 */
    private void validateScope(CollectionScope scope) {
        if (scope == null) {
            throw new BizException(ErrorCode.BAD_REQUEST, "scope 不能为空");
        }
        if (scope.term() == null || scope.term().isBlank() || scope.term().trim().length() > 32) {
            throw new BizException(ErrorCode.BAD_REQUEST, "scope.term 必填且长度不能超过 32");
        }
        if (scope.campus() == null || scope.campus().isBlank() || scope.campus().trim().length() > 32) {
            throw new BizException(ErrorCode.BAD_REQUEST, "scope.campus 必填且长度不能超过 32");
        }
        if (scope.week() < 1 || scope.week() > 255) {
            throw new BizException(ErrorCode.BAD_REQUEST, "scope.week 必须在 1..255 之间");
        }
        if (scope.weekday() < 1 || scope.weekday() > 7) {
            throw new BizException(ErrorCode.BAD_REQUEST, "scope.weekday 必须在 1..7 之间");
        }
        if (scope.buildingId() == null || scope.buildingId().isBlank() || scope.buildingId().trim().length() > 16) {
            throw new BizException(ErrorCode.BAD_REQUEST, "scope.buildingId 必填且长度不能超过 16");
        }
        if (scope.venueCategory() == null || scope.venueCategory().isBlank()
                || scope.venueCategory().trim().length() > 32) {
            throw new BizException(ErrorCode.BAD_REQUEST, "scope.venueCategory 必填且长度不能超过 32");
        }
        scope.toPeriodPair();
    }

    private void handleFetchFailureFallbackIdempotently(CollectionTaskEntity task, String traceId) {
        if (task.isFallbackHandled()) {
            return;
        }
        Instant now = Instant.now();
        NoticeScopeStateEntity scopeState = scopeStateRepository
                .findByCampusAndBuildingIdAndVenueCategoryAndTargetDateAndPeriodPair(
                        task.getCampus(), task.getBuildingId(), task.getVenueCategory(),
                        task.getTargetDate(), task.getPeriodPair())
                .orElseGet(() -> {
                    NoticeScopeStateEntity s = new NoticeScopeStateEntity();
                    s.setCampus(task.getCampus());
                    s.setBuildingId(task.getBuildingId());
                    s.setVenueCategory(task.getVenueCategory());
                    s.setTargetDate(task.getTargetDate());
                    s.setPeriodPair(task.getPeriodPair());
                    return s;
                });

        // BR-A-017：若该范围已有比当前任务更晚的有效已发布结果，晚到的旧失败不得撤销新版
        boolean hasNewerValidPublished = scopeState.getActiveNoticeId() != null
                && scopeState.getActiveCapturedAt() != null
                && scopeState.getActiveCapturedAt().isAfter(task.getScheduledAt())
                && scopeState.getActiveValidTo() != null
                && scopeState.getActiveValidTo().isAfter(now);

        if (hasNewerValidPublished) {
            task.setFallbackHandled(true);
            task.setFallbackStrategy("REUSED_HISTORY");
            enqueueHealthNotice(task, "FETCH_FAILED", "STALE_FETCH_IGNORED", traceId);
            return;
        }

        // BR-A-005 / BR-A-014：有同范围仍在有效期内的已发布历史（含 0 间）则复用；无历史则立即标 SOURCE_UNAVAILABLE
        boolean hasValidHistory = scopeState.getActiveNoticeId() != null
                && scopeState.getActiveValidTo() != null
                && scopeState.getActiveValidTo().isAfter(now);

        if (hasValidHistory) {
            scopeState.setSourceStatus("HISTORY_REUSED");
            task.setFallbackStrategy("REUSED_HISTORY");
        } else {
            scopeState.setSourceStatus("SOURCE_UNAVAILABLE");
            task.setFallbackStrategy("SOURCE_UNAVAILABLE");
        }
        scopeState.setLastFailedTaskId(task.getTaskId());
        scopeState.setLastFailedAt(now);
        scopeState.setUpdatedAt(now);
        scopeStateRepository.save(scopeState);

        task.setFallbackHandled(true);
        enqueueHealthNotice(task, "FETCH_FAILED", task.getFallbackStrategy(), traceId);
    }

    private void enqueueHealthNotice(CollectionTaskEntity task, String healthType, String scopeReason, String traceId) {
        eventPublisher.publishHealthNotice(
                healthType, task.getCampus(), task.getBuildingId(), task.getVenueCategory(),
                task.getTargetDate(), task.getPeriodPair(), scopeReason,
                task.getTaskId(), null, Instant.now(), null, traceId);
    }

    public Page<CollectionTaskEntity> listTasks(String roundId, LocalDate date, String stage, int page, int pageSize) {
        int safePage = Math.max(page, MIN_PAGE) - 1;
        int safeSize = Math.min(Math.max(pageSize, MIN_PAGE_SIZE), MAX_PAGE_SIZE);
        PageRequest pageable = PageRequest.of(safePage, safeSize);
        if (roundId != null && !roundId.isBlank()) {
            return taskRepository.findByRoundId(roundId, pageable);
        }
        if (date != null) {
            return taskRepository.findByTargetDate(date, pageable);
        }
        if (stage != null && !stage.isBlank()) {
            return taskRepository.findByStage(stage, pageable);
        }
        return taskRepository.findAll(pageable);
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
            throw new IllegalStateException("写入审计日志失败", e);
        }
    }
}
