package cn.edu.cumt.seatmap.acceptance;

import cn.edu.cumt.seatmap.api.FeedbackContextController;
import cn.edu.cumt.seatmap.application.FeedbackContextService;
import cn.edu.cumt.seatmap.application.FeedbackContextService.Acquired;
import cn.edu.cumt.seatmap.application.FeedbackContextService.Conflict;
import cn.edu.cumt.seatmap.application.FeedbackContextService.IssueRecord;
import cn.edu.cumt.seatmap.application.FeedbackContextService.IssueWriteResult;
import cn.edu.cumt.seatmap.application.FeedbackContextService.LayoutLookup;
import cn.edu.cumt.seatmap.application.FeedbackContextService.PageBinding;
import cn.edu.cumt.seatmap.application.FeedbackContextService.Replay;
import cn.edu.cumt.seatmap.application.FeedbackContextService.Reservation;
import cn.edu.cumt.seatmap.application.FeedbackContextService.Stored;
import cn.edu.cumt.seatmap.application.SeatMapQuery.Caller;
import cn.edu.cumt.seatmap.infrastructure.AesGcmFeedbackContextSigner;
import cn.edu.cumt.seatmap.infrastructure.JdbcFeedbackAudit;
import cn.edu.cumt.seatmap.infrastructure.JdbcFeedbackContextStore;
import cn.edu.cumt.seatmap.infrastructure.ResourceEligibilityClient;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.DataRetrievalFailureException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.support.TransactionTemplate;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** D-API-05 本地验收：页面/资格/布局复核、AEAD 上下文、幂等重放、拒绝审计与约束。 */
class FeedbackContextAcceptanceTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String TEST_KEY_TEXT = "0123456789abcdef0123456789abcdef";
    private static final String TEST_KEY = Base64.getEncoder()
            .encodeToString(TEST_KEY_TEXT.getBytes(StandardCharsets.US_ASCII));
    private static final String AAD = "campus-feedback-ctx/v1";
    private static final String ROOM = "B2-B203";
    private static final String PATH = "/api/v1/seatmap/rooms/{roomId}/feedback-contexts";
    private static final UUID TRACE = UUID.fromString("92256538-b4d3-4b36-a5af-770db548e126");
    private static final Instant NOW = Instant.parse("2026-12-16T02:30:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final String VALID_BODY = "{\"seatKey\":\"k_seat_a\",\"layoutVersion\":1}";
    private static final PageBinding DEFAULT_BINDING = new PageBinding(LocalDate.parse("2026-12-16"), "S3",
            "NTC-1", "RULE-1", 1L, "internal-a");

    private final String credential = UUID.randomUUID().toString();
    private JdbcTemplate jdbc;
    private FakeUpstream upstream;
    private TransactionTemplate transactions;
    private FakePages pages;
    private InMemoryIdempotency idempotency;
    private TestStore store;
    private MockMvc mvc;
    private Caller caller = new Caller("STUDENT", "stu-001", "session-a", true);

    @BeforeEach
    void setUp() throws IOException {
        var db = new DriverManagerDataSource("jdbc:h2:mem:feedback_" + UUID.randomUUID().toString()
                .replace("-", "") + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", "");
        jdbc = new JdbcTemplate(db);
        createSchema();
        seedCurrentLayout();
        transactions = new TransactionTemplate(new DataSourceTransactionManager(db));
        upstream = new FakeUpstream();
        var resource = new ResourceEligibilityClient(URI.create(upstream.baseUrl), Duration.ofSeconds(2),
                () -> credential);
        pages = new FakePages();
        idempotency = new InMemoryIdempotency();
        store = new TestStore(new JdbcFeedbackContextStore(jdbc, transactions));
        var service = new FeedbackContextService(resource, pages, store,
                new AesGcmFeedbackContextSigner(TEST_KEY), idempotency, new JdbcFeedbackAudit(jdbc, "test"), CLOCK);
        mvc = MockMvcBuilders.standaloneSetup(
                new FeedbackContextController((principal, roomId) -> caller, service)).build();
    }

    @AfterEach
    void tearDown() {
        if (upstream != null) {
            upstream.close();
        }
    }

    @Test
    void tcD005StudentReceivesSignedContextWithCurrentObservationAndAudit() throws Exception {
        var response = issue(TRACE.toString(), "page-0001", "idem-0001", "k_seat_a", 1);

        Decoded decoded = decodeSuccess(response, TRACE);
        String ctx = decoded.ctx();
        JsonNode claims = decoded.claims();
        assertThat(ctx).matches("v1\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+").hasSizeLessThanOrEqualTo(4096);
        assertThat(claims.size()).isEqualTo(12);
        Set<String> names = new HashSet<>();
        claims.fieldNames().forEachRemaining(names::add);
        assertThat(names).containsExactlyInAnyOrder("jti", "userId", "roomId", "posId", "layoutVersion",
                "observedAt", "source", "date", "slot", "aud", "iat", "exp");
        UUID jti = UUID.fromString(claims.path("jti").textValue());
        assertThat(claims.path("userId").textValue()).isEqualTo("stu-001");
        assertThat(claims.path("roomId").textValue()).isEqualTo(ROOM);
        assertThat(claims.path("posId").textValue()).isEqualTo("internal-a");
        assertThat(claims.path("layoutVersion").longValue()).isEqualTo(1L);
        assertThat(claims.path("observedAt").textValue()).isEqualTo("2026-12-16T02:29:00Z");
        assertThat(claims.path("source").textValue()).isEqualTo("LIVE");
        assertThat(claims.path("date").textValue()).isEqualTo("2026-12-16");
        assertThat(claims.path("slot").textValue()).isEqualTo("S3");
        assertThat(claims.path("aud").textValue()).isEqualTo("E");
        assertThat(claims.path("iat").longValue()).isEqualTo(NOW.getEpochSecond());
        assertThat(claims.path("exp").longValue()).isEqualTo(NOW.plusSeconds(600).getEpochSecond());
        assertThat(response.getContentAsString()).doesNotContain("internal-a").doesNotContain("k_seat_a");

        assertThat(pages.calls).isEqualTo(1);
        assertThat(pages.lastCaller).isEqualTo(new Caller("STUDENT", "stu-001", "session-a", true));
        assertThat(pages.lastRoomId).isEqualTo(ROOM);
        assertThat(pages.lastPageId).isEqualTo("page-0001");
        assertThat(pages.lastSeatKey).isEqualTo("k_seat_a");
        assertThat(pages.lastVersion).isEqualTo(1L);
        assertThat(store.readCalls).isEqualTo(1);
        assertThat(idempotency.reserveCalls).isEqualTo(1);
        assertThat(idempotency.completeCalls).isEqualTo(1);
        assertThat(idempotency.releaseCalls).isZero();
        assertThat(idempotency.completedCount()).isEqualTo(1);
        assertThat(idempotency.hasPending()).isFalse();
        assertThat(upstream.eligibilityCalls.get()).isEqualTo(1);
        assertThat(upstream.lastPath).isEqualTo("/api/v1/resource/rooms/" + ROOM + "/eligibility");
        String query = URLDecoder.decode(upstream.lastQuery, StandardCharsets.UTF_8);
        assertThat(query).contains("date=2026-12-16", "slot=S3");
        assertThat(upstream.lastAuthorization).isEqualTo("Bearer " + credential);
        assertThat(upstream.lastTrace).isEqualTo(TRACE.toString());

        IssueRow issue = issueRow(jti.toString());
        assertThat(issue.userId()).isEqualTo("stu-001");
        assertThat(issue.roomId()).isEqualTo(ROOM);
        assertThat(issue.layoutVersion()).isEqualTo(1);
        assertThat(issue.posId()).isEqualTo("internal-a");
        assertThat(issue.pageId()).isEqualTo("page-0001");
        assertThat(issue.observedAt()).isEqualTo(utc(Instant.parse("2026-12-16T02:29:00Z")));
        assertThat(issue.source()).isEqualTo("LIVE");
        assertThat(issue.issuedAt()).isEqualTo(utc(NOW));
        assertThat(issue.expiresAt()).isEqualTo(utc(NOW.plusSeconds(600)));
        assertThat(issue.revokedAt()).isNull();
        AuditRow audit = assertAudit(TRACE, "FEEDBACK_HANDOFF", "ISSUED", 0);
        assertThat(audit.role()).isEqualTo("STUDENT");
        assertThat(audit.ref()).isEqualTo("stu-001");
        assertThat(audit.roomId()).isEqualTo(ROOM);
        assertThat(audit.layoutVersion()).isEqualTo(1);
        assertThat(issueCount()).isEqualTo(1);
    }

    @Test
    void tcD005RecordIssueRechecksCurrentLayoutAndPositionAtomically() {
        var atomic = new JdbcFeedbackContextStore(jdbc, transactions);
        IssueRecord record = new IssueRecord(UUID.randomUUID().toString(), "stu-001", ROOM, 1, "internal-a",
                "page-atomic", null, null, NOW, NOW.plusSeconds(600));
        jdbc.update("INSERT INTO layout_projection (room_id, layout_version, capacity, published_at) VALUES (?, 2, 2, ?)",
                ROOM, utc(Instant.parse("2026-12-15T08:00:00Z")));
        jdbc.update("UPDATE layout_head SET layout_version = 2 WHERE room_id = ?", ROOM);
        assertThat(atomic.recordIssue(record)).isEqualTo(IssueWriteResult.LAYOUT_CONFLICT);
        assertThat(issueCount()).isZero();

        jdbc.update("UPDATE layout_head SET layout_version = 1 WHERE room_id = ?", ROOM);
        IssueRecord missing = new IssueRecord(UUID.randomUUID().toString(), "stu-001", ROOM, 1, "internal-missing",
                "page-atomic", null, null, NOW, NOW.plusSeconds(600));
        assertThat(atomic.recordIssue(missing)).isEqualTo(IssueWriteResult.LAYOUT_CONFLICT);
        assertThat(issueCount()).isZero();

        assertThat(atomic.recordIssue(record)).isEqualTo(IssueWriteResult.STORED);
        assertThat(issueCount()).isOne();
    }

    @Test
    void tcD005LayoutSwitchDuringWriteRejectsAndReleasesReservation() throws Exception {
        store.issueResult = IssueWriteResult.LAYOUT_CONFLICT;
        var response = issue(TRACE.toString(), "page-atomic", "idem-atomic", "k_seat_a", 1);
        assertError(response, 409, 40901, TRACE);
        assertAudit(TRACE, "SYNC_FAILED", "LAYOUT_CONFLICT", 40901);
        assertThat(store.issueCalls).isEqualTo(1);
        assertThat(issueCount()).isZero();
        assertThat(idempotency.hasPending()).isFalse();
        assertThat(idempotency.releaseCalls).isEqualTo(1);
    }

    @Test
    void tcD005ExpiredOrUnconfirmedObservationStillIssuesWithNullObservedAt() throws Exception {
        Instant stale = NOW.minusSeconds(120);
        jdbc.update("""
                UPDATE seat_display_state SET capture_time = ?, publish_time = ?, last_valid_capture_time = ?
                 WHERE room_id = ? AND layout_version = 1 AND pos_id = 'internal-a'
                """, utc(stale), utc(stale), utc(stale), ROOM);
        var expired = issue(TRACE.toString(), "page-0002", "idem-expired", "k_seat_a", 1);
        Decoded first = decodeSuccess(expired, TRACE);
        assertThat(first.claims().has("observedAt")).isTrue();
        assertThat(first.claims().path("observedAt").isNull()).isTrue();
        assertThat(first.claims().has("source")).isTrue();
        assertThat(first.claims().path("source").isNull()).isTrue();
        IssueRow firstRow = issueRow(first.claims().path("jti").textValue());
        assertThat(firstRow.observedAt()).isNull();
        assertThat(firstRow.source()).isNull();
        assertThat(firstRow.issuedAt()).isEqualTo(utc(NOW));
        assertThat(firstRow.expiresAt()).isEqualTo(utc(NOW.plusSeconds(600)));
        assertAudit(TRACE, "FEEDBACK_HANDOFF", "ISSUED", 0);

        jdbc.update("""
                UPDATE seat_display_state SET display_state = 'UNCONFIRMED', valid = FALSE, source = NULL,
                  camera_id = NULL, session_id = NULL, capture_time = NULL, publish_time = NULL,
                  last_valid_capture_time = NULL, invalid_type = NULL, signal_at = NULL
                 WHERE room_id = ? AND layout_version = 1 AND pos_id = 'internal-a'
                """, ROOM);
        UUID secondTrace = UUID.fromString("22222222-3333-4444-8555-666666666666");
        var unconfirmed = issue(secondTrace.toString(), "page-0002", "idem-unconfirmed", "k_seat_a", 1);
        Decoded second = decodeSuccess(unconfirmed, secondTrace);
        assertThat(second.claims().has("observedAt")).isTrue();
        assertThat(second.claims().path("observedAt").isNull()).isTrue();
        assertThat(second.claims().path("source").isNull()).isTrue();
        IssueRow secondRow = issueRow(second.claims().path("jti").textValue());
        assertThat(secondRow.observedAt()).isNull();
        assertThat(secondRow.source()).isNull();
        assertAudit(secondTrace, "FEEDBACK_HANDOFF", "ISSUED", 0);
        assertThat(issueCount()).isEqualTo(2);
        assertThat(upstream.eligibilityCalls.get()).isEqualTo(2);
    }

    @Test
    void tcD005IdempotentReplayReturnsSameContextAndChangedDigestConflicts() throws Exception {
        UUID firstTrace = TRACE;
        UUID secondTrace = UUID.fromString("33333333-4444-4555-8666-777777777777");
        UUID thirdTrace = UUID.fromString("44444444-5555-4666-8777-888888888888");
        var first = issue(firstTrace.toString(), "page-0003", "idem-replay", "k_seat_a", 1);
        Decoded one = decodeSuccess(first, firstTrace);
        var second = issue(secondTrace.toString(), "page-0003", "idem-replay", "k_seat_a", 1);
        Decoded two = decodeSuccess(second, secondTrace);

        assertThat(two.ctx()).isEqualTo(one.ctx());
        assertThat(two.expiresAt().toInstant()).isEqualTo(one.expiresAt().toInstant());
        assertThat(two.claims()).isEqualTo(one.claims());
        assertThat(upstream.eligibilityCalls.get()).isEqualTo(1);
        assertThat(pages.calls).isEqualTo(1);
        assertThat(store.readCalls).isEqualTo(1);
        assertThat(idempotency.reserveCalls).isEqualTo(2);
        assertThat(idempotency.completeCalls).isEqualTo(1);
        assertThat(idempotency.releaseCalls).isZero();
        assertThat(issueCount()).isEqualTo(1);
        assertAudit(firstTrace, "FEEDBACK_HANDOFF", "ISSUED", 0);
        AuditRow replayAudit = assertAudit(secondTrace, "FEEDBACK_HANDOFF", "IDEMPOTENT_REPLAY", 0);
        assertThat(replayAudit.layoutVersion()).isEqualTo(1);

        var conflict = issue(thirdTrace.toString(), "page-0003", "idem-replay", "k_seat_b", 1);
        assertError(conflict, 409, 40901, thirdTrace);
        AuditRow conflictAudit = assertAudit(thirdTrace, "ACCESS_DENIED", "IDEMPOTENCY_CONFLICT", 40901);
        assertThat(conflictAudit.layoutVersion()).isEqualTo(1);
        assertThat(upstream.eligibilityCalls.get()).isEqualTo(1);
        assertThat(pages.calls).isEqualTo(1);
        assertThat(store.readCalls).isEqualTo(1);
        assertThat(issueCount()).isEqualTo(1);
        assertThat(idempotency.reserveCalls).isEqualTo(3);
        assertThat(idempotency.hasPending()).isFalse();
    }

    @Test
    void tcD005MissingOrStalePageMappingRejects40901AndReleasesReservation() throws Exception {
        pages.binding = null;
        var missing = issue(TRACE.toString(), "page-missing", "idem-page-1", "k_seat_a", 1);
        assertError(missing, 409, 40901, TRACE);
        assertAudit(TRACE, "ACCESS_DENIED", "PAGE_CONFLICT", 40901);
        assertThat(upstream.eligibilityCalls.get()).isZero();
        assertThat(store.readCalls).isZero();
        assertThat(issueCount()).isZero();
        assertThat(idempotency.hasPending()).isFalse();
        assertThat(idempotency.releaseCalls).isEqualTo(1);

        pages.binding = new PageBinding(LocalDate.parse("2026-12-16"), "S3", "NTC-1", "RULE-1", 2L, "internal-a");
        UUID staleTrace = UUID.fromString("55555555-6666-4777-8888-999999999999");
        var stale = issue(staleTrace.toString(), "page-stale", "idem-page-2", "k_seat_a", 1);
        assertError(stale, 409, 40901, staleTrace);
        AuditRow staleAudit = assertAudit(staleTrace, "ACCESS_DENIED", "PAGE_CONFLICT", 40901);
        assertThat(staleAudit.layoutVersion()).isEqualTo(1);
        assertThat(upstream.eligibilityCalls.get()).isZero();
        assertThat(store.readCalls).isZero();
        assertThat(issueCount()).isZero();
        assertThat(idempotency.hasPending()).isFalse();
        assertThat(idempotency.releaseCalls).isEqualTo(2);
    }

    @Test
    void tcD005NoticeOrRuleMismatchRejects40901BeforeLayoutRead() throws Exception {
        pages.binding = new PageBinding(LocalDate.parse("2026-12-16"), "S3", "NTC-OLD", "RULE-1", 1L, "internal-a");
        var notice = issue(TRACE.toString(), "page-notice", "idem-notice", "k_seat_a", 1);
        assertError(notice, 409, 40901, TRACE);
        assertAudit(TRACE, "ACCESS_DENIED", "PAGE_CONFLICT", 40901);
        assertThat(upstream.eligibilityCalls.get()).isEqualTo(1);
        assertThat(store.readCalls).isZero();
        assertThat(issueCount()).isZero();
        assertThat(idempotency.hasPending()).isFalse();
        assertThat(idempotency.releaseCalls).isEqualTo(1);

        pages.binding = new PageBinding(LocalDate.parse("2026-12-16"), "S3", "NTC-1", "RULE-OLD", 1L, "internal-a");
        UUID ruleTrace = UUID.fromString("66666666-7777-4888-8999-aaaaaaaaaaaa");
        var rule = issue(ruleTrace.toString(), "page-notice", "idem-rule", "k_seat_a", 1);
        assertError(rule, 409, 40901, ruleTrace);
        assertAudit(ruleTrace, "ACCESS_DENIED", "PAGE_CONFLICT", 40901);
        assertThat(upstream.eligibilityCalls.get()).isEqualTo(2);
        assertThat(store.readCalls).isZero();
        assertThat(issueCount()).isZero();
        assertThat(idempotency.hasPending()).isFalse();
        assertThat(idempotency.releaseCalls).isEqualTo(2);
    }

    @Test
    void tcD005UnavailableEligibilityRejects40302WithoutLayoutRead() throws Exception {
        upstream.eligibility = "UNAVAILABLE";
        var denied = issue(TRACE.toString(), "page-room", "idem-room-1", "k_seat_a", 1);
        assertError(denied, 403, 40302, TRACE);
        AuditRow audit = assertAudit(TRACE, "ACCESS_DENIED", "ROOM_UNAVAILABLE", 40302);
        assertThat(audit.layoutVersion()).isEqualTo(1);
        assertThat(upstream.eligibilityCalls.get()).isEqualTo(1);
        assertThat(store.readCalls).isZero();
        assertThat(issueCount()).isZero();
        assertThat(idempotency.hasPending()).isFalse();
        assertThat(idempotency.releaseCalls).isEqualTo(1);

        upstream.eligibility = "AVAILABLE";
        upstream.reply404 = true;
        UUID missingTrace = UUID.fromString("77777777-8888-4999-8aaa-bbbbbbbbbbbb");
        var missing = issue(missingTrace.toString(), "page-room", "idem-room-2", "k_seat_a", 1);
        assertError(missing, 403, 40302, missingTrace);
        assertAudit(missingTrace, "ACCESS_DENIED", "ROOM_UNAVAILABLE", 40302);
        assertThat(upstream.eligibilityCalls.get()).isEqualTo(2);
        assertThat(store.readCalls).isZero();
        assertThat(issueCount()).isZero();
        assertThat(idempotency.hasPending()).isFalse();
        assertThat(idempotency.releaseCalls).isEqualTo(2);
    }

    @Test
    void tcD005MissingHeadStaleVersionOrMissingPositionAreRejectedBeforeIssuing() throws Exception {
        jdbc.update("DELETE FROM layout_head WHERE room_id = ?", ROOM);
        var missing = issue(TRACE.toString(), "page-layout", "idem-layout-1", "k_seat_a", 1);
        assertError(missing, 404, 40401, TRACE);
        AuditRow missingAudit = assertAudit(TRACE, "SYNC_FAILED", "LAYOUT_NOT_FOUND", 40401);
        assertThat(missingAudit.layoutVersion()).isEqualTo(1);
        assertThat(upstream.eligibilityCalls.get()).isEqualTo(1);
        assertThat(store.readCalls).isEqualTo(1);
        assertThat(issueCount()).isZero();
        assertThat(idempotency.hasPending()).isFalse();

        jdbc.update("INSERT INTO layout_head (room_id, layout_version) VALUES (?, 1)", ROOM);
        jdbc.update("""
                INSERT INTO layout_projection (room_id, layout_version, capacity, published_at)
                VALUES (?, 2, 2, ?)
                """, ROOM, utc(Instant.parse("2026-12-15T08:00:00Z")));
        jdbc.update("UPDATE layout_head SET layout_version = 2 WHERE room_id = ?", ROOM);
        UUID staleTrace = UUID.fromString("88888888-9999-4aaa-8bbb-cccccccccccc");
        var stale = issue(staleTrace.toString(), "page-layout", "idem-layout-2", "k_seat_a", 1);
        assertError(stale, 409, 40901, staleTrace);
        assertAudit(staleTrace, "SYNC_FAILED", "LAYOUT_CONFLICT", 40901);
        assertThat(upstream.eligibilityCalls.get()).isEqualTo(2);
        assertThat(store.readCalls).isEqualTo(2);
        assertThat(issueCount()).isZero();
        assertThat(idempotency.hasPending()).isFalse();

        jdbc.update("UPDATE layout_head SET layout_version = 1 WHERE room_id = ?", ROOM);
        jdbc.update("""
                DELETE FROM layout_position
                 WHERE room_id = ? AND layout_version = 1 AND pos_id = 'internal-a'
                """, ROOM);
        UUID positionTrace = UUID.fromString("99999999-aaaa-4bbb-8ccc-dddddddddddd");
        var position = issue(positionTrace.toString(), "page-layout", "idem-layout-3", "k_seat_a", 1);
        assertError(position, 409, 40901, positionTrace);
        assertAudit(positionTrace, "SYNC_FAILED", "LAYOUT_CONFLICT", 40901);
        assertThat(upstream.eligibilityCalls.get()).isEqualTo(3);
        assertThat(store.readCalls).isEqualTo(3);
        assertThat(issueCount()).isZero();
        assertThat(idempotency.hasPending()).isFalse();
        assertThat(idempotency.releaseCalls).isEqualTo(3);
    }

    @Test
    void tcD005DependencyFailuresReturn50301AndReleasePendingReservation() throws Exception {
        pages.failure = new DataRetrievalFailureException("page cache unavailable");
        var pageFailure = issue(TRACE.toString(), "page-dep", "idem-dep-1", "k_seat_a", 1);
        assertError(pageFailure, 503, 50301, TRACE);
        assertAudit(TRACE, "SYNC_FAILED", "DEPENDENCY_UNAVAILABLE", 50301);
        assertThat(upstream.eligibilityCalls.get()).isZero();
        assertThat(store.readCalls).isZero();
        assertThat(issueCount()).isZero();
        assertThat(idempotency.hasPending()).isFalse();
        assertThat(idempotency.releaseCalls).isEqualTo(1);

        pages.failure = null;
        store.readFailure = new DataRetrievalFailureException("layout read unavailable");
        UUID readTrace = UUID.fromString("aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee");
        var readFailure = issue(readTrace.toString(), "page-dep", "idem-dep-2", "k_seat_a", 1);
        assertError(readFailure, 503, 50301, readTrace);
        assertAudit(readTrace, "SYNC_FAILED", "DEPENDENCY_UNAVAILABLE", 50301);
        assertThat(upstream.eligibilityCalls.get()).isEqualTo(1);
        assertThat(store.readCalls).isEqualTo(1);
        assertThat(issueCount()).isZero();
        assertThat(idempotency.hasPending()).isFalse();
        assertThat(idempotency.releaseCalls).isEqualTo(2);

        store.readFailure = null;
        store.issueFailure = new DataRetrievalFailureException("issue insert unavailable");
        UUID issueTrace = UUID.fromString("bbbbbbbb-cccc-4ddd-8eee-ffffffffffff");
        var issueFailure = issue(issueTrace.toString(), "page-dep", "idem-dep-3", "k_seat_a", 1);
        assertError(issueFailure, 503, 50301, issueTrace);
        assertAudit(issueTrace, "SYNC_FAILED", "DEPENDENCY_UNAVAILABLE", 50301);
        assertThat(upstream.eligibilityCalls.get()).isEqualTo(2);
        assertThat(store.readCalls).isEqualTo(2);
        assertThat(store.issueCalls).isEqualTo(1);
        assertThat(issueCount()).isZero();
        assertThat(idempotency.hasPending()).isFalse();
        assertThat(idempotency.releaseCalls).isEqualTo(3);

        store.issueFailure = null;
        idempotency.reserveFailure = new DataAccessResourceFailureException("redis unavailable");
        UUID reserveTrace = UUID.fromString("cccccccc-dddd-4eee-8fff-000000000000");
        var reserveFailure = issue(reserveTrace.toString(), "page-dep", "idem-dep-4", "k_seat_a", 1);
        assertError(reserveFailure, 503, 50301, reserveTrace);
        assertAudit(reserveTrace, "SYNC_FAILED", "DEPENDENCY_UNAVAILABLE", 50301);
        assertThat(pages.calls).isEqualTo(3);
        assertThat(upstream.eligibilityCalls.get()).isEqualTo(2);
        assertThat(store.readCalls).isEqualTo(2);
        assertThat(issueCount()).isZero();
        assertThat(idempotency.hasPending()).isFalse();
        assertThat(idempotency.releaseCalls).isEqualTo(3);
    }

    @Test
    void tcD005InvalidInputsReturn40001WithoutSideEffects() throws Exception {
        List<String> bodies = List.of(
                "{\"layoutVersion\":1}",
                "{\"seatKey\":\"k_seat_a\"}",
                "{\"seatKey\":\"k_seat_a\",\"layoutVersion\":1,\"extra\":true}",
                "{\"seatKey\":1,\"layoutVersion\":1}",
                "{\"seatKey\":\"   \",\"layoutVersion\":1}",
                "{\"seatKey\":\"k_seat_a\",\"layoutVersion\":0}",
                "{\"seatKey\":\"k_seat_a\",\"layoutVersion\":-1}",
                "{\"seatKey\":\"k_seat_a\",\"layoutVersion\":4294967296}",
                "{\"seatKey\":\"k_seat_a\",\"layoutVersion\":\"1\"}",
                "{\"seatKey\":\"k_seat_a\",\"layoutVersion\":1.0}",
                "{\"seatKey\":\"k_seat_a\",\"layoutVersion\":true}",
                "{\"seatKey\":\"k_seat_a\",\"seatKey\":\"k_seat_b\",\"layoutVersion\":1}",
                "{\"seatKey\":\"k_seat_a\",\"layoutVersion\":1} {}",
                "{",
                "[]",
                body("k".repeat(129), 1));
        int index = 0;
        for (String body : bodies) {
            var response = perform(request(TRACE.toString(), "page-valid", "idem-body-" + index++, body));
            assertError(response, 400, 40001, TRACE);
        }
        List<MockHttpServletRequestBuilder> headers = List.of(
                request(TRACE.toString(), null, "idem-h1", VALID_BODY),
                request(TRACE.toString(), "   ", "idem-h2", VALID_BODY),
                request(TRACE.toString(), "p".repeat(129), "idem-h3", VALID_BODY),
                request(TRACE.toString(), "page-valid", null, VALID_BODY),
                request(TRACE.toString(), "page-valid", "   ", VALID_BODY),
                request(TRACE.toString(), "page-valid", "i".repeat(129), VALID_BODY),
                request(TRACE.toString(), "page-valid", "idem-empty", ""));
        for (MockHttpServletRequestBuilder header : headers) {
            assertError(perform(header), 400, 40001, TRACE);
        }
        var multipleHeaders = perform(post(PATH, ROOM).principal(() -> "student")
                .header("X-Trace-Id", TRACE.toString())
                .header("X-Page-Id", "page-one").header("X-Page-Id", "page-two")
                .header("Idempotency-Key", "idem-multi")
                .contentType(MediaType.APPLICATION_JSON).content(VALID_BODY));
        assertError(multipleHeaders, 400, 40001, TRACE);

        assertThat(pages.calls).isZero();
        assertThat(idempotency.reserveCalls).isZero();
        assertThat(upstream.eligibilityCalls.get()).isZero();
        assertThat(store.readCalls).isZero();
        assertThat(issueCount()).isZero();
        assertThat(auditCount()).isZero();
    }

    @Test
    void tcD005MalformedTraceReturns40001WithFreshCanonicalTrace() throws Exception {
        var malformed = perform(request("not-a-uuid", "page-valid", "idem-trace-1", VALID_BODY));
        assertError(malformed, 400, 40001);
        String firstTrace = malformed.getHeader("X-Trace-Id");
        assertThat(firstTrace).isNotBlank().isNotEqualTo("not-a-uuid");
        assertThat(UUID.fromString(firstTrace).toString()).isEqualTo(firstTrace);

        var multiple = perform(post(PATH, ROOM).principal(() -> "student")
                .header("X-Trace-Id", TRACE.toString())
                .header("X-Trace-Id", UUID.randomUUID().toString())
                .header("X-Page-Id", "page-valid").header("Idempotency-Key", "idem-trace-2")
                .contentType(MediaType.APPLICATION_JSON).content(VALID_BODY));
        assertError(multiple, 400, 40001);
        String secondTrace = multiple.getHeader("X-Trace-Id");
        assertThat(secondTrace).isNotBlank().isNotEqualTo(TRACE.toString());
        assertThat(UUID.fromString(secondTrace).toString()).isEqualTo(secondTrace);

        assertThat(pages.calls).isZero();
        assertThat(idempotency.reserveCalls).isZero();
        assertThat(upstream.eligibilityCalls.get()).isZero();
        assertThat(store.readCalls).isZero();
        assertThat(issueCount()).isZero();
        assertThat(auditCount()).isZero();
    }

    @Test
    void tcD005UnauthenticatedAndForbiddenCallersAreAuditedWithoutSideEffects() throws Exception {
        caller = null;
        var anonymous = issue(TRACE.toString(), "page-auth", "idem-auth-1", "k_seat_a", 1);
        assertError(anonymous, 401, 40101, TRACE);
        AuditRow anonymousAudit = assertAudit(TRACE, "SECURITY_DENIED", "UNAUTHENTICATED", 40101);
        assertThat(anonymousAudit.role()).isEqualTo("ANONYMOUS");
        assertThat(anonymousAudit.ref()).isEqualTo("ANONYMOUS");
        assertThat(anonymousAudit.layoutVersion()).isNull();
        assertThat(anonymousAudit.roomId()).isEqualTo(ROOM);

        caller = new Caller("STUDENT", "   ", "session-a", true);
        UUID missingRefTrace = UUID.fromString("dddddddd-eeee-4fff-8000-111111111111");
        var missingRef = issue(missingRefTrace.toString(), "page-auth", "idem-auth-2", "k_seat_a", 1);
        assertError(missingRef, 401, 40101, missingRefTrace);
        AuditRow missingRefAudit = assertAudit(missingRefTrace, "SECURITY_DENIED", "UNAUTHENTICATED", 40101);
        assertThat(missingRefAudit.role()).isEqualTo("ANONYMOUS");
        assertThat(missingRefAudit.ref()).isEqualTo("ANONYMOUS");

        caller = new Caller("STUDENT", "stu-001", "session-a", false);
        UUID roomScopeTrace = UUID.fromString("eeeeeeee-ffff-4000-8111-222222222222");
        var roomScope = issue(roomScopeTrace.toString(), "page-auth", "idem-auth-3", "k_seat_a", 1);
        assertError(roomScope, 403, 40301, roomScopeTrace);
        AuditRow roomScopeAudit = assertAudit(roomScopeTrace, "SECURITY_DENIED", "FORBIDDEN", 40301);
        assertThat(roomScopeAudit.role()).isEqualTo("STUDENT");
        assertThat(roomScopeAudit.ref()).isEqualTo("stu-001");
        assertThat(roomScopeAudit.layoutVersion()).isNull();

        caller = new Caller("MONITOR_ADMIN", "admin-ref", "session-a", true);
        UUID roleTrace = UUID.fromString("ffffffff-0000-4111-8222-333333333333");
        var role = issue(roleTrace.toString(), "page-auth", "idem-auth-4", "k_seat_a", 1);
        assertError(role, 403, 40301, roleTrace);
        AuditRow roleAudit = assertAudit(roleTrace, "SECURITY_DENIED", "FORBIDDEN", 40301);
        assertThat(roleAudit.role()).isEqualTo("MONITOR_ADMIN");
        assertThat(roleAudit.ref()).isEqualTo("admin-ref");

        assertThat(pages.calls).isZero();
        assertThat(idempotency.reserveCalls).isZero();
        assertThat(upstream.eligibilityCalls.get()).isZero();
        assertThat(store.readCalls).isZero();
        assertThat(issueCount()).isZero();
        assertThat(auditCount()).isEqualTo(4);
    }

    @Test
    void tcD005IssueConstraintsApplyAndAuditFailureDoesNotAlterResult() throws Exception {
        LocalDateTime now = utc(NOW);
        LocalDateTime later = utc(NOW.plusSeconds(600));
        assertThatThrownBy(() -> insertIssue("short", 1, null, now, later, null))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> insertIssue(UUID.randomUUID().toString(), 0, null, now, later, null))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> insertIssue(UUID.randomUUID().toString(), 1, "BAD", now, later, null))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> insertIssue(UUID.randomUUID().toString(), 1, null, now, now, null))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> insertIssue(UUID.randomUUID().toString(), 1, null, now, later,
                now.minusSeconds(1))).isInstanceOf(DataAccessException.class);
        assertThat(issueCount()).isZero();

        jdbc.execute("DROP TABLE display_audit_log");
        var response = issue(TRACE.toString(), "page-audit", "idem-audit", "k_seat_a", 1);
        Decoded decoded = decodeSuccess(response, TRACE);
        assertThat(issueRow(decoded.claims().path("jti").textValue()).userId()).isEqualTo("stu-001");
        assertThat(issueCount()).isEqualTo(1);
        assertThat(idempotency.completedCount()).isEqualTo(1);

        caller = null;
        UUID deniedTrace = UUID.fromString("12345678-1234-4123-8123-123456789abc");
        var denied = issue(deniedTrace.toString(), "page-audit", "idem-audit-denied", "k_seat_a", 1);
        assertError(denied, 401, 40101, deniedTrace);
    }

    private void createSchema() {
        jdbc.execute("""
                CREATE TABLE layout_projection (room_id VARCHAR(64) NOT NULL, layout_version INT NOT NULL,
                  capacity INT NOT NULL, published_at TIMESTAMP(3) NOT NULL,
                  projected_at TIMESTAMP(3) DEFAULT CURRENT_TIMESTAMP(3), PRIMARY KEY (room_id, layout_version))
                """);
        jdbc.execute("""
                CREATE TABLE layout_position (room_id VARCHAR(64) NOT NULL, layout_version INT NOT NULL,
                  pos_id VARCHAR(64) NOT NULL, row_no SMALLINT, col_no SMALLINT,
                  x DECIMAL(14,6) NOT NULL, y DECIMAL(14,6) NOT NULL,
                  PRIMARY KEY (room_id, layout_version, pos_id))
                """);
        jdbc.execute("""
                CREATE TABLE layout_head (room_id VARCHAR(64) NOT NULL PRIMARY KEY,
                  layout_version INT NOT NULL, switched_at TIMESTAMP(3) DEFAULT CURRENT_TIMESTAMP(3))
                """);
        jdbc.execute("""
                CREATE TABLE seat_display_state (room_id VARCHAR(64) NOT NULL, layout_version INT NOT NULL,
                  pos_id VARCHAR(64) NOT NULL, display_state VARCHAR(24) NOT NULL DEFAULT 'UNCONFIRMED',
                  camera_id VARCHAR(64), session_id VARCHAR(64), source VARCHAR(16),
                  capture_time TIMESTAMP(3), publish_time TIMESTAMP(3),
                  last_valid_capture_time TIMESTAMP(3), valid BOOLEAN NOT NULL DEFAULT FALSE,
                  invalid_type VARCHAR(24), signal_at TIMESTAMP(3),
                  restricted BOOLEAN, restriction_at TIMESTAMP(3),
                  updated_at TIMESTAMP(3) DEFAULT CURRENT_TIMESTAMP(3),
                  PRIMARY KEY (room_id, layout_version, pos_id))
                """);
        jdbc.execute("""
                CREATE TABLE display_audit_log (audit_id BIGINT AUTO_INCREMENT PRIMARY KEY,
                  log_id CHAR(36) NOT NULL UNIQUE, trace_id CHAR(36) NOT NULL, event_type VARCHAR(32) NOT NULL,
                  log_level VARCHAR(8) NOT NULL, service_version VARCHAR(32) NOT NULL,
                  operator_role VARCHAR(24) NOT NULL, operator_ref VARCHAR(64) NOT NULL,
                  room_id VARCHAR(64), layout_version INT, error_code INT NOT NULL,
                  reason_code VARCHAR(48) NOT NULL, last_valid_capture_time TIMESTAMP(3),
                  target_at TIMESTAMP(3), occurred_at TIMESTAMP(3) NOT NULL,
                  written_at TIMESTAMP(3) DEFAULT CURRENT_TIMESTAMP(3),
                  CONSTRAINT ck_audit_ids CHECK (CHAR_LENGTH(log_id) = 36 AND CHAR_LENGTH(trace_id) = 36),
                  CONSTRAINT ck_audit_event CHECK (event_type IN ('ACCESS_DENIED','LAYOUT_SWITCH',
                    'FRAME_DROPPED','MONITOR_INVALID','MONITOR_RECOVERED','RESTRICTION_CHANGED',
                    'FEEDBACK_HANDOFF','REPLAY_ACCESS','ROOM_CLOSED','SYNC_FAILED','EVENT_CONFLICT',
                    'SECURITY_DENIED')),
                  CONSTRAINT ck_audit_level CHECK (log_level IN ('INFO','WARN','ERROR')),
                  CONSTRAINT ck_audit_actor CHECK (CHAR_LENGTH(TRIM(operator_ref)) > 0
                    AND CHAR_LENGTH(TRIM(operator_role)) > 0 AND CHAR_LENGTH(TRIM(service_version)) > 0),
                  CONSTRAINT ck_audit_room CHECK ((room_id IS NULL OR CHAR_LENGTH(TRIM(room_id)) > 0)
                    AND (layout_version IS NULL OR (room_id IS NOT NULL AND layout_version > 0))),
                  CONSTRAINT ck_audit_reason CHECK (CHAR_LENGTH(TRIM(reason_code)) > 0))
                """);
        jdbc.execute("""
                CREATE TABLE feedback_context_issue (issue_id BIGINT AUTO_INCREMENT PRIMARY KEY,
                  jti CHAR(36) NOT NULL UNIQUE, user_id VARCHAR(64) NOT NULL, room_id VARCHAR(64) NOT NULL,
                  layout_version INT NOT NULL, pos_id VARCHAR(64) NOT NULL, page_id VARCHAR(64) NOT NULL,
                  observed_at TIMESTAMP(3), source VARCHAR(16),
                  issued_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
                  expires_at TIMESTAMP(3) NOT NULL, revoked_at TIMESTAMP(3),
                  CONSTRAINT ck_ctx_jti CHECK (CHAR_LENGTH(jti) = 36),
                  CONSTRAINT ck_ctx_layout CHECK (layout_version > 0),
                  CONSTRAINT ck_ctx_source CHECK (source IS NULL OR source IN ('SIMULATED','REPLAY','LIVE')),
                  CONSTRAINT ck_ctx_expiry CHECK (expires_at > issued_at),
                  CONSTRAINT ck_ctx_revoke CHECK (revoked_at IS NULL OR revoked_at >= issued_at))
                """);
    }

    private void seedCurrentLayout() {
        jdbc.update("""
                INSERT INTO layout_projection (room_id, layout_version, capacity, published_at)
                VALUES (?, 1, 2, ?)
                """, ROOM, utc(Instant.parse("2026-12-15T07:00:00Z")));
        jdbc.update("""
                INSERT INTO layout_position (room_id, layout_version, pos_id, row_no, col_no, x, y)
                VALUES (?, 1, 'internal-a', 1, 1, 1, 1)
                """, ROOM);
        jdbc.update("""
                INSERT INTO layout_position (room_id, layout_version, pos_id, row_no, col_no, x, y)
                VALUES (?, 1, 'internal-b', 1, 2, 2, 1)
                """, ROOM);
        jdbc.update("INSERT INTO layout_head (room_id, layout_version) VALUES (?, 1)", ROOM);
        jdbc.update("""
                INSERT INTO seat_display_state (room_id, layout_version, pos_id)
                VALUES (?, 1, 'internal-a')
                """, ROOM);
        jdbc.update("""
                INSERT INTO seat_display_state (room_id, layout_version, pos_id)
                VALUES (?, 1, 'internal-b')
                """, ROOM);
        Instant lastValid = NOW.minusSeconds(60);
        jdbc.update("""
                UPDATE seat_display_state SET display_state = 'FREE', camera_id = 'cam-1',
                  session_id = 'monitor-1', source = 'LIVE', capture_time = ?, publish_time = ?,
                  last_valid_capture_time = ?, valid = TRUE
                 WHERE room_id = ? AND layout_version = 1 AND pos_id = 'internal-a'
                """, utc(lastValid), utc(lastValid), utc(lastValid), ROOM);
    }

    private MockHttpServletRequestBuilder request(String trace, String pageId, String idempotencyKey, String body) {
        var builder = post(PATH, ROOM).principal(() -> "student")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body == null ? new byte[0] : body.getBytes(StandardCharsets.UTF_8));
        if (trace != null) {
            builder.header("X-Trace-Id", trace);
        }
        if (pageId != null) {
            builder.header("X-Page-Id", pageId);
        }
        if (idempotencyKey != null) {
            builder.header("Idempotency-Key", idempotencyKey);
        }
        return builder;
    }

    private MockHttpServletResponse perform(MockHttpServletRequestBuilder builder) throws Exception {
        return mvc.perform(builder).andReturn().getResponse();
    }

    private MockHttpServletResponse issue(String trace, String pageId, String idempotencyKey, String seatKey,
                                          long layoutVersion) throws Exception {
        return perform(request(trace, pageId, idempotencyKey, body(seatKey, layoutVersion)));
    }

    private static String body(String seatKey, long layoutVersion) {
        ObjectNode node = JSON.createObjectNode();
        node.put("seatKey", seatKey);
        node.put("layoutVersion", layoutVersion);
        try {
            return JSON.writeValueAsString(node);
        } catch (JsonProcessingException unavailable) {
            throw new AssertionError(unavailable);
        }
    }

    private void assertError(MockHttpServletResponse response, int status, int code) throws Exception {
        assertError(response, status, code, null);
    }

    private void assertError(MockHttpServletResponse response, int status, int code, UUID expectedTrace)
            throws Exception {
        assertThat(response.getStatus()).isEqualTo(status);
        String trace = response.getHeader("X-Trace-Id");
        assertThat(trace).isNotBlank();
        assertThat(UUID.fromString(trace).toString()).isEqualTo(trace);
        if (expectedTrace != null) {
            assertThat(trace).isEqualTo(expectedTrace.toString());
        }
        assertThat(response.containsHeader("X-Page-Id")).isFalse();
        JsonNode body = JSON.readTree(response.getContentAsByteArray());
        assertThat(body.isObject()).isTrue();
        assertThat(body.size()).isEqualTo(4);
        assertThat(body.path("code").intValue()).isEqualTo(code);
        assertThat(body.path("message").textValue()).isNotBlank();
        assertThat(body.path("traceId").textValue()).isEqualTo(trace);
        assertThat(body.has("data")).isTrue();
        assertThat(body.path("data").isNull()).isTrue();
    }

    private Decoded decodeSuccess(MockHttpServletResponse response, UUID expectedTrace) throws Exception {
        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(response.getHeader("X-Trace-Id")).isEqualTo(expectedTrace.toString());
        assertThat(response.containsHeader("X-Page-Id")).isFalse();
        JsonNode body = JSON.readTree(response.getContentAsByteArray());
        assertThat(body.isObject()).isTrue();
        assertThat(body.size()).isEqualTo(4);
        assertThat(body.path("code").intValue()).isZero();
        assertThat(body.path("message").textValue()).isEqualTo("ok");
        assertThat(body.path("traceId").textValue()).isEqualTo(expectedTrace.toString());
        JsonNode data = body.path("data");
        assertThat(data.isObject()).isTrue();
        assertThat(data.size()).isEqualTo(2);
        assertThat(data.has("ctx")).isTrue();
        assertThat(data.has("expiresAt")).isTrue();
        assertThat(data.has("posId")).isFalse();
        String ctx = data.path("ctx").textValue();
        assertThat(ctx).isNotBlank();
        OffsetDateTime expiresAt = OffsetDateTime.parse(data.path("expiresAt").textValue());
        assertThat(expiresAt.toInstant()).isEqualTo(NOW.plusSeconds(600));
        assertThat(expiresAt.getOffset()).isEqualTo(ZoneOffset.UTC);
        return new Decoded(ctx, expiresAt, decryptClaims(ctx));
    }

    private static JsonNode decryptClaims(String ctx) throws Exception {
        String[] parts = ctx.split("\\.", -1);
        if (parts.length != 3 || !"v1".equals(parts[0])) {
            throw new GeneralSecurityException("上下文格式无效");
        }
        byte[] nonce = Base64.getUrlDecoder().decode(parts[1]);
        if (nonce.length != 12) {
            throw new GeneralSecurityException("nonce 长度无效");
        }
        byte[] sealed = Base64.getUrlDecoder().decode(parts[2]);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE,
                new SecretKeySpec(TEST_KEY_TEXT.getBytes(StandardCharsets.US_ASCII), "AES"),
                new GCMParameterSpec(128, nonce));
        cipher.updateAAD(AAD.getBytes(StandardCharsets.UTF_8));
        return JSON.readTree(cipher.doFinal(sealed));
    }

    private AuditRow audit(UUID trace) {
        return jdbc.queryForObject("""
                SELECT event_type, log_level, service_version, operator_role, operator_ref, room_id,
                       layout_version, error_code, reason_code, occurred_at
                  FROM display_audit_log WHERE trace_id = ?
                """, (rs, row) -> new AuditRow(rs.getString(1), rs.getString(2), rs.getString(3),
                rs.getString(4), rs.getString(5), rs.getString(6), rs.getObject(7, Integer.class),
                rs.getInt(8), rs.getString(9), rs.getObject(10, LocalDateTime.class)), trace.toString());
    }

    private AuditRow assertAudit(UUID trace, String event, String reason, int code) {
        AuditRow audit = audit(trace);
        assertThat(audit.eventType()).isEqualTo(event);
        assertThat(audit.level()).isEqualTo(code == 0 ? "INFO" : "WARN");
        assertThat(audit.serviceVersion()).isEqualTo("test");
        assertThat(audit.errorCode()).isEqualTo(code);
        assertThat(audit.reason()).isEqualTo(reason);
        assertThat(audit.role()).isNotBlank();
        assertThat(audit.ref()).isNotBlank();
        assertThat(audit.roomId()).isEqualTo(ROOM);
        assertThat(audit.occurredAt()).isEqualTo(utc(NOW));
        return audit;
    }

    private IssueRow issueRow(String jti) {
        return jdbc.queryForObject("""
                SELECT jti, user_id, room_id, layout_version, pos_id, page_id, observed_at, source,
                       issued_at, expires_at, revoked_at
                  FROM feedback_context_issue WHERE jti = ?
                """, (rs, row) -> new IssueRow(rs.getString(1), rs.getString(2), rs.getString(3),
                rs.getInt(4), rs.getString(5), rs.getString(6), rs.getObject(7, LocalDateTime.class),
                rs.getString(8), rs.getObject(9, LocalDateTime.class), rs.getObject(10, LocalDateTime.class),
                rs.getObject(11, LocalDateTime.class)), jti);
    }

    private int issueCount() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM feedback_context_issue", Integer.class);
    }

    private int auditCount() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM display_audit_log", Integer.class);
    }

    private void insertIssue(String jti, int layoutVersion, String source, LocalDateTime issuedAt,
                             LocalDateTime expiresAt, LocalDateTime revokedAt) {
        jdbc.update("""
                INSERT INTO feedback_context_issue (jti, user_id, room_id, layout_version, pos_id, page_id,
                  observed_at, source, issued_at, expires_at, revoked_at)
                VALUES (?, 'stu-001', ?, ?, 'internal-a', 'page-1', NULL, ?, ?, ?, ?)
                """, jti, ROOM, layoutVersion, source, issuedAt, expiresAt, revokedAt);
    }

    private static LocalDateTime utc(Instant instant) {
        return LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    private record Decoded(String ctx, OffsetDateTime expiresAt, JsonNode claims) {}

    private record AuditRow(String eventType, String level, String serviceVersion, String role, String ref,
                            String roomId, Integer layoutVersion, int errorCode, String reason,
                            LocalDateTime occurredAt) {}

    private record IssueRow(String jti, String userId, String roomId, int layoutVersion, String posId,
                            String pageId, LocalDateTime observedAt, String source, LocalDateTime issuedAt,
                            LocalDateTime expiresAt, LocalDateTime revokedAt) {}

    private static final class FakePages implements FeedbackContextService.Pages {
        PageBinding binding = DEFAULT_BINDING;
        RuntimeException failure;
        int calls;
        Caller lastCaller;
        String lastRoomId;
        String lastPageId;
        String lastSeatKey;
        long lastVersion;

        @Override
        public Optional<PageBinding> bind(Caller caller, String roomId, String pageId, String seatKey,
                                          long layoutVersion) {
            calls++;
            lastCaller = caller;
            lastRoomId = roomId;
            lastPageId = pageId;
            lastSeatKey = seatKey;
            lastVersion = layoutVersion;
            if (failure != null) {
                throw failure;
            }
            return Optional.ofNullable(binding);
        }
    }

    private static final class InMemoryIdempotency implements FeedbackContextService.Idempotency {
        private static final class Entry {
            final String requestHash;
            String token;
            Stored stored;

            Entry(String requestHash, String token) {
                this.requestHash = requestHash;
                this.token = token;
            }
        }

        private final Map<String, Entry> entries = new HashMap<>();
        RuntimeException reserveFailure;
        int reserveCalls;
        int completeCalls;
        int releaseCalls;

        @Override
        public Reservation reserve(String userId, String key, String requestHash) {
            reserveCalls++;
            if (reserveFailure != null) {
                throw reserveFailure;
            }
            String mapKey = userId + "\u0000" + key;
            Entry entry = entries.get(mapKey);
            if (entry == null) {
                String token = UUID.randomUUID().toString();
                entries.put(mapKey, new Entry(requestHash, token));
                return new Acquired(token);
            }
            if (entry.stored != null) {
                if (requestHash.equals(entry.stored.requestHash())) {
                    return new Replay(entry.stored);
                }
                return new Conflict();
            }
            return new Conflict();
        }

        @Override
        public boolean complete(String userId, String key, String requestHash, String token, Stored stored) {
            completeCalls++;
            Entry entry = entries.get(userId + "\u0000" + key);
            if (entry == null || entry.stored != null || !requestHash.equals(entry.requestHash)
                    || !token.equals(entry.token)) {
                return false;
            }
            entry.stored = stored;
            entry.token = null;
            return true;
        }

        @Override
        public void release(String userId, String key, String requestHash, String token) {
            releaseCalls++;
            String mapKey = userId + "\u0000" + key;
            Entry entry = entries.get(mapKey);
            if (entry != null && entry.stored == null && requestHash.equals(entry.requestHash)
                    && token.equals(entry.token)) {
                entries.remove(mapKey);
            }
        }

        int completedCount() {
            return (int) entries.values().stream().filter(entry -> entry.stored != null).count();
        }

        boolean hasPending() {
            return entries.values().stream().anyMatch(entry -> entry.stored == null);
        }
    }

    private static final class TestStore implements FeedbackContextService.Store {
        private final FeedbackContextService.Store delegate;
        RuntimeException readFailure;
        RuntimeException issueFailure;
        IssueWriteResult issueResult;
        int readCalls;
        int issueCalls;

        TestStore(FeedbackContextService.Store delegate) {
            this.delegate = delegate;
        }

        @Override
        public LayoutLookup readSeat(String roomId, long layoutVersion, String posId) {
            readCalls++;
            if (readFailure != null) {
                throw readFailure;
            }
            return delegate.readSeat(roomId, layoutVersion, posId);
        }

        @Override
        public IssueWriteResult recordIssue(IssueRecord issue) {
            issueCalls++;
            if (issueFailure != null) {
                throw issueFailure;
            }
            return issueResult != null ? issueResult : delegate.recordIssue(issue);
        }
    }

    private final class FakeUpstream {
        private final HttpServer server;
        final AtomicInteger eligibilityCalls = new AtomicInteger();
        volatile String eligibility = "AVAILABLE";
        volatile boolean reply404;
        volatile String lastPath;
        volatile String lastQuery;
        volatile String lastAuthorization;
        volatile String lastTrace;
        volatile String baseUrl;

        FakeUpstream() throws IOException {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/api/v1/resource/rooms", this::handle);
            server.start();
            baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
        }

        private void handle(HttpExchange exchange) throws IOException {
            eligibilityCalls.incrementAndGet();
            lastPath = exchange.getRequestURI().getPath();
            lastQuery = exchange.getRequestURI().getRawQuery();
            lastAuthorization = exchange.getRequestHeaders().getFirst("Authorization");
            lastTrace = exchange.getRequestHeaders().getFirst("X-Trace-Id");
            String trace = lastTrace == null ? "" : lastTrace;
            ObjectNode body = JSON.createObjectNode();
            int status;
            if (reply404) {
                status = 404;
                body.put("code", 40401);
                body.put("message", "资源不存在");
                body.put("traceId", trace);
                body.putNull("data");
            } else {
                status = 200;
                body.put("code", 0);
                body.put("message", "ok");
                body.put("traceId", trace);
                ObjectNode data = body.putObject("data");
                data.put("roomId", ROOM);
                data.put("date", "2026-12-16");
                data.put("slot", "S3");
                data.put("periodPair", "S3-S4");
                data.put("eligibility", eligibility);
                data.putNull("reason");
                data.put("noticeVersion", "NTC-1");
                data.put("ruleVersion", "RULE-1");
                data.put("validFrom", "2026-12-16T08:00:00+08:00");
                data.put("validTo", "2026-12-16T12:00:00+08:00");
                exchange.getResponseHeaders().add("X-Trace-Id", trace);
            }
            byte[] payload = JSON.writeValueAsBytes(body);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, payload.length);
            try (OutputStream output = exchange.getResponseBody()) {
                output.write(payload);
            }
        }

        void close() {
            server.stop(0);
        }
    }
}
