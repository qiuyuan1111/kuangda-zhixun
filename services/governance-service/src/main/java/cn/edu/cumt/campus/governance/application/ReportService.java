package cn.edu.cumt.campus.governance.application;

import cn.edu.cumt.campus.governance.domain.AgentReportScopeView;
import cn.edu.cumt.campus.governance.domain.ApiException;
import cn.edu.cumt.campus.governance.domain.ErrorCode;
import cn.edu.cumt.campus.governance.domain.GeneratedReport;
import cn.edu.cumt.campus.governance.domain.GovernanceConstants;
import cn.edu.cumt.campus.governance.domain.ReportDownload;
import cn.edu.cumt.campus.governance.domain.ReportIdempotency;
import cn.edu.cumt.campus.governance.domain.ReportScope;
import cn.edu.cumt.campus.governance.domain.ReportStatus;
import cn.edu.cumt.campus.governance.domain.ReportTask;
import cn.edu.cumt.campus.governance.domain.ReportView;
import cn.edu.cumt.campus.governance.domain.StudentPrincipal;
import cn.edu.cumt.campus.governance.domain.port.ReportRepository;
import cn.edu.cumt.campus.governance.domain.port.StudentAuthenticator;
import cn.edu.cumt.campus.governance.infrastructure.config.GovernanceProperties;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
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

import static cn.edu.cumt.campus.governance.domain.GovernanceConstants.MAX_IDEMPOTENCY_KEY_LENGTH;
import static cn.edu.cumt.campus.governance.domain.GovernanceConstants.MAX_IDENTIFIER_LENGTH;
import static cn.edu.cumt.campus.governance.domain.GovernanceConstants.MAX_PROMPT_LENGTH;
import static cn.edu.cumt.campus.governance.domain.GovernanceConstants.MAX_SIGNATURE_LENGTH;

/**
 * 运营报告创建、查询与签名下载用例，编排同步/异步生成与幂等。
 */
@Service
public class ReportService {

    private static final Logger log = LoggerFactory.getLogger(ReportService.class);
    private static final String OPERATION = "POST:reports";
    private static final String REPORT_ID_PREFIX = "RPT-";
    private static final String DATE_PATTERN_TEXT = "yyyyMMdd";
    private static final int REPORT_ID_RANDOM_LENGTH = 16;
    private static final String REPORT_FILE_EXTENSION = ".docx";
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

    /**
     * 创建 {@link ReportService} 实例并注入所需依赖。
     *
     * @param authenticator 入参 {@code authenticator}
     * @param repository 入参 {@code repository}
     * @param transactionTemplate 入参 {@code transactionTemplate}
     * @param objectMapper 入参 {@code objectMapper}
     * @param clock 入参 {@code clock}
     * @param generator 入参 {@code generator}
     * @param worker 入参 {@code worker}
     * @param downloadUrlSigner 入参 {@code downloadUrlSigner}
     * @param properties 入参 {@code properties}
     * @param reportExecutor 入参 {@code reportExecutor}
     */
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

