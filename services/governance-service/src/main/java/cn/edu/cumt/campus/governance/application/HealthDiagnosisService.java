package cn.edu.cumt.campus.governance.application;

import cn.edu.cumt.campus.governance.domain.ApiException;
import cn.edu.cumt.campus.governance.domain.ErrorCode;
import cn.edu.cumt.campus.governance.domain.HealthEvent;
import cn.edu.cumt.campus.governance.domain.GovernanceConstants;
import cn.edu.cumt.campus.governance.domain.HealthEventDetailView;
import cn.edu.cumt.campus.governance.domain.HealthEventPage;
import cn.edu.cumt.campus.governance.domain.HealthEventStatus;
import cn.edu.cumt.campus.governance.domain.HealthRulePolicy;
import cn.edu.cumt.campus.governance.domain.HealthSignal;
import cn.edu.cumt.campus.governance.domain.StudentPrincipal;
import cn.edu.cumt.campus.governance.domain.port.HealthEventRepository;
import cn.edu.cumt.campus.governance.domain.port.StudentAuthenticator;
import cn.edu.cumt.campus.governance.infrastructure.config.GovernanceProperties;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;

import static cn.edu.cumt.campus.governance.domain.GovernanceConstants.DEFAULT_PAGE;
import static cn.edu.cumt.campus.governance.domain.GovernanceConstants.DEFAULT_PAGE_SIZE;
import static cn.edu.cumt.campus.governance.domain.GovernanceConstants.MAX_HEALTH_TYPE_LENGTH;
import static cn.edu.cumt.campus.governance.domain.GovernanceConstants.MAX_IDENTIFIER_LENGTH;
import static cn.edu.cumt.campus.governance.domain.GovernanceConstants.MAX_PAGE_SIZE;
import static cn.edu.cumt.campus.governance.domain.GovernanceConstants.MAX_SCOPE_KEY_LENGTH;
import static cn.edu.cumt.campus.governance.domain.GovernanceConstants.MAX_SEVERITY_LENGTH;
import static cn.edu.cumt.campus.governance.domain.GovernanceConstants.MAX_TRACE_ID_LENGTH;

/**
 * 健康事件采集、去重合并、恢复与查询用例。
 */
@Service
public class HealthDiagnosisService {

    private static final Logger log = LoggerFactory.getLogger(HealthDiagnosisService.class);
    private static final Set<String> SOURCE_MODULES = Set.of("A", "B", "E");
    private static final Set<String> STATUSES = Set.of(
            HealthEventStatus.OPEN.name(), HealthEventStatus.RECOVERED.name());

    private final StudentAuthenticator authenticator;
    private final HealthEventRepository repository;
    private final TransactionTemplate transactionTemplate;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final HealthRulePolicy rulePolicy;
    private final Executor diagnosisExecutor;

    /**
     * 创建 {@link HealthDiagnosisService} 实例并注入所需依赖。
     *
     * @param authenticator 入参 {@code authenticator}
     * @param repository 入参 {@code repository}
     * @param transactionTemplate 入参 {@code transactionTemplate}
     * @param objectMapper 入参 {@code objectMapper}
     * @param clock 入参 {@code clock}
     * @param properties 入参 {@code properties}
     * @param diagnosisExecutor 入参 {@code diagnosisExecutor}
     */
    public HealthDiagnosisService(
            StudentAuthenticator authenticator,
            HealthEventRepository repository,
            TransactionTemplate transactionTemplate,
            ObjectMapper objectMapper,
            Clock clock,
            GovernanceProperties properties,
            @Qualifier("diagnosisExecutor") Executor diagnosisExecutor
    ) {
        this.authenticator = authenticator;
        this.repository = repository;
        this.transactionTemplate = transactionTemplate;
        this.objectMapper = objectMapper;
        this.clock = clock;
        this.rulePolicy = new HealthRulePolicy(
                properties.getHealth().getStaleThresholdSeconds(),
                properties.getHealth().getStaleThresholds());
        this.diagnosisExecutor = diagnosisExecutor;
    }

    /**
     * 返回当前健康超时停更判定策略。
     *
     * @return 处理结果或查询结果
     */
    public HealthRulePolicy rulePolicy() {
        return rulePolicy;
    }

