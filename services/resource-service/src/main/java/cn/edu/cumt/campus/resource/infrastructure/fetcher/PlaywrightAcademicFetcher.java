package cn.edu.cumt.campus.resource.infrastructure.fetcher;

import cn.edu.cumt.campus.resource.domain.model.CollectionScope;
import cn.edu.cumt.campus.resource.domain.port.AcademicFetcher;
import cn.edu.cumt.campus.resource.infrastructure.config.ResourceProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserContext;
import com.microsoft.playwright.BrowserType;
import com.microsoft.playwright.Download;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;
import com.microsoft.playwright.Response;
import com.microsoft.playwright.options.AriaRole;
import com.microsoft.playwright.options.SelectOption;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Instant;
import java.util.function.Supplier;

/**
 * 正方教务系统（jwxt.cumt.edu.cn/jwglxt/cdjy/cdjy_cxKxcdlb.html）Playwright 自动化采集适配器。
 * 严格遵循 BR-A-018 / BR-A-019：
 * 1) 复用已获校方授权的 storageState 登录态；
 * 2) 清空旧筛选后逐项选定目标条件并核对；
 * 3) 通过 waitForResponse 捕获 cdjy_cxKxcdlb.html?doType=query 顶层 totalResult；
 * 4) 通过 waitForDownload 将导出弹窗触发的 .xlsx 下载流强绑定落盘到当前 taskId 路径。
 */
@Component
public class PlaywrightAcademicFetcher implements AcademicFetcher {

    private static final Logger log = LoggerFactory.getLogger(PlaywrightAcademicFetcher.class);

    private final ResourceProperties properties;
    private final ObjectMapper objectMapper;
    private final Supplier<String> interactiveLoginSupplier;
    private final Object loginLock = new Object();
    private volatile long refreshSeq = 0L;

    @Autowired
    public PlaywrightAcademicFetcher(ResourceProperties properties, ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.interactiveLoginSupplier = this::launchInteractiveLogin;
    }

