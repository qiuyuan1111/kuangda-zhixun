package cn.edu.cumt.campus.resource.application;

import cn.edu.cumt.campus.resource.domain.model.CollectionScope;
import cn.edu.cumt.campus.resource.infrastructure.security.AuthContext;
import cn.edu.cumt.campus.resource.domain.exception.BizException;
import cn.edu.cumt.campus.resource.domain.exception.ErrorCode;
import cn.edu.cumt.campus.resource.domain.port.EventPublisher;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.*;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.*;

/**
 * 采集任务台账与双阶段状态推进服务（对齐 A-API-17 / A-API-18 / A-API-19 与 BR-A-014/017/020）。
 */
@Service
public class CollectionTaskUseCase {

    public static final ZoneId CAMPUS_ZONE = ZoneId.of("Asia/Shanghai");

    private final CollectionTaskRepository taskRepository;
    private final NoticeScopeStateRepository scopeStateRepository;
    private final EventPublisher eventPublisher;
    private final ResourceAuditLogRepository auditLogRepository;
    private final ObjectMapper objectMapper;

    public CollectionTaskUseCase(CollectionTaskRepository taskRepository,
                                 NoticeScopeStateRepository scopeStateRepository,
                                 EventPublisher eventPublisher,
                                 ResourceAuditLogRepository auditLogRepository,
                                 ObjectMapper objectMapper) {
        this.taskRepository = taskRepository;
        this.scopeStateRepository = scopeStateRepository;
        this.eventPublisher = eventPublisher;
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

    @Transactional
    public CreateTaskResponse registerTask(CreateTaskRequest req, String operatorId, String operatorRole, String traceId) {
        if (req.taskId() == null || req.taskId().isBlank() || req.scope() == null || req.targetDate() == null) {
            throw new BizException(ErrorCode.BAD_REQUEST, "缺少必需的采集任务参数");
        }
        Optional<CollectionTaskEntity> existing = taskRepository.findByTaskId(req.taskId());
        if (existing.isPresent()) {
            CollectionTaskEntity t = existing.get();
            return new CreateTaskResponse(t.getTaskId(), t.getStage(),
                    t.getCreatedAt().atZone(CAMPUS_ZONE).toOffsetDateTime().toString());
        }

        CollectionScope s = req.scope();
        CollectionTaskEntity entity = new CollectionTaskEntity();
        entity.setTaskId(req.taskId());
        entity.setRoundId(req.roundId());
        entity.setTriggerMode(req.triggerMode());
        entity.setSourceType(req.sourceType());
        entity.setTargetDate(req.targetDate());
        entity.setTermCode(s.term());
        entity.setAcademicWeek(s.week());
        entity.setWeekday(s.weekday());
        entity.setCampus(s.campus());
        entity.setBuildingId(s.buildingId());
        entity.setVenueCategory(s.venueCategory());
        entity.setPeriodPair(s.toPeriodPair());
        entity.setStage("REGISTERED");
        entity.setUploadIdempotencyKey("IDEM-UP-" + req.taskId());
        entity.setScheduledAt(req.scheduledAt() != null ? req.scheduledAt().toInstant() : Instant.now());
        taskRepository.save(entity);

        writeAudit("COLLECTION", "TASK_REGISTER", "TASK", entity.getTaskId(), null, entity.getTaskId(),
                operatorId, operatorRole, traceId, Map.of("stage", "REGISTERED", "roundId", entity.getRoundId()));

        return new CreateTaskResponse(entity.getTaskId(), entity.getStage(),
                entity.getCreatedAt().atZone(CAMPUS_ZONE).toOffsetDateTime().toString());
    }

    /**
     * A-API-18：上报采集阶段推进、取数失败幂等兜底与续传状态。
     * - FETCH_FAILED：仅在取数复查仍失败时按 taskId 幂等触发历史复用或 SOURCE_UNAVAILABLE，并写 outbox health.notice；
     *   晚到的旧失败不得撤销已由更新轮次生效的新结果（BR-A-017 / TC-A-018）。
     * - UPLOAD_FAILED：绝不触发教务复查、历史切换或来源失败（BR-A-020 / TC-A-024）。
     */
    @Transactional
    public ReportStageResponse reportStage(String taskId, ReportStageRequest req,
                                           String operatorId, String operatorRole, String traceId) {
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
        if (req.uploadIdempotencyKey() != null && !req.uploadIdempotencyKey().isBlank()) {
            task.setUploadIdempotencyKey(req.uploadIdempotencyKey());
        }
        task.setLastErrorCode(req.errorCode());
        task.setLastErrorMsg(req.errorMessage());
        task.setStage(req.stage());
        task.setUpdatedAt(Instant.now());

        if ("FETCH_FAILED".equals(req.stage())) {
            task.setFetchFinishedAt(Instant.now());
            handleFetchFailureFallbackIdempotently(task, traceId);
        } else if ("UPLOADING".equals(req.stage()) && task.getFetchFinishedAt() == null) {
            task.setFetchFinishedAt(Instant.now());
        } else if ("UPLOAD_FAILED".equals(req.stage())) {
            // BR-A-020：仅记录上传异常并告警，绝不修改 notice_scope_state 或切历史
            enqueueHealthNotice(task, "UPLOAD_FAILED", "WARNING", traceId);
        } else if ("UPLOADED".equals(req.stage()) || "PARSED".equals(req.stage())) {
            task.setUploadFinishedAt(Instant.now());
        }

        taskRepository.save(task);
        writeAudit("COLLECTION", "TASK_STAGE_" + req.stage(), "TASK", task.getTaskId(), null, task.getTaskId(),
                operatorId, operatorRole, traceId,
                Map.of("stage", task.getStage(), "fallbackStrategy", task.getFallbackStrategy()));

        return new ReportStageResponse(
                task.getTaskId(),
                task.getStage(),
                task.getFallbackStrategy(),
                task.isFallbackHandled()
        );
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
            enqueueHealthNotice(task, "FETCH_FAILED_IGNORED_STALE", "WARNING", traceId);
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
        enqueueHealthNotice(task, "FETCH_FAILED", hasValidHistory ? "WARNING" : "CRITICAL", traceId);
    }

    private void enqueueHealthNotice(CollectionTaskEntity task, String alertType, String severity, String traceId) {
        String scopeReason = "SOURCE_UNAVAILABLE".equals(task.getFallbackStrategy())
                ? "SOURCE_UNAVAILABLE" : task.getFallbackStrategy();
        eventPublisher.publishHealthNotice(
                alertType, task.getCampus(), task.getBuildingId(), task.getVenueCategory(),
                task.getTargetDate(), task.getPeriodPair(), scopeReason,
                task.getTaskId(), null, Instant.now(), null, traceId);
    }

    public Page<CollectionTaskEntity> listTasks(String roundId, LocalDate date, String stage, int page, int pageSize) {
        int safePage = Math.max(page, 1) - 1;
        int safeSize = Math.min(Math.max(pageSize, 1), 100);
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
        } catch (Exception ignored) {
        }
    }
}
