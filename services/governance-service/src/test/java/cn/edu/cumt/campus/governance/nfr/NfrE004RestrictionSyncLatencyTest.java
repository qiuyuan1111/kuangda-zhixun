package cn.edu.cumt.campus.governance.nfr;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * NfrE004RestrictionSyncLatencyTest 自动化测试类。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@DisplayName("TN-E-004 业务同步时效 ≤3 秒验收（E→C/D 限制快照）")
class NfrE004RestrictionSyncLatencyTest {

    private static final Logger log = LoggerFactory.getLogger(NfrE004RestrictionSyncLatencyTest.class);

    private static final String ADMIN_TOKEN = "Bearer test-governance-admin-token";
    private static final String SERVICE_D_TOKEN = "Bearer test-service-d-token";
    private static final String TICKETS = "/api/v1/governance/tickets";
    private static final String RESTRICTIONS = "/api/v1/governance/restrictions";
    private static final long MAX_SYNC_MS = 3_000L;
    private static final String TRACE = "550e8400-e29b-41d4-a716-446655442004";

    private final MockMvc mockMvc;

    private final JdbcTemplate jdbcTemplate;

    private final ObjectMapper objectMapper;

    @Autowired
    NfrE004RestrictionSyncLatencyTest(
            MockMvc mockMvc,
            JdbcTemplate jdbcTemplate,
            ObjectMapper objectMapper
    ) {
        this.mockMvc = mockMvc;
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
    }

    @BeforeEach
    void resetState() {
        jdbcTemplate.update("DELETE FROM outbox_event");
        jdbcTemplate.update("DELETE FROM restriction_snapshot_state");
        jdbcTemplate.update("DELETE FROM seat_restriction_case");
        jdbcTemplate.update("DELETE FROM seat_restriction");
        jdbcTemplate.update("DELETE FROM ticket_evidence");
        jdbcTemplate.update("DELETE FROM ticket_audit_log");
        jdbcTemplate.update("DELETE FROM ticket_relation");
        jdbcTemplate.update("DELETE FROM idempotency_record");
        jdbcTemplate.update("DELETE FROM feedback_ticket");
    }

    private void insertTicket(String ticketNo, String roomId, String posId, String type, Instant createdAt) {
        jdbcTemplate.update("""
                        INSERT INTO feedback_ticket
                            (ticket_no, student_id, room_id, layout_version, pos_id, problem_type, description,
                             ticket_status, observed_at, source, created_at, updated_at, version, trace_id)
                        VALUES (?, 'stu-001', ?, 1, ?, ?, ?, 'PENDING', ?, 'LIVE', ?, ?, 1, ?)
                        """,
                ticketNo, roomId, posId, type, "描述-" + ticketNo,
                LocalDateTime.ofInstant(createdAt, ZoneOffset.UTC),
                LocalDateTime.ofInstant(createdAt, ZoneOffset.UTC),
                LocalDateTime.ofInstant(createdAt, ZoneOffset.UTC),
                UUID.randomUUID().toString());
    }

