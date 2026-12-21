package cn.edu.cumt.seatmap.infrastructure;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.DataRetrievalFailureException;
import org.springframework.http.MediaType;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RestrictionSnapshotsClientTest {
    private static final UUID TRACE = UUID.fromString("550e8400-e29b-41d4-a716-446655440003");
    private static final String ROOM = "B2-A302";
    private static final String BODY = """
            {"code":0,"message":"ok","traceId":"550e8400-e29b-41d4-a716-446655440003","data":{
              "roomId":"B2-A302","layoutVersion":3,"snapshotVersion":7,"asOf":"2026-12-16T02:00:30.000Z",
              "items":[{"roomId":"B2-A302","posId":"P1","layoutVersion":3,"restricted":true,"reason":"DAMAGED",
                        "version":2,"updatedAt":"2026-12-16T02:00:20.000Z"},
                       {"roomId":"B2-A302","posId":"P2","layoutVersion":3,"restricted":false,"reason":"",
                        "version":3,"updatedAt":"2026-12-16T02:00:25.000Z"}]}}
            """;
    private static final String EMPTY_BODY = """
            {"code":0,"message":"ok","traceId":"550e8400-e29b-41d4-a716-446655440003","data":{
              "roomId":"B2-A302","layoutVersion":3,"snapshotVersion":8,"asOf":"2026-12-16T02:00:40.000Z",
              "items":[]}}
            """;
    private final String credential = UUID.randomUUID().toString();
    private HttpServer server;
    private URI base;
    private RestrictionSnapshotsClient client;
    private volatile String request;
    private volatile String authorization;
    private volatile String trace;
    private volatile int status;
    private volatile String json;
    private volatile String[] echoes;
    private volatile String contentType;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        base = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
        client = new RestrictionSnapshotsClient(base, Duration.ofSeconds(2), () -> credential);
        contentType = MediaType.APPLICATION_JSON_VALUE;
        server.createContext("/", exchange -> {
            try (exchange) {
                request = exchange.getRequestMethod() + " " + exchange.getRequestURI();
                authorization = exchange.getRequestHeaders().getFirst("Authorization");
                trace = exchange.getRequestHeaders().getFirst("X-Trace-Id");
                byte[] body = json.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", contentType);
                for (String echo : echoes) {
                    exchange.getResponseHeaders().add("X-Trace-Id", echo);
                }
                exchange.sendResponseHeaders(status, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    @Test
    void readsCompleteSnapshotWithServiceIdentityAndExactTrace() {
        respond(200, BODY, TRACE.toString());
        var snapshot = client.fetch(ROOM, 3, TRACE);
        assertThat(request).isEqualTo("GET /api/v1/governance/restrictions?roomId=B2-A302&layoutVersion=3");
        assertThat(authorization).isEqualTo("Bearer " + credential);
        assertThat(trace).isEqualTo(TRACE.toString());
        assertThat(snapshot.roomId()).isEqualTo(ROOM);
        assertThat(snapshot.layoutVersion()).isEqualTo(3);
        assertThat(snapshot.snapshotVersion()).isEqualTo(7);
        assertThat(snapshot.asOf()).isEqualTo(Instant.parse("2026-12-16T02:00:30Z"));
        assertThat(snapshot.items()).hasSize(2);
        assertThat(snapshot.items().getFirst().posId()).isEqualTo("P1");
        assertThat(snapshot.items().getFirst().restricted()).isTrue();
        assertThat(snapshot.items().getFirst().updatedAt()).isEqualTo(Instant.parse("2026-12-16T02:00:20Z"));
        assertThat(snapshot.items().getLast().posId()).isEqualTo("P2");
        assertThat(snapshot.items().getLast().restricted()).isFalse();
    }

    @Test
    void acceptsConfirmedEmptyRestrictionList() {
        respond(200, EMPTY_BODY, TRACE.toString());
        var snapshot = client.fetch(ROOM, 3, TRACE);
        assertThat(snapshot.snapshotVersion()).isEqualTo(8);
        assertThat(snapshot.items()).isEmpty();
    }

    @Test
    void rejectsMissingDuplicateOrWrongTraceEchoAndInvalidContentType() {
        respond(200, BODY);
        assertThatThrownBy(() -> client.fetch(ROOM, 3, TRACE)).isInstanceOf(DataRetrievalFailureException.class);
        respond(200, BODY, TRACE.toString(), TRACE.toString());
        assertThatThrownBy(() -> client.fetch(ROOM, 3, TRACE)).isInstanceOf(DataRetrievalFailureException.class);
        respond(200, BODY, UUID.randomUUID().toString());
        assertThatThrownBy(() -> client.fetch(ROOM, 3, TRACE)).isInstanceOf(DataRetrievalFailureException.class);
        contentType = MediaType.TEXT_PLAIN_VALUE;
        respond(200, BODY, TRACE.toString());
        assertThatThrownBy(() -> client.fetch(ROOM, 3, TRACE)).isInstanceOf(DataRetrievalFailureException.class);
    }

    @ParameterizedTest
    @ValueSource(ints = {201, 403, 404, 503})
    void nonOkStatusFailsClosedWithoutLeakingUpstreamBody(int newStatus) {
        respond(newStatus, """
                {"code":%d,"message":"internal-upstream-secret","traceId":"%s","data":null}
                """.formatted(newStatus, TRACE), TRACE.toString());
        assertThatThrownBy(() -> client.fetch(ROOM, 3, TRACE))
                .isInstanceOf(DataRetrievalFailureException.class)
                .hasMessageNotContaining("internal-upstream-secret");
    }

    @Test
    void rejectsMalformedEnvelopeDataAndItemsWithoutLeakingBody() {
        assertRejected(BODY.replace("\"code\":0", "\"code\":1"));
        assertRejected(BODY.replace("\"code\":0", "\"extra\":1,\"code\":0"));
        assertRejected(BODY.replace("\"code\":0", "\"code\":0,\"code\":0"));
        assertRejected(BODY.replace("\"message\":\"ok\"", "\"message\":null"));
        assertRejected(BODY.replace("\"550e8400-e29b-41d4-a716-446655440003\"",
                "\"550e8400-e29b-41d4-a716-446655440009\""));
        assertRejected(BODY + "{}");
        assertRejected(BODY.replace("\"B2-A302\"", "\"B2-A303\""));
        assertRejected(BODY.replace("\"layoutVersion\":3", "\"layoutVersion\":4"));
        assertRejected(BODY.replace("\"snapshotVersion\":7", "\"snapshotVersion\":0"));
        assertRejected(BODY.replace("\"asOf\":\"2026-12-16T02:00:30.000Z\"", "\"asOf\":\"not-a-date\""));
        assertRejected(BODY.replace("\"items\":[", "\"extra\":1,\"items\":["));
        assertRejected(BODY.replace("{\"roomId\":\"B2-A302\",\"posId\":\"P1\",\"layoutVersion\":3",
                "{\"roomId\":\"B2-A303\",\"posId\":\"P1\",\"layoutVersion\":3"));
        assertRejected(BODY.replace("\"posId\":\"P1\",\"layoutVersion\":3", "\"posId\":\"P1\",\"layoutVersion\":4"));
        assertRejected(BODY.replace("\"posId\":\"P1\"", "\"posId\":\" \""));
        assertRejected(BODY.replace("\"posId\":\"P2\"", "\"posId\":\"P1\""));
        assertRejected(BODY.replace("\"restricted\":true", "\"restricted\":\"true\""));
        assertRejected(BODY.replace("\"reason\":\"DAMAGED\"", "\"reason\":null"));
        assertRejected(BODY.replace("\"version\":2", "\"version\":0"));
        assertRejected(BODY.replace("\"version\":2", "\"version\":2,\"extra\":1"));
        assertRejected(BODY.replace("\"restricted\":false,\"reason\":\"\",", "\"restricted\":false,"));
        assertRejected(BODY.replace("\"updatedAt\":\"2026-12-16T02:00:20.000Z\"", "\"updatedAt\":\"not-a-date\""));
        assertThatThrownBy(() -> {
            respond(200, BODY.replace("\"reason\":\"DAMAGED\"", "\"reason\":null"), TRACE.toString());
            client.fetch(ROOM, 3, TRACE);
        }).isInstanceOf(DataRetrievalFailureException.class)
                .hasMessageNotContaining("DAMAGED").hasMessageNotContaining(credential);
    }

    @Test
    void missingServiceIdentityFailsClosed() {
        var broken = new RestrictionSnapshotsClient(base, Duration.ofSeconds(1), () -> {
            throw new IllegalStateException("no token");
        });
        assertThatThrownBy(() -> broken.fetch(ROOM, 3, TRACE)).isInstanceOf(DataRetrievalFailureException.class);
        var blank = new RestrictionSnapshotsClient(base, Duration.ofSeconds(1), () -> " ");
        assertThatThrownBy(() -> blank.fetch(ROOM, 3, TRACE)).isInstanceOf(DataRetrievalFailureException.class);
        var empty = new RestrictionSnapshotsClient(base, Duration.ofSeconds(1), () -> null);
        assertThatThrownBy(() -> empty.fetch(ROOM, 3, TRACE)).isInstanceOf(DataRetrievalFailureException.class);
    }

    private void assertRejected(String body) {
        respond(200, body, TRACE.toString());
        assertThatThrownBy(() -> client.fetch(ROOM, 3, TRACE))
                .isInstanceOf(DataRetrievalFailureException.class)
                .hasMessageNotContaining("DAMAGED").hasMessageNotContaining(credential);
    }

    private void respond(int newStatus, String body, String... newEchoes) {
        status = newStatus;
        json = body;
        echoes = newEchoes;
    }
}
