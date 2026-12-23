package cn.edu.cumt.campus.resource.infrastructure.fetcher;

import cn.edu.cumt.campus.resource.domain.model.CollectionScope;
import cn.edu.cumt.campus.resource.domain.port.AcademicFetcher;
import cn.edu.cumt.campus.resource.infrastructure.config.ResourceProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link PlaywrightAcademicFetcher} 与 {@link JwxtInteractiveLoginMain} 安全校验及并发去重单元测试。
 */
class PlaywrightAcademicFetcherTest {

    @TempDir
    Path tempDir;

    @Test
    void shouldRejectInsecureHttpByDefault() {
        ResourceProperties props = buildProps(
                "http://jwxt.cumt.edu.cn/jwglxt/cdjy/cdjy_cxKxcdlb.html?gnmkdm=N2155",
                false, false, false);
        PlaywrightAcademicFetcher fetcher = new PlaywrightAcademicFetcher(
                props, new ObjectMapper(), () -> "JSESSIONID=unused");

        assertThatThrownBy(() -> fetcher.fetch(buildRequest("TASK-PW-HTTP")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("HTTPS");
    }

    @Test
    void shouldRejectNonAllowlistedHost() {
        ResourceProperties props = buildProps(
                "https://evil.example.com/jwglxt/cdjy/cdjy_cxKxcdlb.html",
                false, false, false);
        PlaywrightAcademicFetcher fetcher = new PlaywrightAcademicFetcher(
                props, new ObjectMapper(), () -> "JSESSIONID=unused");

        assertThatThrownBy(() -> fetcher.fetch(buildRequest("TASK-PW-HOST")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("白名单");
    }

    @Test
    void shouldPromptLoginOnceOnPrepareSessionWhenEnabled() {
        ResourceProperties props = buildProps(
                "https://jwxt.cumt.edu.cn/jwglxt/cdjy/cdjy_cxKxcdlb.html?gnmkdm=N2155",
                false, true, false);
        AtomicInteger calls = new AtomicInteger();
        PlaywrightAcademicFetcher fetcher = new PlaywrightAcademicFetcher(props, new ObjectMapper(), () -> {
            calls.incrementAndGet();
            return "JSESSIONID=pw-fresh";
        });

        fetcher.prepareSessionForRound();
        assertThat(calls.get()).isEqualTo(1);
        assertThat(fetcher.currentRefreshSeq()).isEqualTo(1L);
    }

    @Test
    void shouldDeduplicateConcurrentRefreshSessionInteractively() throws Exception {
        ResourceProperties props = buildProps(
                "https://jwxt.cumt.edu.cn/jwglxt/cdjy/cdjy_cxKxcdlb.html?gnmkdm=N2155",
                true, false, false);
        AtomicInteger calls = new AtomicInteger();
        CountDownLatch startLatch = new CountDownLatch(1);
        PlaywrightAcademicFetcher fetcher = new PlaywrightAcademicFetcher(props, new ObjectMapper(), () -> {
            calls.incrementAndGet();
            try {
                Thread.sleep(150L);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
            return "JSESSIONID=pw-shared";
        });
        long seenSeq = fetcher.currentRefreshSeq();

        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            Future<?> f1 = pool.submit(() -> {
                startLatch.await();
                fetcher.refreshSessionInteractively(seenSeq, false);
                return null;
            });
            Future<?> f2 = pool.submit(() -> {
                startLatch.await();
                fetcher.refreshSessionInteractively(seenSeq, false);
                return null;
            });
            startLatch.countDown();
            f1.get(10, TimeUnit.SECONDS);
            f2.get(10, TimeUnit.SECONDS);
        }

        assertThat(calls.get()).isEqualTo(1);
        assertThat(fetcher.currentRefreshSeq()).isEqualTo(1L);
    }

    @Test
    void shouldValidateTargetUrlSchemeAndLoginPath() {
        assertThat(JwxtInteractiveLoginMain.isTargetJwxtPage(
                "https://jwxt.cumt.edu.cn/jwglxt/cdjy/cdjy_cxKxcdlb.html?gnmkdm=N2155", false))
                .isTrue();
        assertThat(JwxtInteractiveLoginMain.isTargetJwxtPage(
                "http://jwxt.cumt.edu.cn/jwglxt/cdjy/cdjy_cxKxcdlb.html?gnmkdm=N2155", false))
                .isFalse();
        assertThat(JwxtInteractiveLoginMain.isTargetJwxtPage(
                "http://jwxt.cumt.edu.cn/jwglxt/cdjy/cdjy_cxKxcdlb.html?gnmkdm=N2155", true))
                .isTrue();
        assertThat(JwxtInteractiveLoginMain.isTargetJwxtPage(
                "https://jwxt.cumt.edu.cn/jwglxt/xtgl/login_slogin.html?redirect=cdjy_cxKxcdlb", true))
                .isFalse();
    }

    private ResourceProperties buildProps(String baseUrl, boolean interactiveOnExpired,
                                          boolean promptBeforeRound, boolean allowInsecureHttp) {
        ResourceProperties props = new ResourceProperties();
        ResourceProperties.Collector collector = props.getCollector();
        collector.setInteractiveLoginOnExpired(interactiveOnExpired);
        collector.setPromptLoginBeforeRound(promptBeforeRound);
        collector.setAllowInsecureHttp(allowInsecureHttp);
        collector.getPlaywright().setBaseUrl(baseUrl);
        collector.getPlaywright().setStorageStatePath(tempDir.resolve("state.json").toString());
        return props;
    }

    private AcademicFetcher.FetchRequest buildRequest(String taskId) {
        CollectionScope scope = new CollectionScope("2026-2027-1", "南湖校区", 15, 3, "B2", "公用多媒体",
                List.of(3, 4));
        return new AcademicFetcher.FetchRequest(taskId, LocalDate.of(2026, 12, 23), scope, "博2",
                tempDir.resolve(taskId + ".xlsx"));
    }
}
