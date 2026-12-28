package cn.edu.cumt.campus.resource;

import cn.edu.cumt.campus.resource.infrastructure.config.ResourceProperties;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.BuildingEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.ClassroomEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.CollectionTaskEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.NoticeEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.NoticeScopeStateEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.OpeningRuleEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.BuildingRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.ClassroomRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.CollectionTaskRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.IdempotencyRecordRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.NoticeDetailRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.NoticeErrorHandoverRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.NoticeRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.NoticeScopeStateRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.OpeningRuleRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.OutboxEventRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.ResourceAuditLogRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.RoomSlotEligibilityRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.SeatLayoutRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.SeatPositionRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.SourceFileRepository;
import cn.edu.cumt.campus.resource.infrastructure.security.JwtJwksVerifier;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.security.interfaces.RSAPublicKey;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 面向模块 E（FR-E-009）的只读健康巡检接口集成测试（A-API-29 ~ A-API-30）。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@DisplayName("FR-E-009 模块 A 健康巡检只读接口集成测试")
class ResourceHealthPatrolIntegrationTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 28);
    private static final LocalDate YESTERDAY = LocalDate.of(2026, 12, 27);
    private static final String SERVICE_E_HEADER = "Bearer service-e-token";
    private static final List<String> NON_E_TOKENS = List.of(
            "student-token",
            "admin-token",
            "collector-token",
            "service-b-token",
            "service-c-token",
            "service-d-token"
    );

    @Autowired private MockMvc mockMvc;
    @Autowired private BuildingRepository buildingRepository;
    @Autowired private ClassroomRepository classroomRepository;
    @Autowired private SeatLayoutRepository seatLayoutRepository;
    @Autowired private SeatPositionRepository seatPositionRepository;
    @Autowired private OpeningRuleRepository openingRuleRepository;
    @Autowired private NoticeRepository noticeRepository;
    @Autowired private NoticeDetailRepository detailRepository;
    @Autowired private SourceFileRepository sourceFileRepository;
    @Autowired private NoticeScopeStateRepository scopeStateRepository;
    @Autowired private RoomSlotEligibilityRepository eligibilityRepository;
    @Autowired private CollectionTaskRepository taskRepository;
    @Autowired private NoticeErrorHandoverRepository handoverRepository;
    @Autowired private OutboxEventRepository outboxEventRepository;
    @Autowired private IdempotencyRecordRepository idempotencyRecordRepository;
    @Autowired private ResourceAuditLogRepository auditLogRepository;

    @BeforeEach
    void setUp() {
        handoverRepository.deleteAll();
        eligibilityRepository.deleteAll();
        scopeStateRepository.deleteAll();
        detailRepository.deleteAll();
        sourceFileRepository.deleteAll();
        noticeRepository.deleteAll();
        taskRepository.deleteAll();
        outboxEventRepository.deleteAll();
        idempotencyRecordRepository.deleteAll();
        auditLogRepository.deleteAll();
        seatPositionRepository.deleteAll();
        seatLayoutRepository.deleteAll();
        classroomRepository.deleteAll();
        buildingRepository.deleteAll();
        openingRuleRepository.deleteAll();

        OpeningRuleEntity rule = new OpeningRuleEntity();
        rule.setRuleVersion("RULE-2026-V1.0");
        rule.setVersionSeq(1);
        rule.setCurrent(true);
        rule.setSlotMappingJson("{}");
        rule.setValidityPolicyJson("{}");
        rule.setDisablePolicyJson("{}");
        rule.setChangeReason("init");
        rule.setCreatedBy("admin-resource-01");
        openingRuleRepository.save(rule);

        saveBuilding("B1", "博学楼1号楼", "博1", true);
        saveBuilding("B2", "博学楼2号楼", "博2", true);
        saveBuilding("B9", "停用测试楼", "博9", false);

        saveRoom("B1-A101", "B1", (short) 1, "A101", "博1-A101", true);
        saveRoom("B2-B204", "B2", (short) 2, "B204", "博2-B204", true);
        saveRoom("B2-DISABLED", "B2", (short) 2, "D201", "博2-D201", false);
        saveRoom("B9-A101", "B9", (short) 1, "A101", "博9-A101", true);
    }

    @Test
    @DisplayName("TC-HP-01 FR-E-009 鉴权隔离：未认证返回401，非SERVICE_E角色返回403，仅SERVICE_E放行")
    void authIsolationOnlyServiceEAllowed() throws Exception {
        for (String endpoint : List.of(
                "/api/v1/resource/health/notices",
                "/api/v1/resource/health/collection-tasks")) {
            mockMvc.perform(get(endpoint))
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.code").value(40101));

            mockMvc.perform(get(endpoint).header("Authorization", "Bearer invalid-xyz"))
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.code").value(40101));

            for (String token : NON_E_TOKENS) {
                mockMvc.perform(get(endpoint).header("Authorization", "Bearer " + token))
                        .andExpect(status().isForbidden())
                        .andExpect(jsonPath("$.code").value(40301));
            }

            mockMvc.perform(get(endpoint).header("Authorization", SERVICE_E_HEADER))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.code").value(0))
                    .andExpect(jsonPath("$.data.checkedAt").isNotEmpty());
        }
    }

    @Test
    @DisplayName("TC-HP-02 FR-E-009 JWKS服务令牌映射：governance-service映射为SERVICE_E")
    void jwksMapsGovernanceServiceToServiceE() throws Exception {
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("RSA");
        kpg.initialize(2048);
        KeyPair keyPair = kpg.generateKeyPair();
        RSAPublicKey pub = (RSAPublicKey) keyPair.getPublic();
        Base64.Encoder b64u = Base64.getUrlEncoder().withoutPadding();
        String jwksJson = "{\"keys\":[{\"kty\":\"RSA\",\"use\":\"sig\",\"alg\":\"RS256\","
                + "\"kid\":\"k-hp-1\",\"n\":\"" + b64u.encodeToString(unsignedBytes(pub.getModulus()))
                + "\",\"e\":\"" + b64u.encodeToString(unsignedBytes(pub.getPublicExponent())) + "\"}]}";

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/v1/auth/jwks", exchange -> {
            byte[] bytes = jwksJson.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        try {
            ResourceProperties props = new ResourceProperties();
            props.getAuth().setJwksUri("http://127.0.0.1:" + server.getAddress().getPort()
                    + "/api/v1/auth/jwks");
            props.getAuth().setIssuer("campus-auth");
            props.getAuth().setAudience("resource-service");
            Instant fixedNow = Instant.parse("2026-12-28T04:00:00Z");
            JwtJwksVerifier verifier = new JwtJwksVerifier(
                    props, new ObjectMapper(), Clock.fixed(fixedNow, ZoneOffset.UTC));

            String header = b64u.encodeToString(
                    "{\"alg\":\"RS256\",\"kid\":\"k-hp-1\"}".getBytes(StandardCharsets.UTF_8));
            String payload = b64u.encodeToString((
                    "{\"iss\":\"campus-auth\",\"aud\":[\"resource-service\"],"
                            + "\"sub\":\"governance-service\",\"clientId\":\"governance-service\","
                            + "\"iat\":" + fixedNow.getEpochSecond()
                            + ",\"exp\":" + fixedNow.plusSeconds(600).getEpochSecond() + "}"
            ).getBytes(StandardCharsets.UTF_8));
            String signingInput = header + "." + payload;
            Signature sig = Signature.getInstance("SHA256withRSA");
            sig.initSign(keyPair.getPrivate());
            sig.update(signingInput.getBytes(StandardCharsets.US_ASCII));
            String jwt = signingInput + "." + b64u.encodeToString(sig.sign());

            Optional<JwtJwksVerifier.VerifiedClaims> claims = verifier.verify(jwt);
            assertThat(claims).isPresent();
            assertThat(claims.get().role()).isEqualTo("SERVICE_E");
            assertThat(claims.get().roles()).containsExactly("SERVICE_E");
        } finally {
            server.stop(0);
        }
    }

    @Test
    @DisplayName("TC-HP-03 FR-E-009 公告健康状态：覆盖HEALTHY/EXPIRED/MISSING/SOURCE_UNAVAILABLE及脱敏")
    void noticeHealthCoversAllStatesAndRedactsFields() throws Exception {
        Instant now = Instant.now();
        NoticeEntity healthy = saveNotice("N-HEALTHY", "NV-1", "B1", TODAY, "3-4", "PUBLISHED",
                now.minus(1, ChronoUnit.HOURS), now.plus(2, ChronoUnit.HOURS),
                "内部备注禁止外泄", "admin-secret-01");
        saveScopeState("B1", TODAY, "3-4", healthy.getNoticeId(), healthy.getNoticeVersion(),
                "VALID", healthy.getValidFrom(), healthy.getValidTo());

        NoticeEntity expired = saveNotice("N-EXPIRED", "NV-OLD", "B2", TODAY, "3-4", "PUBLISHED",
                now.minus(5, ChronoUnit.HOURS), now.minus(1, ChronoUnit.HOURS),
                "过期内部备注", "admin-secret-02");
        saveScopeState("B2", TODAY, "3-4", expired.getNoticeId(), expired.getNoticeVersion(),
                "VALID", expired.getValidFrom(), expired.getValidTo());

        saveNotice("N-PEND", null, "B1", TODAY, "5-6", "PENDING_REVIEW",
                now.minus(30, ChronoUnit.MINUTES), now.plus(3, ChronoUnit.HOURS),
                "待审内部备注", "admin-secret-03");

        saveScopeState("B2", TODAY, "5-6", null, null, "SOURCE_UNAVAILABLE", null, null);

        MvcResult result = mockMvc.perform(get("/api/v1/resource/health/notices")
                        .param("date", TODAY.toString())
                        .param("slot", "S3")
                        .header("Authorization", SERVICE_E_HEADER))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(2))
                .andExpect(jsonPath("$.data.items[0].roomId").value("B1-A101"))
                .andExpect(jsonPath("$.data.items[0].healthStatus").value("HEALTHY"))
                .andExpect(jsonPath("$.data.items[0].hasValidNotice").value(true))
                .andExpect(jsonPath("$.data.items[0].expired").value(false))
                .andExpect(jsonPath("$.data.items[0].noticeVersion").value("NV-1"))
                .andExpect(jsonPath("$.data.items[1].roomId").value("B2-B204"))
                .andExpect(jsonPath("$.data.items[1].healthStatus").value("NOTICE_EXPIRED"))
                .andExpect(jsonPath("$.data.items[1].hasValidNotice").value(false))
                .andExpect(jsonPath("$.data.items[1].expired").value(true))
                .andExpect(jsonPath("$.data.items[1].sourceStatus").value("EXPIRED"))
                .andExpect(jsonPath("$.data.items[1].noticeVersion").value("NV-OLD"))
                .andReturn();

        String s3Body = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(s3Body).doesNotContain("内部备注", "admin-secret", "reviewRemark", "reviewedBy");

        mockMvc.perform(get("/api/v1/resource/health/notices")
                        .param("date", TODAY.toString())
                        .param("slot", "5-6")
                        .header("Authorization", SERVICE_E_HEADER))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].roomId").value("B1-A101"))
                .andExpect(jsonPath("$.data.items[0].healthStatus").value("NOTICE_MISSING"))
                .andExpect(jsonPath("$.data.items[0].reason").value("存在待审核公告，尚未发布"))
                .andExpect(jsonPath("$.data.items[1].roomId").value("B2-B204"))
                .andExpect(jsonPath("$.data.items[1].healthStatus").value("SOURCE_UNAVAILABLE"))
                .andExpect(jsonPath("$.data.items[1].hasValidNotice").value(false));
    }

    @Test
    @DisplayName("TC-HP-04 FR-E-009 公告恢复：过期后发布新有效公告立即恢复为HEALTHY")
    void noticeHealthRecoversAfterPublishingValidNotice() throws Exception {
        Instant now = Instant.now();
        NoticeEntity oldNotice = saveNotice("N-OLD", "NV-1", "B2", TODAY, "3-4", "PUBLISHED",
                now.minus(4, ChronoUnit.HOURS), now.minus(1, ChronoUnit.HOURS), null, "admin-01");
        NoticeScopeStateEntity state = saveScopeState("B2", TODAY, "3-4",
                oldNotice.getNoticeId(), "NV-1", "VALID",
                oldNotice.getValidFrom(), oldNotice.getValidTo());

        mockMvc.perform(get("/api/v1/resource/health/notices")
                        .param("date", TODAY.toString())
                        .param("slot", "S4")
                        .param("roomId", "B2-B204")
                        .header("Authorization", SERVICE_E_HEADER))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].healthStatus").value("NOTICE_EXPIRED"));

        NoticeEntity recovered = saveNotice("N-NEW", "NV-2", "B2", TODAY, "3-4", "PUBLISHED",
                now.minus(5, ChronoUnit.MINUTES), now.plus(2, ChronoUnit.HOURS), null, "admin-01");
        state.setActiveNoticeId(recovered.getNoticeId());
        state.setActiveNoticeVersion("NV-2");
        state.setActiveValidFrom(recovered.getValidFrom());
        state.setActiveValidTo(recovered.getValidTo());
        state.setSourceStatus("VALID");
        state.setUpdatedAt(now);
        scopeStateRepository.save(state);

        mockMvc.perform(get("/api/v1/resource/health/notices")
                        .param("date", TODAY.toString())
                        .param("slot", "S4")
                        .param("roomId", "B2-B204")
                        .header("Authorization", SERVICE_E_HEADER))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].healthStatus").value("HEALTHY"))
                .andExpect(jsonPath("$.data.items[0].hasValidNotice").value(true))
                .andExpect(jsonPath("$.data.items[0].expired").value(false))
                .andExpect(jsonPath("$.data.items[0].noticeVersion").value("NV-2"));
    }

    @Test
    @DisplayName("TC-HP-05 FR-E-009 公告筛选与分页：缺省slot返回多双节段且排除停用楼栋与教室")
    void noticeHealthFiltersAndExcludesDisabled() throws Exception {
        mockMvc.perform(get("/api/v1/resource/health/notices")
                        .param("date", TODAY.toString())
                        .param("buildingId", "B2")
                        .param("page", "1")
                        .param("pageSize", "3")
                        .header("Authorization", SERVICE_E_HEADER))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(5))
                .andExpect(jsonPath("$.data.items.length()").value(3))
                .andExpect(jsonPath("$.data.items[0].roomId").value("B2-B204"))
                .andExpect(jsonPath("$.data.items[0].periodPair").value("1-2"))
                .andExpect(jsonPath("$.data.items[1].periodPair").value("3-4"));

        mockMvc.perform(get("/api/v1/resource/health/notices")
                        .param("date", TODAY.toString())
                        .param("buildingId", "B9")
                        .header("Authorization", SERVICE_E_HEADER))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(0));
    }

    @Test
    @DisplayName("TC-HP-06 FR-E-009 采集任务状态映射与脱敏：覆盖四态及错误文本敏感信息清洗")
    void collectionTaskHealthMapsStatesAndSanitizesErrors() throws Exception {
        Instant base = Instant.parse("2026-12-28T02:00:00Z");
        saveTask("T-OK", "R1", TODAY, "B1", "1-2", "PARSED",
                null, null, "idem-secret-1", base, base.plusSeconds(10), base.plusSeconds(20));
        saveTask("T-FF", "R2", TODAY, "B1", "3-4", "FETCH_FAILED",
                "CUSTOM_ERR",
                "抓取失败 https://jwxt.cumt.edu.cn/x?a=1 Bearer secret123 /data/collector/f.xlsx",
                "idem-secret-2", base, base.plusSeconds(30), null);
        saveTask("T-UF", "R3", TODAY, "B2", "3-4", "UPLOAD_FAILED",
                "UPLOAD_TIMEOUT", "raw secret cookie=abc",
                "idem-secret-3", base, base.plusSeconds(40), base.plusSeconds(50));
        saveTask("T-RUN", "R4", TODAY, "B2", "5-6", "FETCH_RETRYING",
                null, null, "idem-secret-4", base, null, null);

        MvcResult result = mockMvc.perform(get("/api/v1/resource/health/collection-tasks")
                        .param("date", TODAY.toString())
                        .header("Authorization", SERVICE_E_HEADER))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(4))
                .andReturn();

        String body = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(body).doesNotContain(
                "idem-secret", "uploadIdempotencyKey", "https://", "secret123",
                "/data/collector", "cookie=abc", "Bearer");
        assertThat(body).contains("COLLECTION_FAILED", "UPLOAD_TIMEOUT", "采集文件上传超时", "抓取失败");
    }

    @Test
    @DisplayName("TC-HP-07 FR-E-009 采集任务恢复：latestOnly先取最新再按status过滤")
    void collectionTaskRecoveryRespectsLatestOnlyBeforeStatusFilter() throws Exception {
        Instant base = Instant.parse("2026-12-28T01:00:00Z");
        saveTask("T-OLD-OK", "R0", YESTERDAY, "B1", "3-4", "UPLOADED",
                null, null, "k0", base.minus(1, ChronoUnit.DAYS), base, base.minus(23, ChronoUnit.HOURS));
        saveTask("T-FAIL", "R1", TODAY, "B1", "3-4", "FETCH_FAILED",
                "JWXT_TIMEOUT", "timeout", "k1", base, base.plusSeconds(30), null);
        saveTask("T-RECOVER", "R2", TODAY, "B1", "3-4", "PARSED",
                null, null, "k2", base.plusSeconds(60), base.plusSeconds(70), base.plusSeconds(90));

        mockMvc.perform(get("/api/v1/resource/health/collection-tasks")
                        .param("date", TODAY.toString())
                        .param("status", "FETCH_FAILED")
                        .header("Authorization", SERVICE_E_HEADER))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(0));

        mockMvc.perform(get("/api/v1/resource/health/collection-tasks")
                        .param("date", TODAY.toString())
                        .header("Authorization", SERVICE_E_HEADER))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].taskId").value("T-RECOVER"))
                .andExpect(jsonPath("$.data.items[0].status").value("SUCCESS"))
                .andExpect(jsonPath("$.data.items[0].healthStatus").value("HEALTHY"))
                .andExpect(jsonPath("$.data.items[0].errorCode").doesNotExist())
                .andExpect(jsonPath("$.data.items[0].errorReason").doesNotExist())
                .andExpect(jsonPath("$.data.items[0].completedAt").isNotEmpty())
                .andExpect(jsonPath("$.data.items[0].lastSuccessAt").isNotEmpty());

        mockMvc.perform(get("/api/v1/resource/health/collection-tasks")
                        .param("date", TODAY.toString())
                        .param("status", "FETCH_FAILED")
                        .param("latestOnly", "false")
                        .header("Authorization", SERVICE_E_HEADER))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].taskId").value("T-FAIL"))
                .andExpect(jsonPath("$.data.items[0].healthStatus").value("COLLECTION_FAILED"))
                .andExpect(jsonPath("$.data.items[0].errorReason").value("教务数据源请求超时"))
                .andExpect(jsonPath("$.data.items[0].lastSuccessAt").isNotEmpty());

        mockMvc.perform(get("/api/v1/resource/health/collection-tasks")
                        .param("from", YESTERDAY.toString())
                        .param("to", TODAY.toString())
                        .param("buildingId", "B1")
                        .header("Authorization", SERVICE_E_HEADER))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(2));
    }

    @Test
    @DisplayName("TC-HP-08 FR-E-009 参数校验：非法日期/区间/时段/状态/分页返回40001")
    void invalidParametersReturnBadRequest() throws Exception {
        mockMvc.perform(get("/api/v1/resource/health/notices")
                        .param("date", "2026-99-99")
                        .header("Authorization", SERVICE_E_HEADER))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));

        mockMvc.perform(get("/api/v1/resource/health/notices")
                        .param("slot", "INVALID")
                        .header("Authorization", SERVICE_E_HEADER))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));

        mockMvc.perform(get("/api/v1/resource/health/collection-tasks")
                        .param("from", TODAY.toString())
                        .param("to", YESTERDAY.toString())
                        .header("Authorization", SERVICE_E_HEADER))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));

        mockMvc.perform(get("/api/v1/resource/health/collection-tasks")
                        .param("status", "UNKNOWN")
                        .header("Authorization", SERVICE_E_HEADER))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));

        mockMvc.perform(get("/api/v1/resource/health/collection-tasks")
                        .param("pageSize", "101")
                        .header("Authorization", SERVICE_E_HEADER))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));

        mockMvc.perform(get("/api/v1/resource/health/notices")
                        .param("slot", "11-12")
                        .header("Authorization", SERVICE_E_HEADER))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));

        mockMvc.perform(get("/api/v1/resource/health/collection-tasks")
                        .param("page", "0")
                        .header("Authorization", SERVICE_E_HEADER))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));

        mockMvc.perform(get("/api/v1/resource/health/collection-tasks")
                        .param("pageSize", "0")
                        .header("Authorization", SERVICE_E_HEADER))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));
    }

    @Test
    @DisplayName("TC-HP-10 FR-E-009 沿用历史公告：DB HISTORY_REUSED原样透出并附带沿用历史原因")
    void noticeHealthPreservesHistoryReusedStatus() throws Exception {
        Instant now = Instant.now();
        NoticeEntity reused = saveNotice("N-REUSED", "NV-HIST", "B1", TODAY, "3-4", "PUBLISHED",
                now.minus(1, ChronoUnit.HOURS), now.plus(2, ChronoUnit.HOURS), null, "admin-01");
        saveScopeState("B1", TODAY, "3-4", reused.getNoticeId(), reused.getNoticeVersion(),
                "HISTORY_REUSED", reused.getValidFrom(), reused.getValidTo());

        mockMvc.perform(get("/api/v1/resource/health/notices")
                        .param("date", TODAY.toString())
                        .param("slot", "S3")
                        .param("roomId", "B1-A101")
                        .header("Authorization", SERVICE_E_HEADER))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].healthStatus").value("HEALTHY"))
                .andExpect(jsonPath("$.data.items[0].hasValidNotice").value(true))
                .andExpect(jsonPath("$.data.items[0].expired").value(false))
                .andExpect(jsonPath("$.data.items[0].sourceStatus").value("HISTORY_REUSED"))
                .andExpect(jsonPath("$.data.items[0].reason").value("沿用历史有效公告"))
                .andExpect(jsonPath("$.data.items[0].lastValidAt").isNotEmpty());
    }

    @Test
    @DisplayName("TC-HP-09 FR-E-009 严格只读零写入：轮询巡检接口不写审计/Outbox/幂等表")
    void readOnlyZeroWrites() throws Exception {
        long noticesBefore = noticeRepository.count();
        long tasksBefore = taskRepository.count();
        long auditsBefore = auditLogRepository.count();
        long outboxBefore = outboxEventRepository.count();
        long idemBefore = idempotencyRecordRepository.count();

        mockMvc.perform(get("/api/v1/resource/health/notices")
                        .header("Authorization", SERVICE_E_HEADER))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/resource/health/collection-tasks")
                        .header("Authorization", SERVICE_E_HEADER))
                .andExpect(status().isOk());

        assertThat(noticeRepository.count()).isEqualTo(noticesBefore);
        assertThat(taskRepository.count()).isEqualTo(tasksBefore);
        assertThat(auditLogRepository.count()).isEqualTo(auditsBefore);
        assertThat(outboxEventRepository.count()).isEqualTo(outboxBefore);
        assertThat(idempotencyRecordRepository.count()).isEqualTo(idemBefore);
    }

    private void saveBuilding(String id, String name, String code, boolean enabled) {
        BuildingEntity b = new BuildingEntity();
        b.setBuildingId(id);
        b.setBuildingName(name);
        b.setAcademicBuildingCode(code);
        b.setBuildingType("TEACHING");
        b.setCampus("南湖校区");
        b.setEnabled(enabled);
        buildingRepository.save(b);
    }

    private void saveRoom(String roomId, String buildingId, short floorNo,
                          String roomNo, String venueName, boolean enabled) {
        ClassroomEntity r = new ClassroomEntity();
        r.setRoomId(roomId);
        r.setBuildingId(buildingId);
        r.setFloorNo(floorNo);
        r.setRoomNo(roomNo);
        r.setAcademicVenueName(venueName);
        r.setVenueCategory("公用多媒体");
        r.setEnabled(enabled);
        classroomRepository.save(r);
    }

    private NoticeEntity saveNotice(String noticeId, String version, String buildingId,
                                    LocalDate date, String periodPair, String status,
                                    Instant validFrom, Instant validTo,
                                    String remark, String reviewer) {
        NoticeEntity n = new NoticeEntity();
        n.setNoticeId(noticeId);
        n.setNoticeVersion(version);
        n.setTaskId("task-" + noticeId);
        n.setRoundId("round-1");
        n.setSourceType("ACADEMIC_EXCEL");
        n.setCampus("南湖校区");
        n.setBuildingId(buildingId);
        n.setVenueCategory("公用多媒体");
        n.setTargetDate(date);
        n.setPeriodPair(periodPair);
        n.setStatus(status);
        n.setCapturedAt(validFrom);
        n.setValidFrom(validFrom);
        n.setValidTo(validTo);
        n.setReviewDueAt(validTo);
        n.setReviewedBy(reviewer);
        n.setReviewedAt("PUBLISHED".equals(status) ? validFrom : null);
        n.setReviewRemark(remark);
        n.setContentSha256("0".repeat(64));
        n.setRuleVersion("RULE-2026-V1.0");
        n.setUpdatedAt(validFrom);
        return noticeRepository.save(n);
    }

    private NoticeScopeStateEntity saveScopeState(String buildingId, LocalDate date,
                                                  String periodPair, String noticeId,
                                                  String noticeVersion, String sourceStatus,
                                                  Instant validFrom, Instant validTo) {
        NoticeScopeStateEntity s = new NoticeScopeStateEntity();
        s.setCampus("南湖校区");
        s.setBuildingId(buildingId);
        s.setVenueCategory("公用多媒体");
        s.setTargetDate(date);
        s.setPeriodPair(periodPair);
        s.setActiveNoticeId(noticeId);
        s.setActiveNoticeVersion(noticeVersion);
        s.setActiveSourceType(noticeId != null ? "ACADEMIC_EXCEL" : null);
        s.setActiveValidFrom(validFrom);
        s.setActiveValidTo(validTo);
        s.setSourceStatus(sourceStatus);
        s.setUpdatedAt(Instant.now());
        return scopeStateRepository.save(s);
    }

    private void saveTask(String taskId, String roundId, LocalDate date, String buildingId,
                          String periodPair, String stage, String errorCode, String errorMsg,
                          String idemKey, Instant scheduledAt,
                          Instant fetchFinishedAt, Instant uploadFinishedAt) {
        CollectionTaskEntity t = new CollectionTaskEntity();
        t.setTaskId(taskId);
        t.setRoundId(roundId);
        t.setTriggerMode("SCHEDULED");
        t.setSourceType("ACADEMIC_EXCEL");
        t.setTargetDate(date);
        t.setTermCode("2026-1");
        t.setAcademicWeek(17);
        t.setWeekday(date.getDayOfWeek().getValue());
        t.setCampus("南湖校区");
        t.setBuildingId(buildingId);
        t.setVenueCategory("公用多媒体");
        t.setPeriodPair(periodPair);
        t.setStage(stage);
        t.setFallbackHandled(false);
        t.setFallbackStrategy("NONE");
        t.setLastErrorCode(errorCode);
        t.setLastErrorMsg(errorMsg);
        t.setUploadIdempotencyKey(idemKey);
        t.setScheduledAt(scheduledAt);
        t.setFetchFinishedAt(fetchFinishedAt);
        t.setUploadFinishedAt(uploadFinishedAt);
        Instant latest = uploadFinishedAt != null ? uploadFinishedAt
                : (fetchFinishedAt != null ? fetchFinishedAt : scheduledAt);
        t.setCreatedAt(scheduledAt);
        t.setUpdatedAt(latest);
        taskRepository.save(t);
    }

    private static byte[] unsignedBytes(java.math.BigInteger value) {
        byte[] bytes = value.toByteArray();
        if (bytes.length > 1 && bytes[0] == 0) {
            byte[] trimmed = new byte[bytes.length - 1];
            System.arraycopy(bytes, 1, trimmed, 0, trimmed.length);
            return trimmed;
        }
        return bytes;
    }
}
