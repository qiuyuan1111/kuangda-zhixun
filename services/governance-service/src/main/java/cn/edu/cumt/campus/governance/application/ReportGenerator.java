package cn.edu.cumt.campus.governance.application;

import cn.edu.cumt.campus.governance.domain.ApiException;
import cn.edu.cumt.campus.governance.domain.ErrorCode;
import cn.edu.cumt.campus.governance.domain.GeneratedReport;
import cn.edu.cumt.campus.governance.domain.ReportScope;
import cn.edu.cumt.campus.governance.domain.port.ReportFileStorage;
import cn.edu.cumt.campus.governance.domain.port.ReportRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Component
public class ReportGenerator {

    private final ReportRepository repository;
    private final ObjectMapper objectMapper;
    private final ReportDocxExporter docxExporter;
    private final ReportTemplateRenderer templateRenderer;
    private final ReportFileStorage storage;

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

    public String encodeScope(ReportScope scope) {
        Map<String, Object> scopeMap = new LinkedHashMap<>();
        scopeMap.put("from", scope.from() == null ? null : DateTimeFormatter.ISO_INSTANT.format(scope.from()));
        scopeMap.put("to", scope.to() == null ? null : DateTimeFormatter.ISO_INSTANT.format(scope.to()));
        scopeMap.put("roomId", scope.roomId());
        scopeMap.put("prompt", scope.prompt());
        return toJson(scopeMap);
    }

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
        } catch (Exception e) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR);
        }
    }

    public GeneratedReport generate(String reportId, ReportScope scope, Instant now) {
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
        storage.store(objectKey, docx);
        return new GeneratedReport(
                toJson(statistics),
                toJson(sourceRecords),
                toJson(missingNotes),
                snapshotHash,
                objectKey,
                fileHash);
    }

    public byte[] loadDocument(String objectKey) {
        return storage.load(objectKey).orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
    }

    public static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (Exception e) {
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
        } catch (RuntimeException e) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR);
        }
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception e) {
            throw new ApiException(ErrorCode.INTERNAL_ERROR);
        }
    }
}
