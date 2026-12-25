package cn.edu.cumt.campus.governance.application;

import cn.edu.cumt.campus.governance.domain.ApiException;
import cn.edu.cumt.campus.governance.domain.ErrorCode;
import cn.edu.cumt.campus.governance.domain.GeneratedReport;
import cn.edu.cumt.campus.governance.domain.ReportDownload;
import cn.edu.cumt.campus.governance.domain.ReportIdempotency;
import cn.edu.cumt.campus.governance.domain.ReportScope;
import cn.edu.cumt.campus.governance.domain.ReportTask;
import cn.edu.cumt.campus.governance.domain.ReportView;
import cn.edu.cumt.campus.governance.domain.StudentPrincipal;
import cn.edu.cumt.campus.governance.domain.port.ReportRepository;
import cn.edu.cumt.campus.governance.domain.port.StudentAuthenticator;
import cn.edu.cumt.campus.governance.infrastructure.config.GovernanceProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Service
public class ReportService {

    private static final Logger log = LoggerFactory.getLogger(ReportService.class);
    private static final String ADMIN_ROLE = "GOVERNANCE_ADMIN";
    private static final String OPERATION = "POST:reports";
    private static final Pattern DATE_PATTERN = Pattern.compile("\\d{4}-\\d{2}-\\d{2}");
    private static final Pattern ROOM_PATTERN = Pattern.compile("(?:roomId=\\s*|教室\\s*[:：]?\\s*)([A-Za-z0-9_-]+)");

    private final StudentAuthenticator authenticator;
    private final ReportRepository repository;
    private final TransactionTemplate transactionTemplate;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final ReportGenerator generator;
    private final ReportTaskWorker worker;
    private final ReportDownloadUrlSigner downloadUrlSigner;
    private final GovernanceProperties properties;
    private final Executor reportExecutor;

    public ReportService(
            StudentAuthenticator authenticator,
            ReportRepository repository,
            TransactionTemplate transactionTemplate,
            ObjectMapper objectMapper,
            Clock clock,
            ReportGenerator generator,
            ReportTaskWorker worker,
            ReportDownloadUrlSigner downloadUrlSigner,
            GovernanceProperties properties,
            @Qualifier("reportExecutor") Executor reportExecutor
    ) {
        this.authenticator = authenticator;
        this.repository = repository;
        this.transactionTemplate = transactionTemplate;
        this.objectMapper = objectMapper;
        this.clock = clock;
        this.generator = generator;
        this.worker = worker;
        this.downloadUrlSigner = downloadUrlSigner;
        this.properties = properties;
        this.reportExecutor = reportExecutor;
    }

    public ReportView createReport(
            String authorization,
            String idempotencyKey,
            String fromText,
            String toText,
            String roomIdText,
            String promptText,
            String traceId
    ) {
        StudentPrincipal admin = requireAdmin(authorization);
        validateIdempotencyKey(idempotencyKey);
        ReportScope scope = parseScope(fromText, toText, roomIdText, promptText);
        String requestHash = hashRequest(scope);
        Optional<ReportIdempotency> existing = repository.findIdempotency(admin.userId(), OPERATION, idempotencyKey);
        if (existing.isPresent()) {
            return replay(existing.get(), requestHash);
        }
        boolean asyncEnabled = properties.getReport().isAsyncEnabled();
        try {
            if (asyncEnabled) {
                ReportView pending = transactionTemplate.execute(status -> {
                    Instant now = now();
                    String reportId = generateReportId(now);
                    repository.insertTask(new ReportTask(
                            reportId,
                            admin.userId(),
                            generator.encodeScope(scope),
                            properties.getReport().getTemplateVersion(),
                            "PENDING",
                            null,
                            null,
                            null,
                            null,
                            now,
                            null,
                            null,
                            1));
                    ReportView view = new ReportView(reportId, "PENDING",
                            DateTimeFormatter.ISO_INSTANT.format(now), null);
                    repository.insertIdempotency(
                            admin.userId(), OPERATION, idempotencyKey, requestHash, toJson(view), now);
                    return view;
                });
                if (pending == null) {
                    throw new ApiException(ErrorCode.INTERNAL_ERROR);
                }
                worker.dispatch(pending.reportId());
                log.info("event=report_generated route=/api/v1/governance/reports traceId={} "
                        + "reportId={} async=true outcome=ACCEPTED", traceId, pending.reportId());
                return pending;
            }
            ReportView result = executeInReportExecutor(() -> transactionTemplate.execute(status -> {
                Instant now = now();
                String reportId = generateReportId(now);
                GeneratedReport generated = generator.generate(reportId, scope, now);
                repository.insertTask(new ReportTask(
                        reportId,
                        admin.userId(),
                        generator.encodeScope(scope),
                        properties.getReport().getTemplateVersion(),
                        "SUCCESS",
                        now,
                        generated.objectKey(),
                        generated.fileHash(),
                        null,
                        now,
                        now,
                        now,
                        1));
                repository.insertSnapshot(
                        reportId,
                        now,
                        generated.statisticsJson(),
                        generated.sourceRecordsJson(),
                        generated.missingDataNotesJson(),
                        generated.snapshotHash(),
                        now);
                ReportView view = new ReportView(reportId, "SUCCESS",
                        DateTimeFormatter.ISO_INSTANT.format(now), null);
                repository.insertIdempotency(
                        admin.userId(), OPERATION, idempotencyKey, requestHash, toJson(view), now);
                return view;
            }));
            log.info("event=report_generated route=/api/v1/governance/reports traceId={} status=200 code=0 outcome=SUCCESS",
                    traceId);
            return result;
        } catch (DuplicateKeyException duplicate) {
            ReportIdempotency stored = repository.findIdempotency(admin.userId(), OPERATION, idempotencyKey)
                    .orElseThrow(() -> new ApiException(ErrorCode.CONFLICT));
            return replay(stored, requestHash);
        }
    }

