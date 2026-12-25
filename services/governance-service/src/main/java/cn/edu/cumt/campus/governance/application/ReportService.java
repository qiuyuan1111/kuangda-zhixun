package cn.edu.cumt.campus.governance.application;

import cn.edu.cumt.campus.governance.domain.ApiException;
import cn.edu.cumt.campus.governance.domain.ErrorCode;
import cn.edu.cumt.campus.governance.domain.ReportIdempotency;
import cn.edu.cumt.campus.governance.domain.ReportTask;
import cn.edu.cumt.campus.governance.domain.ReportView;
import cn.edu.cumt.campus.governance.domain.StudentPrincipal;
import cn.edu.cumt.campus.governance.domain.port.ReportRepository;
import cn.edu.cumt.campus.governance.domain.port.StudentAuthenticator;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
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
    private final ReportDocxExporter docxExporter;
    private final ReportTemplateRenderer templateRenderer;
    private final Executor reportExecutor;
    private final String storageDir;
    private final String templateVersion;

    public ReportService(
            StudentAuthenticator authenticator,
            ReportRepository repository,
            TransactionTemplate transactionTemplate,
            ObjectMapper objectMapper,
            Clock clock,
            ReportDocxExporter docxExporter,
            ReportTemplateRenderer templateRenderer,
            @Qualifier("reportExecutor") Executor reportExecutor,
            @Value("${campus.governance.report.storage-dir:target/reports}") String storageDir,
            @Value("${campus.governance.report.template-version:V1}") String templateVersion
    ) {
        this.authenticator = authenticator;
        this.repository = repository;
        this.transactionTemplate = transactionTemplate;
        this.objectMapper = objectMapper;
        this.clock = clock;
        this.docxExporter = docxExporter;
        this.templateRenderer = templateRenderer;
        this.reportExecutor = reportExecutor;
        this.storageDir = storageDir;
        this.templateVersion = templateVersion;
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
        Scope scope = parseScope(fromText, toText, roomIdText, promptText);
        String requestHash = hashRequest(scope);
        Optional<ReportIdempotency> existing = repository.findIdempotency(admin.userId(), OPERATION, idempotencyKey);
        if (existing.isPresent()) {
            return replay(existing.get(), requestHash);
        }
        try {
            ReportView result = executeInReportExecutor(() -> transactionTemplate.execute(status -> {
                Instant now = now();
                String reportId = generateReportId(now);
                Map<String, Object> scopeMap = new LinkedHashMap<>();
                scopeMap.put("from", scope.from() == null ? null : DateTimeFormatter.ISO_INSTANT.format(scope.from()));
                scopeMap.put("to", scope.to() == null ? null : DateTimeFormatter.ISO_INSTANT.format(scope.to()));
                scopeMap.put("roomId", scope.roomId());
                scopeMap.put("prompt", scope.prompt());

                long ticketTotal = repository.countTickets(scope.from(), scope.to(), scope.roomId());
                Map<String, Long> ticketByStatus = repository.countTicketsBy(
                        "ticket_status", scope.from(), scope.to(), scope.roomId());
                Map<String, Long> ticketByType = repository.countTicketsBy(
                        "problem_type", scope.from(), scope.to(), scope.roomId());
                long healthTotal = repository.countHealthEvents(scope.from(), scope.to(), scope.roomId());
                Map<String, Long> healthByStatus = repository.countHealthEventsBy(
                        "status", scope.from(), scope.to(), scope.roomId());
                Map<String, Long> healthBySource = repository.countHealthEventsBy(
                        "source_module", scope.from(), scope.to(), scope.roomId());
                Map<String, Long> healthByType = repository.countHealthEventsBy(
                        "health_type", scope.from(), scope.to(), scope.roomId());

                Map<String, Object> tickets = new LinkedHashMap<>();
                tickets.put("total", ticketTotal);
                tickets.put("byStatus", ticketByStatus);
                tickets.put("byType", ticketByType);
                tickets.put("repaired", ticketByStatus.getOrDefault("REPAIRED", 0L));
                Map<String, Object> health = new LinkedHashMap<>();
                health.put("total", healthTotal);
                health.put("byStatus", healthByStatus);
                health.put("bySource", healthBySource);
                health.put("byType", healthByType);
                Map<String, Object> statistics = new LinkedHashMap<>();
                statistics.put("scope", scopeMap);
                statistics.put("tickets", tickets);
                statistics.put("healthEvents", health);
                statistics.put("generatedAt", DateTimeFormatter.ISO_INSTANT.format(now));

                Map<String, Object> sourceRecords = new LinkedHashMap<>();
                sourceRecords.put("ticketNos",
                        repository.findTicketNumbers(scope.from(), scope.to(), scope.roomId()));
                sourceRecords.put("healthEventIds",
                        repository.findHealthEventIds(scope.from(), scope.to(), scope.roomId()));
                List<String> missingNotes = new ArrayList<>();
                if (ticketTotal == 0L) {
                    missingNotes.add("工单：所选范围内无记录（无工单数据）");
                }
                if (healthTotal == 0L) {
                    missingNotes.add("健康事件：所选范围内无记录（无健康事件数据）");
                }
                Map<String, Object> snapshotCanonical = new LinkedHashMap<>();
                snapshotCanonical.put("statistics", statistics);
                snapshotCanonical.put("sourceRecords", sourceRecords);
                snapshotCanonical.put("missingDataNotes", missingNotes);
                String snapshotHash = sha256(toJson(snapshotCanonical).getBytes(StandardCharsets.UTF_8));

                List<String> lines = templateRenderer.render(buildTemplateValues(
                        reportId, now, scopeMap, tickets, health, missingNotes));
                byte[] docx = docxExporter.export(lines);
                String fileHash = sha256(docx);
                String objectKey = reportId + ".docx";
                try {
                    Path dir = Paths.get(storageDir);
                    Files.createDirectories(dir);
                    Files.write(dir.resolve(objectKey), docx);
                } catch (IOException e) {
                    throw new ApiException(ErrorCode.INTERNAL_ERROR);
                }

                ReportTask task = new ReportTask(
                        reportId,
                        admin.userId(),
                        toJson(scopeMap),
                        templateVersion,
                        "SUCCESS",
                        now,
                        objectKey,
                        fileHash,
                        null,
                        now,
                        now,
                        now,
                        1);
                repository.insertTask(task);
                repository.insertSnapshot(
                        reportId,
                        now,
                        toJson(statistics),
                        toJson(sourceRecords),
                        toJson(missingNotes),
                        snapshotHash,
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
        log.info("event=report_queried route=/api/v1/governance/reports/{id} traceId={} status=200 code=0 outcome=SUCCESS",
                traceId);
        return new ReportView(
                task.reportId(),
                task.status(),
                DateTimeFormatter.ISO_INSTANT.format(task.createdAt()),
                null);
    }

    private Scope parseScope(String fromText, String toText, String roomIdText, String promptText) {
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
        return new Scope(from, to, roomId, prompt);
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

    private Map<String, String> buildTemplateValues(
            String reportId,
            Instant now,
            Map<String, Object> scopeMap,
            Map<String, Object> tickets,
            Map<String, Object> health,
            List<String> missingNotes
    ) {
        Map<String, String> values = new LinkedHashMap<>();
        values.put("reportId", reportId);
        values.put("generatedAt", DateTimeFormatter.ISO_INSTANT.format(now));
        values.put("scope", "from=" + valueOrNone(scopeMap.get("from"))
                + ", to=" + valueOrNone(scopeMap.get("to"))
                + ", roomId=" + valueOrNone(scopeMap.get("roomId"))
                + ", prompt=" + valueOrNone(scopeMap.get("prompt")));
        values.put("ticketTotal", String.valueOf(tickets.get("total")));
        values.put("ticketStatusLines", formatCountLines("状态", castCounts(tickets.get("byStatus"))));
        values.put("ticketTypeLines", formatCountLines("类型", castCounts(tickets.get("byType"))));
        values.put("repairedCount", String.valueOf(tickets.get("repaired")));
        values.put("ticketMissingNote",
                ((Number) tickets.get("total")).longValue() == 0L ? "无记录（所选范围内无工单数据）" : "");
        values.put("healthTotal", String.valueOf(health.get("total")));
        values.put("healthStatusLines", formatCountLines("状态", castCounts(health.get("byStatus"))));
        values.put("healthSourceLines", formatCountLines("来源", castCounts(health.get("bySource"))));
        values.put("healthTypeLines", formatCountLines("类型", castCounts(health.get("byType"))));
        values.put("healthMissingNote",
                ((Number) health.get("total")).longValue() == 0L ? "无记录（所选范围内无健康事件数据）" : "");
        if (missingNotes.isEmpty()) {
            values.put("missingDataSection", "无缺失数据说明");
        } else {
            List<String> noteLines = new ArrayList<>();
            for (String note : missingNotes) {
                noteLines.add("- " + note);
            }
            values.put("missingDataSection", String.join("\n", noteLines));
        }
        return values;
    }

    private static String formatCountLines(String label, Map<String, Long> counts) {
        List<String> lines = new ArrayList<>();
        for (Map.Entry<String, Long> entry : counts.entrySet()) {
            lines.add(label + " " + entry.getKey() + "：" + entry.getValue());
        }
        return String.join("\n", lines);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Long> castCounts(Object value) {
        return value instanceof Map<?, ?> map ? (Map<String, Long>) map : Map.of();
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

    private static String valueOrNone(Object value) {
        return value == null ? "（无）" : value.toString();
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

    private String hashRequest(Scope scope) {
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
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (Exception e) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR);
        }
    }

    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MILLIS);
    }

    private record Scope(Instant from, Instant to, String roomId, String prompt) {
    }
}
