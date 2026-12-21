package cn.edu.cumt.seatmap.infrastructure;

import cn.edu.cumt.seatmap.domain.ProjectionEvent.SeatState;
import cn.edu.cumt.seatmap.domain.ProjectionEvent.Source;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataRetrievalFailureException;
import org.springframework.http.MediaType;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MonitorStateClientTest {
    private static final UUID TRACE = UUID.fromString("550e8400-e29b-41d4-a716-446655440003");
    private static final String ROOM = "B2-A302";
    private static final String BODY = """
            {"code":0,"message":"ok","traceId":"550e8400-e29b-41d4-a716-446655440003","data":{
              "roomId":"B2-A302","layoutVersion":3,"cameraId":"CAM-01","sessionId":"9101",
              "captureTime":"2026-12-16T02:00:30.000Z","publishTime":"2026-12-16T02:00:30.850Z",
              "source":"LIVE","modelVersion":"seat-v1.0",
              "seats":[{"posId":"P1","state":"AVAILABLE","valid":true},
                       {"posId":"P2","state":"UNKNOWN","valid":false}]}}
            """;
    private final String credential = UUID.randomUUID().toString();
    private HttpServer server;
    private URI base;
    private MonitorStateClient client;
    private volatile String request;
    private volatile String authorization;
    private volatile String trace;
    private volatile int status;
    private volatile String json;
    private volatile String[] echoes;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        base = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
        client = new MonitorStateClient(base, Duration.ofSeconds(2), () -> credential);
        server.createContext("/", exchange -> {
            try (exchange) {
                request = exchange.getRequestMethod() + " " + exchange.getRequestURI();
                authorization = exchange.getRequestHeaders().getFirst("Authorization");
                trace = exchange.getRequestHeaders().getFirst("X-Trace-Id");
                byte[] body = json.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", MediaType.APPLICATION_JSON_VALUE);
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
    void readsLatestFrameWithServiceIdentityAndExactTrace() {
        respond(200, BODY, TRACE.toString());
        var snapshot = client.fetch(ROOM, TRACE);
        assertThat(request).isEqualTo("GET /api/v1/monitor/rooms/B2-A302/states/latest");
        assertThat(authorization).isEqualTo("Bearer " + credential);
        assertThat(trace).isEqualTo(TRACE.toString());
        assertThat(snapshot.roomId()).isEqualTo(ROOM);
        assertThat(snapshot.layoutVersion()).isEqualTo(3);
        assertThat(snapshot.source()).isEqualTo(Source.LIVE);
        assertThat(snapshot.seats()).hasSize(2);
        assertThat(snapshot.seats().getFirst().state()).isEqualTo(SeatState.AVAILABLE);
        assertThat(snapshot.seats().getLast().valid()).isFalse();
    }

    @Test
    void notFoundSnapshotReturnsNull() {
        respond(404, """
                {"code":40401,"message":"资源不存在","traceId":"%s","data":null}
                """.formatted(TRACE), TRACE.toString());
        assertThat(client.fetch(ROOM, TRACE)).isNull();
    }

    @Test
    void rejectsMissingDuplicateOrWrongTraceEcho() {
        respond(200, BODY);
        assertThatThrownBy(() -> client.fetch(ROOM, TRACE)).isInstanceOf(DataRetrievalFailureException.class);
        respond(200, BODY, TRACE.toString(), TRACE.toString());
        assertThatThrownBy(() -> client.fetch(ROOM, TRACE)).isInstanceOf(DataRetrievalFailureException.class);
        respond(200, BODY, UUID.randomUUID().toString());
        assertThatThrownBy(() -> client.fetch(ROOM, TRACE)).isInstanceOf(DataRetrievalFailureException.class);
    }

    @Test
    void rejectsMalformedScopeAndStatesWithoutLeakingBody() {
        respond(200, BODY.replace("\"B2-A302\"", "\"B2-A303\""), TRACE.toString());
        assertThatThrownBy(() -> client.fetch(ROOM, TRACE)).isInstanceOf(DataRetrievalFailureException.class);
        respond(200, BODY.replace("\"AVAILABLE\"", "\"MAYBE\""), TRACE.toString());
        assertThatThrownBy(() -> client.fetch(ROOM, TRACE)).isInstanceOf(DataRetrievalFailureException.class);
        respond(200, BODY.replace("\"valid\":false", "\"valid\":true"), TRACE.toString());
        assertThat(client.fetch(ROOM, TRACE)).isNotNull();
        respond(200, BODY.replace("\"posId\":\"P2\"", "\"posId\":\"P1\""), TRACE.toString());
        assertThatThrownBy(() -> client.fetch(ROOM, TRACE)).isInstanceOf(DataRetrievalFailureException.class)
                .hasMessageNotContaining("posId");
        respond(200, BODY.replace("\"seats\":", "\"extra\":1,\"seats\":"), TRACE.toString());
        assertThatThrownBy(() -> client.fetch(ROOM, TRACE)).isInstanceOf(DataRetrievalFailureException.class);
    }

    @Test
    void missingServiceIdentityFailsClosed() {
        var broken = new MonitorStateClient(base, Duration.ofSeconds(1), () -> {
            throw new IllegalStateException("no token");
        });
        assertThatThrownBy(() -> broken.fetch(ROOM, TRACE)).isInstanceOf(DataRetrievalFailureException.class);
    }

    private void respond(int newStatus, String body, String... newEchoes) {
        status = newStatus;
        json = body;
        echoes = newEchoes;
    }
}