    public ReportView getReport(String authorization, String reportId, String traceId) {
        StudentPrincipal admin = requireAdmin(authorization);
        requireText(reportId, 64);
        ReportTask task = repository.findById(reportId)
                .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
        if (!task.requesterId().equals(admin.userId())) {
            throw new ApiException(ErrorCode.FORBIDDEN);
        }
        String downloadUrl = null;
        if ("SUCCESS".equals(task.status()) && task.objectKey() != null) {
            downloadUrl = downloadUrlSigner.createSignedUrl(task.reportId(), task.requesterId());
        }
        log.info("event=report_queried route=/api/v1/governance/reports/{id} traceId={} status=200 code=0 outcome=SUCCESS",
                traceId);
        return new ReportView(
                task.reportId(),
                task.status(),
                DateTimeFormatter.ISO_INSTANT.format(task.createdAt()),
                downloadUrl);
    }

    public ReportDownload downloadReport(
            String authorization,
            String reportId,
            Long expires,
            String signature,
            String traceId
    ) {
        StudentPrincipal admin = requireAdmin(authorization);
        requireText(reportId, 64);
        if (expires == null || signature == null || signature.isBlank() || signature.length() > 256) {
            throw new ApiException(ErrorCode.BAD_REQUEST);
        }
        ReportTask task = repository.findById(reportId)
                .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
        if (!task.requesterId().equals(admin.userId())) {
            throw new ApiException(ErrorCode.FORBIDDEN);
        }
        if (!"SUCCESS".equals(task.status()) || task.objectKey() == null || task.fileHash() == null) {
            throw new ApiException(ErrorCode.CONFLICT);
        }
        if (!downloadUrlSigner.verify(reportId, task.requesterId(), expires, signature)) {
            throw new ApiException(ErrorCode.FORBIDDEN);
        }
        byte[] content = generator.loadDocument(task.objectKey());
        if (!ReportGenerator.sha256(content).equals(task.fileHash())) {
            log.error("event=report_download_integrity_failed reportId={} traceId={}", reportId, traceId);
            throw new ApiException(ErrorCode.INTERNAL_ERROR);
        }
        log.info("event=report_downloaded reportId={} traceId={} status=200 code=0 outcome=SUCCESS",
                reportId, traceId);
        return new ReportDownload(task.reportId() + ".docx", content);
    }

    private ReportScope parseScope(String fromText, String toText, String roomIdText, String promptText) {
        Instant from = parseOptionalInstant(fromText, 64);
        Instant to = parseOptionalInstant(toText, 64);
        String roomId = normalizeText(roomIdText, 64);
        String prompt = normalizeText(promptText, 500);
        if (from == null && to == null && roomId == null && prompt == null) {
            throw new ApiException(ErrorCode.BAD_REQUEST);
        }
        if (prompt != null) {
            List<LocalDate> dates = new ArrayList<>();
            Matcher dateMatcher = DATE_PATTERN.matcher(prompt);
            while (dateMatcher.find()) {
                try {
                    dates.add(LocalDate.parse(dateMatcher.group()));
                } catch (RuntimeException e) {
                    throw new ApiException(ErrorCode.BAD_REQUEST);
                }
            }
            if (from == null && !dates.isEmpty()) {
                from = dates.get(0).atStartOfDay(ZoneOffset.UTC).toInstant();
            }
            if (to == null && !dates.isEmpty()) {
                LocalDate end = dates.size() > 1 ? dates.get(1) : dates.get(0);
                to = end.plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant().minusMillis(1);
            }
            if (roomId == null) {
                Matcher roomMatcher = ROOM_PATTERN.matcher(prompt);
                if (roomMatcher.find()) {
                    roomId = requireText(roomMatcher.group(1), 64);
                }
            }
            if (from == null && to == null && roomId == null) {
                throw new ApiException(ErrorCode.BAD_REQUEST);
            }
        }
        if (from != null && to != null && from.isAfter(to)) {
            throw new ApiException(ErrorCode.BAD_REQUEST);
        }
        return new ReportScope(from, to, roomId, prompt);
    }

