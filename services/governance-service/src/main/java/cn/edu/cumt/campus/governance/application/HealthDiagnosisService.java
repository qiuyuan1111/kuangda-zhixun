package cn.edu.cumt.campus.governance.application;

import cn.edu.cumt.campus.governance.domain.ApiException;
import cn.edu.cumt.campus.governance.domain.ErrorCode;
import cn.edu.cumt.campus.governance.domain.HealthEvent;
import cn.edu.cumt.campus.governance.domain.HealthEventDetailView;
import cn.edu.cumt.campus.governance.domain.HealthEventLogItem;
import cn.edu.cumt.campus.governance.domain.HealthEventPage;
import cn.edu.cumt.campus.governance.domain.HealthRulePolicy;
import cn.edu.cumt.campus.governance.domain.HealthSignal;
import cn.edu.cumt.campus.governance.domain.StudentPrincipal;
import cn.edu.cumt.campus.governance.domain.port.HealthEventRepository;
import cn.edu.cumt.campus.governance.domain.port.StudentAuthenticator;
import cn.edu.cumt.campus.governance.infrastructure.config.GovernanceProperties;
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

@Service
public class HealthDiagnosisService {

    private static final Logger log = LoggerFactory.getLogger(HealthDiagnosisService.class);
    private static final String ADMIN_ROLE = "GOVERNANCE_ADMIN";
    private static final Set<String> SOURCE_MODULES = Set.of("A", "B", "E");
    private static final Set<String> STATUSES = Set.of("OPEN", "RECOVERED");
    private static final int MAX_PAGE_SIZE = 100;

    private final StudentAuthenticator authenticator;
    private final HealthEventRepository repository;
    private final TransactionTemplate transactionTemplate;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final HealthRulePolicy rulePolicy;
    private final Executor diagnosisExecutor;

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

    public HealthRulePolicy rulePolicy() {
        return rulePolicy;
    }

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

    public Optional<HealthEvent> recordSignalInTransaction(HealthSignal signal) {
        validateSignal(signal);
        Instant detectedAt = clock.instant().truncatedTo(ChronoUnit.MILLIS);
        return transactionTemplate.execute(status -> ingest(signal, detectedAt));
    }

    public HealthEventPage listEvents(
            String authorization,
            Integer page,
            Integer pageSize,
            String roomId,
            String status,
            String traceId
    ) {
        requireAdmin(authorization);
        int normalizedPage = page == null ? 1 : page;
        int normalizedPageSize = pageSize == null ? 20 : pageSize;
        if (normalizedPage < 1 || normalizedPageSize < 1 || normalizedPageSize > MAX_PAGE_SIZE) {
            throw new ApiException(ErrorCode.BAD_REQUEST);
        }
        if (status != null && !STATUSES.contains(status)) {
            throw new ApiException(ErrorCode.BAD_REQUEST);
        }
        String roomFilter = roomId == null || roomId.isBlank() ? null : requireText(roomId, 64);
        HealthEventPage result = repository.search(roomFilter, status, normalizedPage, normalizedPageSize);
        log.info("event=health_event_list route=/api/v1/governance/health-events traceId={} status=200 code=0 outcome=SUCCESS",
                traceId);
        return result;
    }

    public HealthEventDetailView getEvent(String authorization, String eventId, String traceId) {
        requireAdmin(authorization);
        requireText(eventId, 64);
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
        boolean recovery = signal.recoveredAt() != null || "RECOVERED".equals(healthType);
        if (recovery) {
            HealthEvent target;
            if ("RECOVERED".equals(healthType)) {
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
                    evidenceJson(signal, traceId, null), "OPEN", "RECOVERED", detectedAt, traceId);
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
                    evidenceJson(signal, traceId, "merged"), "OPEN", "OPEN", detectedAt, traceId);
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
                "OPEN",
                signal.occurredAt(),
                detectedAt,
                lastValid,
                null,
                traceId,
                1);
        repository.insertEvent(created);
        repository.insertLog(eventId, "DETECT", source,
                evidenceJson(signal, traceId, null), null, "OPEN", detectedAt, traceId);
        return Optional.of(created);
    }

    private void validateSignal(HealthSignal signal) {
        if (signal == null) {
            throw new ApiException(ErrorCode.BAD_REQUEST);
        }
        if (signal.sourceModule() == null || !SOURCE_MODULES.contains(signal.sourceModule())) {
            throw new ApiException(ErrorCode.BAD_REQUEST);
        }
        requireText(signal.healthType(), 32);
        requireText(signal.scopeKey(), 255);
        String scopeJson = requireText(signal.scopeJson(), Integer.MAX_VALUE);
        try {
            JsonNode scope = objectMapper.readTree(scopeJson);
            if (scope == null || !scope.isObject()) {
                throw new ApiException(ErrorCode.BAD_REQUEST);
            }
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            throw new ApiException(ErrorCode.BAD_REQUEST);
        }
        if (signal.roomId() != null && !signal.roomId().isBlank()) {
            requireText(signal.roomId(), 64);
        }
        if (signal.severity() != null && !signal.severity().isBlank()) {
            requireText(signal.severity(), 16);
        }
        if (signal.occurredAt() == null) {
            throw new ApiException(ErrorCode.BAD_REQUEST);
        }
        if (signal.recoveredAt() != null && signal.recoveredAt().isBefore(signal.occurredAt())) {
            throw new ApiException(ErrorCode.BAD_REQUEST);
        }
        if (signal.traceId() != null && !signal.traceId().isBlank() && signal.traceId().length() > 36) {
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
        } catch (Exception e) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR);
        }
    }

    private JsonNode parseScope(String scopeJson) {
        try {
            return objectMapper.readTree(scopeJson);
        } catch (Exception e) {
            throw new ApiException(ErrorCode.BAD_REQUEST);
        }
    }

    private StudentPrincipal requireAdmin(String authorization) {
        StudentPrincipal principal = authenticator.authenticate(authorization);
        if (!ADMIN_ROLE.equals(principal.role())) {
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
        return severity == null || severity.isBlank() ? "ERROR" : severity;
    }

    private String requireText(String value, int maxLength) {
        if (value == null || value.isBlank() || value.length() > maxLength) {
            throw new ApiException(ErrorCode.BAD_REQUEST);
        }
        return value;
    }
}