    PlaywrightAcademicFetcher(ResourceProperties properties, ObjectMapper objectMapper,
                              Supplier<String> interactiveLoginSupplier) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.interactiveLoginSupplier = interactiveLoginSupplier;
    }

    @Override
    public String mode() {
        return "playwright";
    }

    @Override
    public void prepareSessionForRound() {
        ResourceProperties.Collector collector = properties.getCollector();
        Path authState = Paths.get(collector.getPlaywright().getStorageStatePath());
        if (collector.isPromptLoginBeforeRound()) {
            refreshSessionInteractively(refreshSeq, true);
        } else if (collector.isInteractiveLoginOnExpired() && !Files.exists(authState)) {
            refreshSessionInteractively(refreshSeq, false);
        }
    }

    @Override
    public FetchResult fetch(FetchRequest request) {
        ResourceProperties.Collector collector = properties.getCollector();
        ResourceProperties.PlaywrightConfig cfg = collector.getPlaywright();
        URI validatedBaseUri = JwxtEndpointGuard.validateEndpoint(
                cfg.getBaseUrl(), collector.getAllowedHosts(), collector.isAllowInsecureHttp());
        Path authState = Paths.get(cfg.getStorageStatePath());
        long seenSeq = refreshSeq;
        if (!Files.exists(authState)) {
            if (collector.isInteractiveLoginOnExpired()) {
                refreshSessionInteractively(seenSeq, false);
                seenSeq = refreshSeq;
            } else {
                throw new IllegalStateException("未找到已授权教务会话文件: " + authState.toAbsolutePath()
                        + "（请先通过校方授权账号完成登录并导出 storageState）");
            }
        }

        try {
            return fetchWithState(request, cfg, validatedBaseUri, authState);
        } catch (SessionExpiredException ex) {
            if (!collector.isInteractiveLoginOnExpired()) {
                throw ex;
            }
            log.warn("Playwright 检测到教务会话失效，触发交互式重登并重试一次 taskId={} reason={}",
                    request.taskId(), ex.getMessage());
            refreshSessionInteractively(seenSeq, false);
            return fetchWithState(request, cfg, validatedBaseUri, authState);
        }
    }

    private FetchResult fetchWithState(FetchRequest request, ResourceProperties.PlaywrightConfig cfg,
                                       URI validatedBaseUri, Path authState) {
        CollectionScope scope = request.scope();
        try (Playwright playwright = Playwright.create();
             Browser browser = playwright.chromium().launch(
                     new BrowserType.LaunchOptions().setHeadless(cfg.isHeadless()));
             BrowserContext context = browser.newContext(
                     new Browser.NewContextOptions()
                             .setStorageStatePath(authState)
                             .setAcceptDownloads(true))) {

            Page page = context.newPage();
            page.navigate(validatedBaseUri.toString());
            page.waitForLoadState();

            // 1. 核对未跳回统一身份认证登录页
            if (!page.url().contains("cdjy_cxKxcdlb")) {
                throw new SessionExpiredException("教务会话已失效，当前重定向地址: " + page.url());
            }

            // 2. 设置筛选条件（下拉框 + 清空后点选周次/星期/双节段）
            selectOptionByLabel(page, "select[name='xnm'], #xnm", scope.toZfYearCode());
            selectOptionByLabel(page, "select[name='xqm'], #xqm", scope.toZfTermCode());
            selectOptionByText(page, "select[name='xqh_id'], #xqh_id", scope.campus());
            selectOptionByText(page, "select[name='lh'], #lh", request.academicBuildingCode());
            selectOptionByText(page, "select[name='cdlb_id'], #cdlb_id", scope.venueCategory());

            // 清空周次、星期、节次旧选中态
            Locator clearButtons = page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("清空"));
            int clearCount = clearButtons.count();
            for (int i = 0; i < clearCount; i++) {
                clearButtons.nth(i).click();
            }

            // 点选目标周次、星期、双节段
            page.locator("#zcd_table td, .zcd-item").getByText(String.valueOf(scope.week()),
                    new Locator.GetByTextOptions().setExact(true)).first().click();
            page.locator("#xqj_table td, .xqj-item").getByText(String.valueOf(scope.weekday()),
                    new Locator.GetByTextOptions().setExact(true)).first().click();
            for (int p : scope.periods()) {
                page.locator("#jcd_table td, .jcd-item").getByText(String.valueOf(p),
                        new Locator.GetByTextOptions().setExact(true)).first().click();
            }

            // 3. 点击“查询”并捕获后端 JSON 响应，读取顶层 totalResult (BR-A-019)
            Response queryResp = page.waitForResponse(
                    resp -> resp.url().contains("cdjy_cxKxcdlb")
                            && resp.url().contains("doType=query")
                            && resp.status() == 200,
                    new Page.WaitForResponseOptions().setTimeout(cfg.getQueryTimeoutMs()),
                    () -> page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("查询")).click()
            );
            JsonNode root = objectMapper.readTree(queryResp.text());
            int expectedRowCount = root.path("totalResult").asInt(0);
            Instant capturedAt = Instant.now();

            // 4. 点击页面“导出”打开通用导出配置弹窗，再点击弹窗确认导出并强绑定下载流 (BR-A-018)
            page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("导出")).first().click();
            Locator confirmExportBtn = page.locator(".modal-footer button:has-text('导出'), #btn_dc").last();
            confirmExportBtn.waitFor(new Locator.WaitForOptions().setTimeout(cfg.getQueryTimeoutMs()));

            Files.createDirectories(request.targetRawFilePath().getParent());
            Download download = page.waitForDownload(
                    new Page.WaitForDownloadOptions().setTimeout(cfg.getDownloadTimeoutMs()),
                    confirmExportBtn::click
            );
            download.saveAs(request.targetRawFilePath());

            log.info("Playwright 采集完成 taskId={} expectedRowCount={} rawFile={}",
                    request.taskId(), expectedRowCount, request.targetRawFilePath());
            return new FetchResult(request.targetRawFilePath(), expectedRowCount, capturedAt);
        } catch (SessionExpiredException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new IllegalStateException("Playwright 教务采集失败: " + ex.getMessage(), ex);
        }
    }

    void refreshSessionInteractively(long seenSeq, boolean force) {
        synchronized (loginLock) {
            if (!force && refreshSeq != seenSeq) {
                return;
            }
            String freshCookie = interactiveLoginSupplier.get();
            if (freshCookie == null || freshCookie.isBlank()) {
                throw new IllegalStateException("交互式教务登录未返回有效会话");
            }
            refreshSeq++;
        }
    }

    long currentRefreshSeq() {
        return refreshSeq;
    }

    private String launchInteractiveLogin() {
        ResourceProperties.Collector collector = properties.getCollector();
        String targetUrl = collector.getPlaywright().getBaseUrl();
        Path statePath = Paths.get(collector.getPlaywright().getStorageStatePath());
        Path cookiePath = Paths.get(collector.getHttp().getCookieFilePath());
        return JwxtInteractiveLoginMain.interactiveLogin(
                targetUrl, statePath, cookiePath, 180_000L, collector.isAllowInsecureHttp());
    }

    private void selectOptionByLabel(Page page, String selector, String value) {
        Locator loc = page.locator(selector).first();
        if (loc.count() > 0) {
            loc.selectOption(value);
        }
    }

    private void selectOptionByText(Page page, String selector, String label) {
        Locator loc = page.locator(selector).first();
        if (loc.count() > 0) {
            loc.selectOption(new SelectOption().setLabel(label));
        }
    }

    static class SessionExpiredException extends IllegalStateException {
        SessionExpiredException(String message) {
            super(message);
        }
    }
}