    private Instant parseOptionalInstant(String value, int maxLength) {
        String text = normalizeText(value, maxLength);
        if (text == null) {
            return null;
        }
        try {
            return OffsetDateTime.parse(text).toInstant();
        } catch (RuntimeException e) {
            throw new ApiException(ErrorCode.BAD_REQUEST);
        }
    }

    private <T> T executeInReportExecutor(Callable<T> task) {
        try {
            return CompletableFuture.supplyAsync(() -> {
                try {
                    return task.call();
                } catch (RuntimeException e) {
                    throw e;
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            }, reportExecutor).get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ApiException(ErrorCode.INTERNAL_ERROR);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof DuplicateKeyException duplicate) {
                throw duplicate;
            }
            if (cause instanceof ApiException apiException) {
                throw apiException;
            }
            if (cause instanceof RuntimeException runtimeException) {
                throw runtimeException;
            }
            throw new ApiException(ErrorCode.INTERNAL_ERROR);
        }
    }

    private ReportView replay(ReportIdempotency stored, String requestHash) {
        if (!stored.requestHash().equals(requestHash)) {
            throw new ApiException(ErrorCode.CONFLICT);
        }
        if (stored.responseJson() == null) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR);
        }
        try {
            JsonNode root = objectMapper.readTree(stored.responseJson());
            if (root == null || !root.isObject()
                    || !root.hasNonNull("reportId") || !root.get("reportId").isTextual()
                    || !root.hasNonNull("status") || !root.get("status").isTextual()
                    || !root.hasNonNull("createdAt") || !root.get("createdAt").isTextual()) {
                throw new ApiException(ErrorCode.INTERNAL_ERROR);
            }
            return new ReportView(
                    root.get("reportId").asText(),
                    root.get("status").asText(),
                    root.get("createdAt").asText(),
                    null);
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR);
        }
    }

    private StudentPrincipal requireAdmin(String authorization) {
        StudentPrincipal principal = authenticator.authenticate(authorization);
        if (!ADMIN_ROLE.equals(principal.role())) {
            throw new ApiException(ErrorCode.FORBIDDEN);
        }
        return principal;
    }

    private void validateIdempotencyKey(String key) {
        if (key == null || key.isEmpty() || key.length() > 128) {
            throw new ApiException(ErrorCode.BAD_REQUEST);
        }
    }

    private String normalizeText(String value, int maxLength) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        if (trimmed.length() > maxLength) {
            throw new ApiException(ErrorCode.BAD_REQUEST);
        }
        return trimmed;
    }

    private String requireText(String value, int maxLength) {
        if (value == null || value.isBlank() || value.length() > maxLength) {
            throw new ApiException(ErrorCode.BAD_REQUEST);
        }
        return value;
    }

    private String hashRequest(ReportScope scope) {
        Map<String, Object> canonical = new LinkedHashMap<>();
        canonical.put("action", "report");
        canonical.put("from", scope.from() == null ? null : DateTimeFormatter.ISO_INSTANT.format(scope.from()));
        canonical.put("to", scope.to() == null ? null : DateTimeFormatter.ISO_INSTANT.format(scope.to()));
        canonical.put("roomId", scope.roomId());
        canonical.put("prompt", scope.prompt());
        return sha256(toJson(canonical).getBytes(StandardCharsets.UTF_8));
    }

    private String generateReportId(Instant now) {
        String date = DateTimeFormatter.ofPattern("yyyyMMdd").withZone(ZoneOffset.UTC).format(now);
        String random = UUID.randomUUID().toString().replace("-", "").substring(0, 16).toUpperCase(Locale.ROOT);
        return "RPT-" + date + "-" + random;
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception e) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR);
        }
    }

    private static String sha256(byte[] bytes) {
        return ReportGenerator.sha256(bytes);
    }

    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MILLIS);
    }
}
