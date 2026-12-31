package cn.edu.cumt.seatmap.infrastructure;

import cn.edu.cumt.seatmap.domain.RoomSlot;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DataRetrievalFailureException;
import org.springframework.http.MediaType;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeout;

class ResourceEligibilityClientTest {
    private static final RoomSlot SLOT = new RoomSlot("B2-A302", LocalDate.parse("2026-12-06"), "S3");
    private static final UUID TRACE = UUID.fromString("550e8400-e29b-41d4-a716-446655440003");
    private static final Instant NOW = Instant.parse("2026-12-06T02:30:00Z");
    private static final String OPEN = """
            {"code":0,"message":"ok","traceId":"550e8400-e29b-41d4-a716-446655440003","data":{
              "roomId":"B2-A302","date":"2026-12-06","slot":"S3","periodPair":"3-4",
              "eligibility":"AVAILABLE","reason":null,"noticeVersion":"NTC-20261206-000001",
              "ruleVersion":"RULE-2026-V1.0","validFrom":"2026-12-06T10:10:00+08:00",
              "validTo":"2026-12-06T12:00:00+08:00"}}
            """;
    private final String credential = UUID.randomUUID().toString();
    private HttpServer server;
    private URI base;
    private ResourceEligibilityClient client;
    private volatile String request;
    private volatile boolean serviceAuthenticated;
    private volatile String trace;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        base = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
        client = new ResourceEligibilityClient(base, Duration.ofSeconds(2), () -> credential);
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    @Test
    void incompleteCurrentLayoutIsAConflictButVersionedLookupStillFailsAsAnUpstreamError() {
        reply(200, """
                {"code":0,"message":"ok","traceId":"550e8400-e29b-41d4-a716-446655440003","data":{
                  "roomId":"B2-A302","layoutVersion":7,"capacity":2,"gridRows":1,"gridCols":2,
                  "publishedAt":"2026-12-05T09:00:00+08:00",
                  "seats":[{"posId":"P1","row":1,"col":1,"x":1,"y":2}]}}
                """);
        var catalog = new ResourceCatalog(client, Duration.ofSeconds(2));
        assertThatThrownBy(() -> catalog.fetch("B2-A302", null, TRACE))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> catalog.fetch("B2-A302", 7L, TRACE))
                .isInstanceOf(DataRetrievalFailureException.class);
    }

    @Test
    void loadsExactlyTheRequestedLayoutVersionAndRejectsWrongScope() {
        reply(200, """
                {"code":0,"message":"ok","traceId":"550e8400-e29b-41d4-a716-446655440003","data":{
                  "roomId":"B2-A302","layoutVersion":7,"capacity":1,"gridRows":1,"gridCols":1,
                  "publishedAt":"2026-12-05T09:00:00+08:00",
                  "seats":[{"posId":"P1","row":1,"col":1,"x":1.000001,"y":2}]}}
                """);
        var catalog = new ResourceCatalog(client, Duration.ofSeconds(2));
        assertThat(catalog.fetch("B2-A302", 7L, TRACE).positions().getFirst().x()).isEqualByComparingTo("1.000001");
        assertThat(request).isEqualTo("GET /api/v1/resource/rooms/B2-A302/layout?version=7");
        assertThat(serviceAuthenticated).isTrue();
        assertThat(trace).isEqualTo(TRACE.toString());
        assertThatThrownBy(() -> catalog.fetch("B2-A302", 8L, TRACE)).isInstanceOf(DataRetrievalFailureException.class);
        assertThatThrownBy(() -> catalog.fetch("B2-A303", 7L, TRACE)).isInstanceOf(DataRetrievalFailureException.class);
    }

    @Test
    void notFoundErrorWithoutTraceHeaderRemains40401() {
        respond(404, """
                {"code":40401,"message":"资源不存在","traceId":"%s","data":null}
                """.formatted(TRACE));
        var catalog = new ResourceCatalog(client, Duration.ofSeconds(2));
        assertThat(catalog.fetch("B2-A302", 1L, TRACE)).isNull();
        assertThat(client.lookup(SLOT, TRACE)).isEmpty();
    }

    @Test
    void unavailableErrorWithoutTraceHeaderRemains50301() {
        respond(503, """
                {"code":50301,"message":"依赖服务暂不可用","traceId":"%s","data":null}
                """.formatted(TRACE));
        var catalog = new ResourceCatalog(client, Duration.ofSeconds(2));
        assertThatThrownBy(() -> catalog.fetch("B2-A302", 1L, TRACE))
                .isInstanceOf(DataRetrievalFailureException.class)
                .hasMessageNotContaining("B2-A302");
        assertThat(client.lookup(SLOT, TRACE)).isEmpty();
    }

    @Test
    void sendsServiceIdentityAndExactScopeAndChecksTeachingTime() {
        reply(200, OPEN);
        var decision = client.lookup(SLOT, TRACE).orElseThrow();
        assertThat(request).isEqualTo("GET /api/v1/resource/rooms/B2-A302/eligibility?date=2026-12-06&slot=S3");
        assertThat(trace).isEqualTo(TRACE.toString());
        assertThat(serviceAuthenticated).isTrue();
        assertThat(decision.permits(SLOT, NOW)).isTrue();
        assertThat(decision.permits(SLOT, Instant.parse("2026-12-06T04:00:00Z"))).isFalse();
        assertThat(decision.permits(SLOT, Instant.parse("2026-12-06T04:00:01Z"))).isFalse();
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            B2-A302 | b2-A302
            2026-12-06 | 2026-12-07
            S3 | S4
            AVAILABLE | UNAVAILABLE
            AVAILABLE | UNKNOWN
            "reason":null | "reason":"CLOSED"
            "reason":null | "reason":false
            "reason":null, | ''
            "reason":null | "reason":"CLOSED","reason":null
            "code":0 | "code":50301
            "code":0 | "code":"0"
            "code":0 | "code":0,"extra":1
            446655440003 | 446655440004
            "NTC-20261206-000001" | null
            "RULE-2026-V1.0" | 1
            "3-4" | ""
            10:10:00+08:00 | 12:10:00+08:00
            10:10:00+08:00 | 10:10:00
            10:10:00+08:00 | 00:00:00+10:00
            2026-12-06T12:00:00 | 2026-12-07T12:00:00
            "2026-12-06T12:00:00+08:00" | null
            "2026-12-06T10:10:00+08:00" | null
            """)
    void untrustedScopeOrMalformedDecisionNeverGrantsAccess(String original, String replacement) {
        String changed = OPEN.replace(original, replacement);
        assertThat(changed).isNotEqualTo(OPEN);
        reply(200, changed);
        assertThat(client.lookup(SLOT, TRACE).filter(d -> d.permits(SLOT, NOW))).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(ints = {404, 503})
    void nonSuccessCannotGrantEvenWithAnAvailableBody(int status) {
        reply(status, OPEN);
        assertThat(client.lookup(SLOT, TRACE)).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(ints = {404, 503})
    void upstreamFailureIsAnUnconfirmedEligibility(int status) {
        reply(status, """
                {"code":%d,"message":"error","traceId":"%s","data":null}
                """.formatted(status * 100 + 1, TRACE));
        assertThat(client.lookup(SLOT, TRACE)).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"missing", "wrong", "duplicate"})
    void upstreamHeaderMustEchoExactlyOneTrace(String mistake) {
        switch (mistake) {
            case "missing" -> respond(200, OPEN);
            case "wrong" -> respond(200, OPEN, UUID.randomUUID().toString());
            case "duplicate" -> respond(200, OPEN, TRACE.toString(), TRACE.toString());
            default -> throw new AssertionError();
        }
        assertThat(client.lookup(SLOT, TRACE)).isEmpty();
    }

    @Test
    void missingServiceTokenCannotFallBackToAStudentIdentity() {
        var unavailable = new ResourceEligibilityClient(base, Duration.ofSeconds(1), () -> {
            throw new IllegalStateException();
        });
        assertThat(unavailable.lookup(SLOT, TRACE)).isEmpty();
    }

    @Test
    void unresponsiveServiceGivesNoPermission() {
        CountDownLatch release = new CountDownLatch(1);
        server.createContext("/", exchange -> {
            try (exchange) {
                release.await(2, TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        });
        try {
            var slow = new ResourceEligibilityClient(base, Duration.ofMillis(100), () -> credential);
            assertTimeout(Duration.ofSeconds(1), () -> assertThat(slow.lookup(SLOT, TRACE)).isEmpty());
        } finally {
            release.countDown();
        }
    }

    @Test
    void buildingNotificationInvalidatesOnlyMatchingCachedLocations() {
        reply(200, OPEN);
        var eligible = client.lookup(SLOT, TRACE).orElseThrow();
        server.removeContext("/");
        reply(200, """
                {"code":0,"message":"ok","traceId":"550e8400-e29b-41d4-a716-446655440003","data":{
                  "page":1,"total":1,"pageSize":100,"snapshotVersion":"V1","items":[
                  {"roomId":"B2-A302","buildingId":"B2","buildingName":"B2","floor":3,
                   "roomNo":"A302","temporarilyClosed":true}]}}
                """);
        var catalog = new ResourceCatalog(client, Duration.ofMinutes(1));
        assertThat(catalog.lookup(eligible, TRACE).closed()).isTrue();
        long rev = catalog.eligibilityRevision(SLOT);
        request = null;
        catalog.eligibilityChanged(new EventJsonParser.EligibilityChange(TRACE, "BUILDING", null, "B1", null, null));
        assertThat(catalog.eligibilityRevision(SLOT)).isEqualTo(rev);
        assertThat(catalog.lookup(eligible, TRACE).closed()).isTrue();
        assertThat(request).isNull();
        catalog.eligibilityChanged(new EventJsonParser.EligibilityChange(TRACE, "BUILDING", null, "B2", null, null));
        assertThat(catalog.eligibilityRevision(SLOT)).isNotEqualTo(rev);
        assertThat(catalog.lookup(eligible, TRACE).closed()).isTrue();
        assertThat(request).startsWith("GET /api/v1/resource/rooms?");
    }

    private void reply(int status, String json) {
        respond(status, json, TRACE.toString());
    }

    private void respond(int status, String json, String... echoes) {
        server.createContext("/", exchange -> {
            try (exchange) {
                request = exchange.getRequestMethod() + " " + exchange.getRequestURI();
                trace = exchange.getRequestHeaders().getFirst("X-Trace-Id");
                serviceAuthenticated = ("Bearer " + credential).equals(
                        exchange.getRequestHeaders().getFirst("Authorization"));
                byte[] body = json.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", MediaType.APPLICATION_JSON_VALUE);
                for (String echo : echoes) {
                    exchange.getResponseHeaders().add("X-Trace-Id", echo);
                }
                exchange.sendResponseHeaders(status, body.length);
                exchange.getResponseBody().write(body);
            }
        });
    }
}