    /**
     * 在线程池中校验并落库健康信号，避免阻塞调用线程。
     *
     * @param signal 健康异常/恢复信号
     * @return 处理结果或查询结果
     * @throws ApiException 业务校验、鉴权或状态冲突失败时抛出
     */
    public Optional<HealthEvent> recordSignal(HealthSignal signal) {
        validateSignal(signal);
        try {
            return CompletableFuture.supplyAsync(() -> {
                Instant detectedAt = clock.instant().truncatedTo(ChronoUnit.MILLIS);
                return transactionTemplate.execute(status -> ingest(signal, detectedAt));
            }, diagnosisExecutor).get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ApiException(ErrorCode.INTERNAL_ERROR);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof ApiException apiException) {
                throw apiException;
            }
            if (cause instanceof RuntimeException runtimeException) {
                throw runtimeException;
            }
            throw new ApiException(ErrorCode.INTERNAL_ERROR);
        }
    }

    /**
     * 校验并落库健康信号（调用方已处于事务中）。
     *
     * @param signal 健康异常/恢复信号
     * @return 处理结果或查询结果
     */
    public Optional<HealthEvent> recordSignalInTransaction(HealthSignal signal) {
        validateSignal(signal);
        Instant detectedAt = clock.instant().truncatedTo(ChronoUnit.MILLIS);
        return transactionTemplate.execute(status -> ingest(signal, detectedAt));
    }

    /**
     * 分页查询健康事件列表。
     *
     * @param authorization Authorization 请求头（Bearer 令牌）
     * @param page 页码（从 1 开始，默认 1）
     * @param pageSize 每页条数（默认 20，最大 100）
     * @param roomId 教室标识
     * @param status 状态过滤条件
     * @param traceId X-Trace-Id 链路追踪标识
     * @return 处理结果或查询结果
     * @throws ApiException 业务校验、鉴权或状态冲突失败时抛出
     */
    public HealthEventPage listEvents(
            String authorization,
            Integer page,
            Integer pageSize,
            String roomId,
            String status,
            String traceId
    ) {
        requireAdmin(authorization);
        return queryEvents(page, pageSize, roomId, status, traceId,
                "health_event_list", "/api/v1/governance/health-events");
    }

    /**
     * Agent 只读健康事件列表工具（E-API-24）：仅 SERVICE_C 与 GOVERNANCE_ADMIN 可调用。
     *
     * @param authorization Authorization 请求头（Bearer 令牌）
     * @param page 页码（从 1 开始，默认 1）
     * @param pageSize 每页条数（默认 20，最大 100）
     * @param roomId 教室标识过滤条件
     * @param status 状态过滤条件
     * @param traceId X-Trace-Id 链路追踪标识
     * @return 健康事件分页结果
     * @throws ApiException 业务校验、鉴权或状态冲突失败时抛出
     */
    public HealthEventPage listEventsForAgent(
            String authorization,
            Integer page,
            Integer pageSize,
            String roomId,
            String status,
            String traceId
    ) {
        requireAgentToolAccess(authorization);
        return queryEvents(page, pageSize, roomId, status, traceId,
                "agent_health_event_list", "/api/v1/governance/agent-tools/health-events");
    }

    private HealthEventPage queryEvents(
            Integer page,
            Integer pageSize,
            String roomId,
            String status,
            String traceId,
            String event,
            String route
    ) {
        int normalizedPage = page == null ? DEFAULT_PAGE : page;
        int normalizedPageSize = pageSize == null ? DEFAULT_PAGE_SIZE : pageSize;
        if (normalizedPage < 1 || normalizedPageSize < 1 || normalizedPageSize > MAX_PAGE_SIZE) {
            throw new ApiException(ErrorCode.BAD_REQUEST);
        }
        if (status != null && !STATUSES.contains(status)) {
            throw new ApiException(ErrorCode.BAD_REQUEST);
        }
        String roomFilter = roomId == null || roomId.isBlank()
                ? null : requireText(roomId, MAX_IDENTIFIER_LENGTH);
        HealthEventPage result = repository.search(roomFilter, status, normalizedPage, normalizedPageSize);
        log.info("event={} route={} traceId={} status=200 code=0 outcome=SUCCESS", event, route, traceId);
        return result;
    }

    /**
     * 查询健康事件详情与日志轨迹。
     *
     * @param authorization Authorization 请求头（Bearer 令牌）
     * @param eventId 健康事件标识
     * @param traceId X-Trace-Id 链路追踪标识
     * @return 处理结果或查询结果
     */
    public HealthEventDetailView getEvent(String authorization, String eventId, String traceId) {
        requireAdmin(authorization);
        return getEventInternal(eventId);
    }

    /**
     * Agent 只读健康事件详情工具（E-API-25）：仅 SERVICE_C 与 GOVERNANCE_ADMIN 可调用。
     *
     * @param authorization Authorization 请求头（Bearer 令牌）
     * @param eventId 健康事件标识
     * @param traceId X-Trace-Id 链路追踪标识
     * @return 健康事件详情
     * @throws ApiException 业务校验、鉴权或状态冲突失败时抛出
     */
    public HealthEventDetailView getEventForAgent(String authorization, String eventId, String traceId) {
        requireAgentToolAccess(authorization);
        return getEventInternal(eventId);
    }

    private HealthEventDetailView getEventInternal(String eventId) {
        requireText(eventId, MAX_IDENTIFIER_LENGTH);
        HealthEvent event = repository.findById(eventId)
                .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
        return new HealthEventDetailView(
                event.eventId(), event.healthType(), event.status(), repository.findLogs(eventId));
    }

    private Optional<HealthEvent> ingest(HealthSignal signal, Instant detectedAt) {
        String source = signal.sourceModule();
        String healthType = signal.healthType();
        String scopeKey = signal.scopeKey();
        String traceId = normalizeTrace(signal.traceId());
        boolean recovery = signal.recoveredAt() != null
                || HealthEventStatus.RECOVERED.name().equals(healthType);
        if (recovery) {
            HealthEvent target;
            if (HealthEventStatus.RECOVERED.name().equals(healthType)) {
                List<HealthEvent> actives = repository.findActiveByScope(source, scopeKey);
                if (actives.isEmpty()) {
                    return Optional.empty();
                }
                target = actives.get(0);
            } else {
                Optional<HealthEvent> active = repository.findActive(source, healthType, scopeKey);
                if (active.isEmpty()) {
                    return Optional.empty();
                }
                target = active.get();
            }
            Instant recoveredAt = signal.recoveredAt() != null ? signal.recoveredAt() : signal.occurredAt();
            if (recoveredAt.isBefore(target.occurredAt())) {
                recoveredAt = target.occurredAt();
            }
            HealthEvent updated = target.recovered(recoveredAt, signal.lastValidAt());
            if (!repository.updateEvent(updated)) {
                throw new ApiException(ErrorCode.CONFLICT);
            }
            repository.insertLog(target.eventId(), "RECOVER", source,
                    evidenceJson(signal, traceId, null), HealthEventStatus.OPEN.name(),
                    HealthEventStatus.RECOVERED.name(), detectedAt, traceId);
            return Optional.of(updated);
        }

        Optional<HealthEvent> active = repository.findActive(source, healthType, scopeKey);
        if (active.isPresent()) {
            HealthEvent existing = active.get();
            Instant lastValid = signal.lastValidAt() != null ? signal.lastValidAt() : signal.occurredAt();
            HealthEvent merged = existing.merged(
                    signal.scopeJson(), signal.roomId(), normalizedSeverity(signal.severity()),
                    lastValid, detectedAt);
            if (!repository.updateEvent(merged)) {
                throw new ApiException(ErrorCode.CONFLICT);
            }
            repository.insertLog(existing.eventId(), "DEDUP_MERGE", source,
                    evidenceJson(signal, traceId, "merged"), HealthEventStatus.OPEN.name(),
                    HealthEventStatus.OPEN.name(), detectedAt, traceId);
            return Optional.of(merged);
        }

        String eventId = UUID.randomUUID().toString();
        Instant lastValid = signal.lastValidAt() != null ? signal.lastValidAt() : signal.occurredAt();
        HealthEvent created = new HealthEvent(
                eventId,
                source,
                healthType,
                scopeKey,
                signal.scopeJson(),
                normalizedRoomId(signal.roomId()),
                normalizedSeverity(signal.severity()),
                HealthEventStatus.OPEN.name(),
                signal.occurredAt(),
                detectedAt,
                lastValid,
                null,
                traceId,
                1);
        repository.insertEvent(created);
        repository.insertLog(eventId, "DETECT", source,
                evidenceJson(signal, traceId, null), null, HealthEventStatus.OPEN.name(),
                detectedAt, traceId);
        return Optional.of(created);
    }

    private void validateSignal(HealthSignal signal) {
        if (signal == null) {
            throw new ApiException(ErrorCode.BAD_REQUEST);
        }
        if (signal.sourceModule() == null || !SOURCE_MODULES.contains(signal.sourceModule())) {
            throw new ApiException(ErrorCode.BAD_REQUEST);
        }
        requireText(signal.healthType(), MAX_HEALTH_TYPE_LENGTH);
        requireText(signal.scopeKey(), MAX_SCOPE_KEY_LENGTH);
        String scopeJson = requireText(signal.scopeJson(), Integer.MAX_VALUE);
        try {
            JsonNode scope = objectMapper.readTree(scopeJson);
            if (scope == null || !scope.isObject()) {
                throw new ApiException(ErrorCode.BAD_REQUEST);
            }
        } catch (ApiException e) {
            throw e;
        } catch (JsonProcessingException e) {
            throw new ApiException(ErrorCode.BAD_REQUEST);
        }
        if (signal.roomId() != null && !signal.roomId().isBlank()) {
            requireText(signal.roomId(), MAX_IDENTIFIER_LENGTH);
        }
        if (signal.severity() != null && !signal.severity().isBlank()) {
            requireText(signal.severity(), MAX_SEVERITY_LENGTH);
        }
        if (signal.occurredAt() == null) {
            throw new ApiException(ErrorCode.BAD_REQUEST);
        }
        if (signal.recoveredAt() != null && signal.recoveredAt().isBefore(signal.occurredAt())) {
            throw new ApiException(ErrorCode.BAD_REQUEST);
        }
        if (signal.traceId() != null && !signal.traceId().isBlank()
                && signal.traceId().length() > MAX_TRACE_ID_LENGTH) {
            throw new ApiException(ErrorCode.BAD_REQUEST);
        }
    }

    private String evidenceJson(HealthSignal signal, String traceId, String note) {
        Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put("sourceModule", signal.sourceModule());
        evidence.put("healthType", signal.healthType());
        evidence.put("scopeKey", signal.scopeKey());
        evidence.put("scope", parseScope(signal.scopeJson()));
        evidence.put("roomId", normalizedRoomId(signal.roomId()));
        evidence.put("severity", normalizedSeverity(signal.severity()));
        evidence.put("occurredAt", DateTimeFormatter.ISO_INSTANT.format(signal.occurredAt()));
        if (signal.lastValidAt() != null) {
            evidence.put("lastValidAt", DateTimeFormatter.ISO_INSTANT.format(signal.lastValidAt()));
        }
        if (signal.recoveredAt() != null) {
            evidence.put("recoveredAt", DateTimeFormatter.ISO_INSTANT.format(signal.recoveredAt()));
        }
        evidence.put("traceId", traceId);
        if (note != null) {
            evidence.put("note", note);
        }
        try {
            return objectMapper.writeValueAsString(evidence);
        } catch (JsonProcessingException e) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR);
        }
    }

    private JsonNode parseScope(String scopeJson) {
        try {
            return objectMapper.readTree(scopeJson);
        } catch (JsonProcessingException e) {
            throw new ApiException(ErrorCode.BAD_REQUEST);
        }
    }

    private StudentPrincipal requireAdmin(String authorization) {
        StudentPrincipal principal = authenticator.authenticate(authorization);
        if (!GovernanceConstants.ROLE_GOVERNANCE_ADMIN.equals(principal.role())) {
            throw new ApiException(ErrorCode.FORBIDDEN);
        }
        return principal;
    }

    private StudentPrincipal requireAgentToolAccess(String authorization) {
        StudentPrincipal principal = authenticator.authenticate(authorization);
        String role = principal.role();
        if (!GovernanceConstants.ROLE_GOVERNANCE_ADMIN.equals(role)
                && !GovernanceConstants.ROLE_SERVICE_C.equals(role)) {
            throw new ApiException(ErrorCode.FORBIDDEN);
        }
        return principal;
    }

    private String normalizeTrace(String traceId) {
        if (traceId == null || traceId.isBlank()) {
            return UUID.randomUUID().toString();
        }
        return traceId;
    }

    private String normalizedRoomId(String roomId) {
        return roomId == null || roomId.isBlank() ? null : roomId;
    }

    private String normalizedSeverity(String severity) {
        return severity == null || severity.isBlank()
                ? GovernanceConstants.DEFAULT_SEVERITY : severity;
    }

    private String requireText(String value, int maxLength) {
        if (value == null || value.isBlank() || value.length() > maxLength) {
            throw new ApiException(ErrorCode.BAD_REQUEST);
        }
        return value;
    }
}
