package cn.edu.cumt.campus.resource;

import cn.edu.cumt.campus.resource.domain.model.CollectionScope;
import cn.edu.cumt.campus.resource.domain.port.AcademicFetcher;
import cn.edu.cumt.campus.resource.infrastructure.config.ResourceProperties;
import cn.edu.cumt.campus.resource.infrastructure.fetcher.HttpAcademicFetcher;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link HttpAcademicFetcher} 单元测试：验证 Cookie 文件读取、HTTP 901 自动交互重登与失败快速返回语义。
 */
class HttpAcademicFetcherTest {

    private static final byte[] FAKE_XLSX = new byte[] {0x50, 0x4B, 0x03, 0x04, 0x14, 0x00, 0x00, 0x00};

    private HttpServer server;
    private int port;
    private final AtomicReference<String> lastCookieHeader = new AtomicReference<>();
    private final AtomicInteger queryStatusForOldCookie = new AtomicInteger(901);

    @TempDir
    Path tempDir;

    @BeforeEach
    void setUp() throws IOException {
        lastCookieHeader.set(null);
        queryStatusForOldCookie.set(901);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        port = server.getAddress().getPort();
        server.createContext("/query", this::handleQuery);
        server.createContext("/export", this::handleExport);
        server.start();
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void shouldLoadCookieFromCookieFilePathWhenEnvCookieBlank() throws Exception {
        Path cookieFile = tempDir.resolve("jwxt_cookie.txt");
        Files.writeString(cookieFile, "JSESSIONID=fresh-from-file", StandardCharsets.UTF_8);

        ResourceProperties props = buildProps(cookieFile, false, false);
        AtomicInteger loginCalls = new AtomicInteger();
        HttpAcademicFetcher fetcher = newFetcher(props, () -> {
            loginCalls.incrementAndGet();
            return "JSESSIONID=unused";
        });

        AcademicFetcher.FetchResult result = fetcher.fetch(buildRequest("TASK-FILE-1"));

        assertThat(result.expectedRowCount()).isEqualTo(2);
        assertThat(Files.readAllBytes(result.rawFilePath())).isEqualTo(FAKE_XLSX);
        assertThat(lastCookieHeader.get()).isEqualTo("JSESSIONID=fresh-from-file");
        assertThat(loginCalls.get()).isZero();
    }

    @Test
    void shouldTriggerInteractiveLoginOnceOnHttp901AndSucceedOnRetry() throws Exception {
        Path cookieFile = tempDir.resolve("jwxt_cookie.txt");
        Files.writeString(cookieFile, "JSESSIONID=expired", StandardCharsets.UTF_8);

        ResourceProperties props = buildProps(cookieFile, true, false);
        AtomicInteger loginCalls = new AtomicInteger();
        HttpAcademicFetcher fetcher = newFetcher(props, () -> {
            loginCalls.incrementAndGet();
            return "JSESSIONID=fresh-after-login";
        });

        AcademicFetcher.FetchResult result = fetcher.fetch(buildRequest("TASK-RETRY-1"));

        assertThat(result.expectedRowCount()).isEqualTo(2);
        assertThat(Files.readAllBytes(result.rawFilePath())).isEqualTo(FAKE_XLSX);
        assertThat(lastCookieHeader.get()).isEqualTo("JSESSIONID=fresh-after-login");
        assertThat(loginCalls.get()).isEqualTo(1);
    }

    @Test
    void shouldFailFastWithoutInteractiveLoginWhenDisabled() throws Exception {
        Path cookieFile = tempDir.resolve("jwxt_cookie.txt");
        Files.writeString(cookieFile, "JSESSIONID=expired", StandardCharsets.UTF_8);

        ResourceProperties props = buildProps(cookieFile, false, false);
        AtomicInteger loginCalls = new AtomicInteger();
        HttpAcademicFetcher fetcher = newFetcher(props, () -> {
            loginCalls.incrementAndGet();
            return "JSESSIONID=should-not-happen";
        });

        assertThatThrownBy(() -> fetcher.fetch(buildRequest("TASK-FAIL-1")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("901");
        assertThat(loginCalls.get()).isZero();
    }

    @Test
    void shouldPromptLoginOnceBeforeRoundWhenPromptLoginBeforeRoundEnabled() {
        Path cookieFile = tempDir.resolve("missing_cookie.txt");
        ResourceProperties props = buildProps(cookieFile, false, true);
        AtomicInteger loginCalls = new AtomicInteger();
        HttpAcademicFetcher fetcher = newFetcher(props, () -> {
            loginCalls.incrementAndGet();
            return "JSESSIONID=round-fresh";
        });

        assertThat(fetcher.hasActiveCookie()).isFalse();
        fetcher.prepareSessionForRound();
        assertThat(loginCalls.get()).isEqualTo(1);
        assertThat(fetcher.hasActiveCookie()).isTrue();
    }

    private HttpAcademicFetcher newFetcher(ResourceProperties props,
                                           Supplier<String> loginSupplier) {
        try {
            var ctor = HttpAcademicFetcher.class.getDeclaredConstructor(
                    ResourceProperties.class, ObjectMapper.class, Supplier.class);
            ctor.setAccessible(true);
            return ctor.newInstance(props, new ObjectMapper(), loginSupplier);
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException("构造测试 HttpAcademicFetcher 失败", ex);
        }
    }

    private ResourceProperties buildProps(Path cookieFile, boolean interactiveOnExpired,
                                          boolean promptBeforeRound) {
        ResourceProperties props = new ResourceProperties();
        ResourceProperties.Collector collector = props.getCollector();
        collector.setInteractiveLoginOnExpired(interactiveOnExpired);
        collector.setPromptLoginBeforeRound(promptBeforeRound);
        ResourceProperties.HttpConfig http = collector.getHttp();
        http.setQueryUrl("http://127.0.0.1:" + port + "/query");
        http.setExportUrl("http://127.0.0.1:" + port + "/export");
        http.setRefererUrl("http://127.0.0.1:" + port + "/query");
        http.setCookie("");
        http.setCookieFilePath(cookieFile.toString());
        http.setTimeoutMs(5000);
        return props;
    }

    private AcademicFetcher.FetchRequest buildRequest(String taskId) {
        CollectionScope scope = new CollectionScope("2026-2027-1", "南湖校区", 15, 3, "B2", "公用多媒体",
                List.of(3, 4));
        return new AcademicFetcher.FetchRequest(taskId, LocalDate.of(2026, 12, 23), scope, "博2",
                tempDir.resolve(taskId + ".xlsx"));
    }

    private void handleQuery(HttpExchange exchange) throws IOException {
        String cookie = exchange.getRequestHeaders().getFirst("Cookie");
        lastCookieHeader.set(cookie);
        if (cookie == null || cookie.contains("expired")) {
            byte[] body = "session expired".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(queryStatusForOldCookie.get(), body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
            return;
        }
        byte[] json = "{\"totalResult\":2,\"items\":[]}".getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=UTF-8");
        exchange.sendResponseHeaders(200, json.length);
        exchange.getResponseBody().write(json);
        exchange.close();
    }

    private void handleExport(HttpExchange exchange) throws IOException {
        String cookie = exchange.getRequestHeaders().getFirst("Cookie");
        lastCookieHeader.set(cookie);
        if (cookie == null || cookie.contains("expired")) {
            byte[] body = "session expired".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(901, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
            return;
        }
        exchange.getResponseHeaders().set(
                "Content-Type", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
        exchange.sendResponseHeaders(200, FAKE_XLSX.length);
        exchange.getResponseBody().write(FAKE_XLSX);
        exchange.close();
    }
}
