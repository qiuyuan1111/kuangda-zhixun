package cn.edu.cumt.campus.governance.application;

import cn.edu.cumt.campus.governance.domain.ApiException;
import cn.edu.cumt.campus.governance.domain.ErrorCode;
import cn.edu.cumt.campus.governance.domain.GeneratedReport;
import cn.edu.cumt.campus.governance.domain.GovernanceConstants;
import cn.edu.cumt.campus.governance.domain.ReportScope;
import cn.edu.cumt.campus.governance.domain.TicketStatus;
import cn.edu.cumt.campus.governance.domain.port.ReportFileStorage;
import cn.edu.cumt.campus.governance.domain.port.ReportRepository;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 汇总统计快照、生成并存储运营报告文件，并计算快照与文件摘要。
 */
@Component
public class ReportGenerator {

    private static final String COLUMN_TICKET_STATUS = "ticket_status";
    private static final String COLUMN_PROBLEM_TYPE = "problem_type";
    private static final String COLUMN_STATUS = "status";
    private static final String COLUMN_SOURCE_MODULE = "source_module";
    private static final String COLUMN_HEALTH_TYPE = "health_type";
    private static final String REPORT_FILE_EXTENSION = ".docx";

    private final ReportRepository repository;
    private final ObjectMapper objectMapper;
    private final ReportDocxExporter docxExporter;
    private final ReportTemplateRenderer templateRenderer;
    private final ReportFileStorage storage;

    /**
     * 创建 {@link ReportGenerator} 实例并注入所需依赖。
     *
     * @param repository 入参 {@code repository}
     * @param objectMapper 入参 {@code objectMapper}
     * @param docxExporter 入参 {@code docxExporter}
     * @param templateRenderer 入参 {@code templateRenderer}
     * @param storage 入参 {@code storage}
     */
    public ReportGenerator(
            ReportRepository repository,
            ObjectMapper objectMapper,
            ReportDocxExporter docxExporter,
            ReportTemplateRenderer templateRenderer,
            ReportFileStorage storage
    ) {
        this.repository = repository;
        this.objectMapper = objectMapper;
        this.docxExporter = docxExporter;
        this.templateRenderer = templateRenderer;
        this.storage = storage;
    }

    /**
     * 将报告范围序列化为 JSON 字符串。
     *
     * @param scope 报告统计范围
     * @return 处理结果或查询结果
     */
    public String encodeScope(ReportScope scope) {
        Map<String, Object> scopeMap = new LinkedHashMap<>();
        scopeMap.put("from", scope.from() == null ? null : DateTimeFormatter.ISO_INSTANT.format(scope.from()));
        scopeMap.put("to", scope.to() == null ? null : DateTimeFormatter.ISO_INSTANT.format(scope.to()));
        scopeMap.put("roomId", scope.roomId());
        scopeMap.put("prompt", scope.prompt());
        return toJson(scopeMap);
    }

    /**
     * 从 JSON 字符串还原报告范围。
     *
     * @param scopeJson 报告范围 JSON 字符串
     * @return 处理结果或查询结果
     * @throws ApiException 业务校验、鉴权或状态冲突失败时抛出
     */
    public ReportScope decodeScope(String scopeJson) {
        try {
            JsonNode root = objectMapper.readTree(scopeJson);
            if (root == null || !root.isObject()) {
                throw new ApiException(ErrorCode.INTERNAL_ERROR);
            }
            return new ReportScope(
                    parseInstant(text(root, "from")),
                    parseInstant(text(root, "to")),
                    text(root, "roomId"),
                    text(root, "prompt"));
        } catch (ApiException e) {
            throw e;
        } catch (JsonProcessingException e) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR);
        }
    }

    /**
     * 统计范围内数据、生成快照与 DOCX 并写入私有存储。
     *
     * @param reportId 报告编号
     * @param scope 报告统计范围
     * @param now 当前时刻（UTC）
     * @return 处理结果或查询结果
     */
    public GeneratedReport generate(String reportId, ReportScope scope, Instant now) {
        Map<String, Object> scopeMap = new LinkedHashMap<>();
        scopeMap.put("from", scope.from() == null ? null : DateTimeFormatter.ISO_INSTANT.format(scope.from()));
        scopeMap.put("to", scope.to() == null ? null : DateTimeFormatter.ISO_INSTANT.format(scope.to()));
        scopeMap.put("roomId", scope.roomId());
        scopeMap.put("prompt", scope.prompt());

        long ticketTotal = repository.countTickets(scope.from(), scope.to(), scope.roomId());
        Map<String, Long> ticketByStatus = repository.countTicketsBy(
                COLUMN_TICKET_STATUS, scope.from(), scope.to(), scope.roomId());
        Map<String, Long> ticketByType = repository.countTicketsBy(
                COLUMN_PROBLEM_TYPE, scope.from(), scope.to(), scope.roomId());
        long healthTotal = repository.countHealthEvents(scope.from(), scope.to(), scope.roomId());
        Map<String, Long> healthByStatus = repository.countHealthEventsBy(
                COLUMN_STATUS, scope.from(), scope.to(), scope.roomId());
        Map<String, Long> healthBySource = repository.countHealthEventsBy(
                COLUMN_SOURCE_MODULE, scope.from(), scope.to(), scope.roomId());
        Map<String, Long> healthByType = repository.countHealthEventsBy(
                COLUMN_HEALTH_TYPE, scope.from(), scope.to(), scope.roomId());

        Map<String, Object> tickets = new LinkedHashMap<>();
        tickets.put("total", ticketTotal);
        tickets.put("byStatus", ticketByStatus);
        tickets.put("byType", ticketByType);
        tickets.put("repaired", ticketByStatus.getOrDefault(TicketStatus.REPAIRED.name(), 0L));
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
        String objectKey = reportId + REPORT_FILE_EXTENSION;
        storage.store(objectKey, docx);
        return new GeneratedReport(
                toJson(statistics),
                toJson(sourceRecords),
                toJson(missingNotes),
                snapshotHash,
                objectKey,
                fileHash);
    }

    /**
     * 读取已存储的报告文件内容，不存在时抛出 40401。
     *
     * @param objectKey 私有存储对象键
     * @return 处理结果或查询结果
     */
    public byte[] loadDocument(String objectKey) {
        return storage.load(objectKey).orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
    }

    /**
     * 计算字节内容的 SHA-256 十六进制摘要。
     *
     * @param bytes 入参 {@code bytes}
     * @return 处理结果或查询结果
     * @throws ApiException 业务校验、鉴权或状态冲突失败时抛出
     */
    public static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance(GovernanceConstants.SHA_256).digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR);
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

    private static String valueOrNone(Object value) {
        return value == null ? "（无）" : value.toString();
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull() || !value.isTextual() || value.asText().isBlank()) {
            return null;
        }
        return value.asText();
    }

    private static Instant parseInstant(String value) {
        if (value == null) {
            return null;
        }
        try {
            return OffsetDateTime.parse(value).toInstant();
        } catch (DateTimeParseException e) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR);
        }
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR);
        }
    }
}