    private ResultActions postJson(String path, String authorization, String idemKey, String body) throws Exception {
        MockHttpServletRequestBuilder request = post(path)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)
                .header("X-Trace-Id", TRACE);
        if (authorization != null) {
            request.header("Authorization", authorization);
        }
        if (idemKey != null) {
            request.header("Idempotency-Key", idemKey);
        }
        return mockMvc.perform(request);
    }

    private ResultActions getJson(String path, String authorization) throws Exception {
        MockHttpServletRequestBuilder request = get(path).header("X-Trace-Id", TRACE);
        if (authorization != null) {
            request.header("Authorization", authorization);
        }
        return mockMvc.perform(request);
    }

    private JsonNode okData(ResultActions result) throws Exception {
        result.andExpect(status().isOk());
        JsonNode root = objectMapper.readTree(
                result.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8));
        assertEquals(0, root.get("code").asInt());
        return root.get("data");
    }

    @Test
    @DisplayName("TN-E-004 核实生效与修复解除均 ≤3 秒同步 C/D，快照与 outbox 水位一致")
    void restrictionEffectiveAndReleaseWithinThreeSeconds() throws Exception {
        String ticketNo = "FB-20261216-0000000000004001";
        insertTicket(ticketNo, "B2-A302", "P-71", "DAMAGED", Instant.parse("2026-12-16T10:00:00Z"));
        okData(postJson(TICKETS + "/" + ticketNo + "/accept", ADMIN_TOKEN, "nfr4-accept", "{\"version\":1}"));

        List<Map<String, Object>> rows = new ArrayList<>();
        long cycleStart = System.nanoTime();
        Instant verifyRequestAt = Instant.now();
        JsonNode verified = okData(postJson(TICKETS + "/" + ticketNo + "/verify", ADMIN_TOKEN, "nfr4-verify",
                "{\"version\":2,\"affectsUse\":true,\"conclusion\":\"核实损坏\",\"evidence\":\"现场照片\"}"));
        String conditionId = verified.get("conditionId").asText();
        JsonNode effectiveSnapshot = okData(
                getJson(RESTRICTIONS + "?roomId=B2-A302&layoutVersion=1", SERVICE_D_TOKEN));
        long effectiveSyncMs = Duration.between(verifyRequestAt, Instant.now()).toMillis();
        Instant serverVerifiedAt = jdbcTemplate.queryForObject(
                "SELECT verified_at FROM feedback_ticket WHERE ticket_no = ?",
                LocalDateTime.class, ticketNo).toInstant(ZoneOffset.UTC);
        assertEquals(1, effectiveSnapshot.get("items").size());
        assertEquals("P-71", effectiveSnapshot.get("items").get(0).get("posId").asText());
        assertEquals(1L, effectiveSnapshot.get("snapshotVersion").asLong());
        Map<String, Object> verifyRow = new LinkedHashMap<>();
        verifyRow.put("phase", "VERIFY_EFFECTIVE");
        verifyRow.put("verifyRequestAt", verifyRequestAt.toString());
        verifyRow.put("verifiedAt", serverVerifiedAt.toString());
        verifyRow.put("observedSnapshotAt", Instant.now().toString());
        verifyRow.put("syncLatencyMs", effectiveSyncMs);
        verifyRow.put("snapshotVersion", effectiveSnapshot.get("snapshotVersion").asLong());
        verifyRow.put("restrictedItems", effectiveSnapshot.get("items").size());
        verifyRow.put("withinThreeSeconds", effectiveSyncMs <= MAX_SYNC_MS);
        rows.add(verifyRow);
        assertTrue(effectiveSyncMs <= MAX_SYNC_MS);

        Map<String, Object> effectiveOutbox = jdbcTemplate.queryForMap(
                "SELECT payload FROM outbox_event ORDER BY created_at ASC, event_id ASC LIMIT 1");
        JsonNode payload = objectMapper.readTree(effectiveOutbox.get("payload").toString()).get("payload");
        assertEquals("P-71", payload.get("posId").asText());
        assertEquals(1L, payload.get("snapshotVersion").asLong());
        assertEquals(true, payload.get("restricted").asBoolean());

        Instant repairRequestAt = Instant.now();
        okData(postJson(TICKETS + "/" + ticketNo + "/repair", ADMIN_TOKEN, "nfr4-repair",
                "{\"version\":3,\"conditionId\":\"" + conditionId + "\",\"evidence\":\"修复照片\"," +
                        "\"conclusion\":\"已修复\"}"));
        JsonNode releasedSnapshot = okData(
                getJson(RESTRICTIONS + "?roomId=B2-A302&layoutVersion=1", SERVICE_D_TOKEN));
        long releaseSyncMs = Duration.between(repairRequestAt, Instant.now()).toMillis();
        assertEquals(0, releasedSnapshot.get("items").size());
        assertEquals(2L, releasedSnapshot.get("snapshotVersion").asLong());
        Map<String, Object> repairRow = new LinkedHashMap<>();
        repairRow.put("phase", "REPAIR_RELEASE");
        repairRow.put("repairRequestAt", repairRequestAt.toString());
        repairRow.put("observedSnapshotAt", Instant.now().toString());
        repairRow.put("syncLatencyMs", releaseSyncMs);
        repairRow.put("snapshotVersion", releasedSnapshot.get("snapshotVersion").asLong());
        repairRow.put("restrictedItems", releasedSnapshot.get("items").size());
        repairRow.put("withinThreeSeconds", releaseSyncMs <= MAX_SYNC_MS);
        rows.add(repairRow);
        assertTrue(releaseSyncMs <= MAX_SYNC_MS);

        List<Map<String, Object>> outbox = jdbcTemplate.queryForList(
                "SELECT event_type, aggregate_version, payload FROM outbox_event ORDER BY created_at ASC, event_id " +
                        "ASC");
        assertEquals(2, outbox.size());
        JsonNode releasePayload = objectMapper.readTree(outbox.get(1).get("payload").toString()).get("payload");
        assertEquals(false, releasePayload.get("restricted").asBoolean());
        assertEquals(2L, releasePayload.get("snapshotVersion").asLong());
        assertEquals(2, outbox.get(1).get("aggregate_version") instanceof Number n ? n.intValue() : -1);

        Map<String, Object> report = new LinkedHashMap<>();
        report.put("testId", "TN-E-004");
        report.put("thresholdMs", MAX_SYNC_MS);
        report.put("cycles", rows);
        report.put("allWithinThreshold", rows.stream().allMatch(r -> Boolean.TRUE.equals(r.get("withinThreeSeconds"))));
        report.put("elapsedTotalMs", (System.nanoTime() - cycleStart) / 1_000_000L);
        report.put("outboxCount", outbox.size());
        report.put("generatedAt", Instant.now().toString());
        Path dir = Path.of(System.getProperty("nfr.evidence.dir", "target/nfr-evidence"));
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("tn-e-004.json"),
                objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(report));
        log.info("TN-E-004 effectiveMs={} releaseMs={}", effectiveSyncMs, releaseSyncMs);
    }
}