    /**
     * 创建报告任务（异步入队或同步生成），支持幂等重放。
     *
     * @param authorization Authorization 请求头（Bearer 令牌）
     * @param idempotencyKey Idempotency-Key 幂等键
     * @param fromText 起始时间的 ISO-8601 文本
     * @param toText 结束时间的 ISO-8601 文本
     * @param roomIdText 请求中的教室标识文本
     * @param promptText 自然语言报告范围描述
     * @param traceId X-Trace-Id 链路追踪标识
     * @return 处理结果或查询结果
     * @throws ApiException 业务校验、鉴权或状态冲突失败时抛出
     */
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
                            ReportStatus.PENDING.name(),
                            null,
                            null,
                            null,
                            null,
                            now,
                            null,
                            null,
                            1));
                    ReportView view = new ReportView(reportId, ReportStatus.PENDING.name(),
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
                        ReportStatus.SUCCESS.name(),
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
                ReportView view = new ReportView(reportId, ReportStatus.SUCCESS.name(),
                        DateTimeFormatter.ISO_INSTANT.format(now), null);
                repository.insertIdempotency(
                        admin.userId(), OPERATION, idempotencyKey, requestHash, toJson(view), now);
                return view;
            }));
            log.info("event=report_generated route=/api/v1/governance/reports traceId={} "
                    + "status=200 code=0 outcome=SUCCESS", traceId);
            return result;
        } catch (DuplicateKeyException duplicate) {
            ReportIdempotency stored = repository.findIdempotency(admin.userId(), OPERATION, idempotencyKey)
                    .orElseThrow(() -> new ApiException(ErrorCode.CONFLICT));
            return replay(stored, requestHash);
        }
    }

    /**
     * 查询报告状态，成功时返回短期下载链接。
     *
     * @param authorization Authorization 请求头（Bearer 令牌）
     * @param reportId 报告编号
     * @param traceId X-Trace-Id 链路追踪标识
     * @return 处理结果或查询结果
     * @throws ApiException 业务校验、鉴权或状态冲突失败时抛出
     */
    public ReportView getReport(String authorization, String reportId, String traceId) {
        StudentPrincipal admin = requireAdmin(authorization);
        requireText(reportId, MAX_IDENTIFIER_LENGTH);
        ReportTask task = repository.findById(reportId)
                .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
        if (!task.requesterId().equals(admin.userId())) {
            throw new ApiException(ErrorCode.FORBIDDEN);
        }
        String downloadUrl = null;
        if (ReportStatus.SUCCESS.name().equals(task.status()) && task.objectKey() != null) {
            downloadUrl = downloadUrlSigner.createSignedUrl(task.reportId(), task.requesterId());
        }
        log.info("event=report_queried route=/api/v1/governance/reports/{id} traceId={} "
                + "status=200 code=0 outcome=SUCCESS", traceId);
        return new ReportView(
                task.reportId(),
                task.status(),
                DateTimeFormatter.ISO_INSTANT.format(task.createdAt()),
                downloadUrl);
    }

    /**
     * 校验签名、归属与文件摘要后返回报告下载内容。
     *
     * @param authorization Authorization 请求头（Bearer 令牌）
     * @param reportId 报告编号
     * @param expires 签名过期时间（Unix 秒）
     * @param signature 下载链接签名值
     * @param traceId X-Trace-Id 链路追踪标识
     * @return 处理结果或查询结果
     * @throws ApiException 业务校验、鉴权或状态冲突失败时抛出
     */
    public ReportDownload downloadReport(
            String authorization,
            String reportId,
            Long expires,
            String signature,
            String traceId
    ) {
        StudentPrincipal admin = requireAdmin(authorization);
        requireText(reportId, MAX_IDENTIFIER_LENGTH);
        if (expires == null || signature == null || signature.isBlank()
                || signature.length() > MAX_SIGNATURE_LENGTH) {
            throw new ApiException(ErrorCode.BAD_REQUEST);
        }
        ReportTask task = repository.findById(reportId)
                .orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
        if (!task.requesterId().equals(admin.userId())) {
            throw new ApiException(ErrorCode.FORBIDDEN);
        }
        if (!ReportStatus.SUCCESS.name().equals(task.status())
                || task.objectKey() == null || task.fileHash() == null) {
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
        return new ReportDownload(task.reportId() + REPORT_FILE_EXTENSION, content);
    }

    /**
     * Agent 只读报告范围解析工具（E-API-26）：仅 SERVICE_C 与 GOVERNANCE_ADMIN 可调用，不创建任务或导出文件。
     *
     * @param authorization Authorization 请求头（Bearer 令牌）
     * @param fromText 起始时间文本
     * @param toText 结束时间文本
     * @param roomIdText 教室标识文本
     * @param promptText 自然语言报告范围描述
     * @param traceId X-Trace-Id 链路追踪标识
     * @return 规范化报告范围只读视图
     * @throws ApiException 参数非法或鉴权失败时抛出
     */
    public AgentReportScopeView parseScopeForAgent(
            String authorization,
            String fromText,
            String toText,
            String roomIdText,
            String promptText,
            String traceId
    ) {
        requireAgentToolAccess(authorization);
        ReportScope scope = parseScope(fromText, toText, roomIdText, promptText);
        log.info("event=agent_report_scope_parse traceId={} outcome=SUCCESS", traceId);
        return AgentReportScopeView.from(scope);
    }

    private ReportScope parseScope(String fromText, String toText, String roomIdText, String promptText) {
        Instant from = parseOptionalInstant(fromText, MAX_IDENTIFIER_LENGTH);
        Instant to = parseOptionalInstant(toText, MAX_IDENTIFIER_LENGTH);
        String roomId = normalizeText(roomIdText, MAX_IDENTIFIER_LENGTH);
        String prompt = normalizeText(promptText, MAX_PROMPT_LENGTH);
        if (from == null && to == null && roomId == null && prompt == null) {
            throw new ApiException(ErrorCode.BAD_REQUEST);
        }
        if (prompt != null) {
            List<LocalDate> dates = new ArrayList<>();
            Matcher dateMatcher = DATE_PATTERN.matcher(prompt);
            while (dateMatcher.find()) {
                try {
                    dates.add(LocalDate.parse(dateMatcher.group()));
                } catch (DateTimeParseException e) {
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
                    roomId = requireText(roomMatcher.group(1), MAX_IDENTIFIER_LENGTH);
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
        } catch (DateTimeParseException e) {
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
                    // Callable.call() 声明的受检异常统一包装后由上层 ExecutionException 分支映射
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
        } catch (JsonProcessingException e) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR);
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

    private void validateIdempotencyKey(String key) {
        if (key == null || key.isEmpty() || key.length() > MAX_IDEMPOTENCY_KEY_LENGTH) {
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
        String date = DateTimeFormatter.ofPattern(DATE_PATTERN_TEXT).withZone(ZoneOffset.UTC).format(now);
        String random = UUID.randomUUID().toString().replace("-", "")
                .substring(0, REPORT_ID_RANDOM_LENGTH).toUpperCase(Locale.ROOT);
        return REPORT_ID_PREFIX + date + "-" + random;
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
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
