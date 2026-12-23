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
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link HttpAcademicFetcher} 单元测试：验证 HTTPS 默认守卫、主机白名单、同源校验、
 * Cookie 文件读取、302/401/403/901/HTML 会话失效重登与并发去重。
 */
class HttpAcademicFetcherTest {

    private static final byte[] FAKE_XLSX = new byte[] {0x50, 0x4B, 0x03, 0x04, 0x14, 0x00, 0x00, 0x00};

    private HttpServer server;
    private int port;
    private final AtomicReference<String> lastCookieHeader = new AtomicReference<>();
    private final AtomicInteger queryStatusForOldCookie = new AtomicInteger(901);
    private final AtomicInteger totalRequests = new AtomicInteger();
    private final AtomicReference<String> htmlBodyForOldCookie = new AtomicReference<>(null);

    @TempDir
    Path tempDir;

    @BeforeEach
    void setUp() throws IOException {
        lastCookieHeader.set(null);
        queryStatusForOldCookie.set(901);
        totalRequests.set(0);
        htmlBodyForOldCookie.set(null);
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

        ResourceProperties props = buildProps(cookieFile, false, false, true, List.of("127.0.0.1"));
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
    void shouldRejectPlaintextHttpByDefaultBeforeSendingCookie() throws Exception {
        Path cookieFile = tempDir.resolve("jwxt_cookie.txt");
        Files.writeString(cookieFile, "JSESSIONID=secret-cookie", StandardCharsets.UTF_8);

        ResourceProperties props = buildProps(cookieFile, false, false, false, List.of("127.0.0.1"));
        HttpAcademicFetcher fetcher = newFetcher(props, () -> "JSESSIONID=unused");

        assertThatThrownBy(() -> fetcher.fetch(buildRequest("TASK-HTTP-DENY")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("HTTPS");
        assertThat(totalRequests.get()).isZero();
    }

    @Test
    void shouldRejectNonAllowlistedHostBeforeSendingCookie() throws Exception {
        Path cookieFile = tempDir.resolve("jwxt_cookie.txt");
        Files.writeString(cookieFile, "JSESSIONID=secret-cookie", StandardCharsets.UTF_8);

        ResourceProperties props = buildProps(
                cookieFile, false, false, true, List.of("jwxt.cumt.edu.cn"));
        HttpAcademicFetcher fetcher = newFetcher(props, () -> "JSESSIONID=unused");

        assertThatThrownBy(() -> fetcher.fetch(buildRequest("TASK-HOST-DENY")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("白名单");
        assertThat(totalRequests.get()).isZero();
    }

    @Test
    void shouldRejectCrossOriginExportUrlBeforeSendingCookie() throws Exception {
        Path cookieFile = tempDir.resolve("jwxt_cookie.txt");
        Files.writeString(cookieFile, "JSESSIONID=secret-cookie", StandardCharsets.UTF_8);

        ResourceProperties props = buildProps(cookieFile, false, false, true, List.of("127.0.0.1"));
        props.getCollector().getHttp().setExportUrl("http://127.0.0.1:" + (port + 1) + "/export");
        HttpAcademicFetcher fetcher = newFetcher(props, () -> "JSESSIONID=unused");

        assertThatThrownBy(() -> fetcher.fetch(buildRequest("TASK-ORIGIN-DENY")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("同源");
        assertThat(totalRequests.get()).isZero();
    }

    @Test
    void shouldTriggerInteractiveLoginOnceOnHttp901AndSucceedOnRetry() throws Exception {
        Path cookieFile = tempDir.resolve("jwxt_cookie.txt");
        Files.writeString(cookieFile, "JSESSIONID=expired", StandardCharsets.UTF_8);

        ResourceProperties props = buildProps(cookieFile, true, false, true, List.of("127.0.0.1"));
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
    void shouldTriggerInteractiveLoginOn302And401And403AndNonJsonHtml() throws Exception {
        for (int status : List.of(302, 401, 403)) {
            Path cookieFile = tempDir.resolve("cookie-" + status + ".txt");
            Files.writeString(cookieFile, "JSESSIONID=expired", StandardCharsets.UTF_8);
            queryStatusForOldCookie.set(status);
            htmlBodyForOldCookie.set(null);

            ResourceProperties props = buildProps(
                    cookieFile, true, false, true, List.of("127.0.0.1"));
            AtomicInteger loginCalls = new AtomicInteger();
            HttpAcademicFetcher fetcher = newFetcher(props, () -> {
                loginCalls.incrementAndGet();
                return "JSESSIONID=fresh-" + status;
            });

            AcademicFetcher.FetchResult result = fetcher.fetch(buildRequest("TASK-STATUS-" + status));
            assertThat(result.expectedRowCount()).isEqualTo(2);
            assertThat(loginCalls.get()).isEqualTo(1);
        }

        Path htmlCookie = tempDir.resolve("cookie-html.txt");
        Files.writeString(htmlCookie, "JSESSIONID=expired", StandardCharsets.UTF_8);
        queryStatusForOldCookie.set(200);
        htmlBodyForOldCookie.set("<html><body>login required</body></html>");

        ResourceProperties htmlProps = buildProps(
                htmlCookie, true, false, true, List.of("127.0.0.1"));
        AtomicInteger htmlLoginCalls = new AtomicInteger();
        HttpAcademicFetcher htmlFetcher = newFetcher(htmlProps, () -> {
            htmlLoginCalls.incrementAndGet();
            return "JSESSIONID=fresh-html";
        });

        AcademicFetcher.FetchResult htmlResult = htmlFetcher.fetch(buildRequest("TASK-HTML"));
        assertThat(htmlResult.expectedRowCount()).isEqualTo(2);
        assertThat(htmlLoginCalls.get()).isEqualTo(1);
    }

    @Test
    void shouldTriggerInteractiveLoginWhenCookieFileMissingAndEnabled() throws Exception {
        Path missingFile = tempDir.resolve("missing_cookie.txt");
        ResourceProperties props = buildProps(missingFile, true, false, true, List.of("127.0.0.1"));
        AtomicInteger loginCalls = new AtomicInteger();
        HttpAcademicFetcher fetcher = newFetcher(props, () -> {
            loginCalls.incrementAndGet();
            return "JSESSIONID=fresh-from-login";
        });

        AcademicFetcher.FetchResult result = fetcher.fetch(buildRequest("TASK-MISSING"));
        assertThat(result.expectedRowCount()).isEqualTo(2);
        assertThat(loginCalls.get()).isEqualTo(1);
    }

    @Test
    void shouldDeduplicateConcurrentInteractiveLoginViaLoginLock() throws Exception {
        Path cookieFile = tempDir.resolve("concurrent_cookie.txt");
        Files.writeString(cookieFile, "JSESSIONID=expired", StandardCharsets.UTF_8);
        ResourceProperties props = buildProps(cookieFile, true, false, true, List.of("127.0.0.1"));
        AtomicInteger loginCalls = new AtomicInteger();
        CountDownLatch startLatch = new CountDownLatch(1);
        HttpAcademicFetcher fetcher = newFetcher(props, () -> {
            loginCalls.incrementAndGet();
            try {
                Thread.sleep(150L);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
            return "JSESSIONID=fresh-shared";
        });

        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            Future<AcademicFetcher.FetchResult> f1 = pool.submit(() -> {
                startLatch.await();
                return fetcher.fetch(buildRequest("TASK-CONC-1"));
            });
            Future<AcademicFetcher.FetchResult> f2 = pool.submit(() -> {
                startLatch.await();
                return fetcher.fetch(buildRequest("TASK-CONC-2"));
            });
            startLatch.countDown();
            assertThat(f1.get(10, TimeUnit.SECONDS).expectedRowCount()).isEqualTo(2);
            assertThat(f2.get(10, TimeUnit.SECONDS).expectedRowCount()).isEqualTo(2);
        }
        assertThat(loginCalls.get()).isEqualTo(1);
    }

    @Test
    void shouldFailFastWithoutInteractiveLoginWhenDisabled() throws Exception {
        Path cookieFile = tempDir.resolve("jwxt_cookie.txt");
        Files.writeString(cookieFile, "JSESSIONID=expired", StandardCharsets.UTF_8);

        ResourceProperties props = buildProps(cookieFile, false, false, true, List.of("127.0.0.1"));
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
        ResourceProperties props = buildProps(cookieFile, false, true, true, List.of("127.0.0.1"));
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
                                          boolean promptBeforeRound, boolean allowInsecureHttp,
                                          List<String> allowedHosts) {
        ResourceProperties props = new ResourceProperties();
        ResourceProperties.Collector collector = props.getCollector();
        collector.setInteractiveLoginOnExpired(interactiveOnExpired);
        collector.setPromptLoginBeforeRound(promptBeforeRound);
        collector.setAllowInsecureHttp(allowInsecureHttp);
        collector.setAllowedHosts(allowedHosts);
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
        totalRequests.incrementAndGet();
        String cookie = exchange.getRequestHeaders().getFirst("Cookie");
        lastCookieHeader.set(cookie);
        if (cookie == null || cookie.contains("expired")) {
            String html = htmlBodyForOldCookie.get();
            byte[] body = (html != null ? html : "session expired").getBytes(StandardCharsets.UTF_8);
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
        totalRequests.incrementAndGet();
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
