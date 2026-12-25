package cn.edu.cumt.campus.resource.infrastructure.fetcher;

import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserContext;
import com.microsoft.playwright.BrowserType;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;
import com.microsoft.playwright.options.Cookie;
import com.microsoft.playwright.options.WaitForSelectorState;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 矿大教务系统本地交互式登录会话保存工具（仅限本机开发调试使用，严禁提交生成的会话文件）。
 * 默认仅允许 HTTPS 教务地址；不存储任何账号密码，不绕过验证码；会话输出至 .gitignore 忽略目录。
 */
public final class JwxtInteractiveLoginMain {

    private static final Logger log = LoggerFactory.getLogger(JwxtInteractiveLoginMain.class);
    private static final String EXPECTED_HOST = JwxtEndpointGuard.DEFAULT_JWXT_HOST;
    private static final String DEFAULT_TARGET_URL =
            "https://jwxt.cumt.edu.cn/jwglxt/cdjy/cdjy_cxKxcdlb.html?gnmkdm=N2155&layout=default";
    private static final String DEFAULT_STATE_PATH = "./data/collector/jwxt_auth_state.json";
    private static final String DEFAULT_COOKIE_PATH = "./data/collector/jwxt_cookie.txt";
    private static final String AUTHENTICATED_SELECTOR =
            "select[name='xnm'], #xnm, select[name='lh'], #lh, #zcd_table";
    private static final long LOGIN_TIMEOUT_MS = 180_000L;
    private static final double DOM_CHECK_TIMEOUT_MS = 15_000D;

    private JwxtInteractiveLoginMain() {
    }

    /**
     * 命令行入口：打开可见浏览器供用户输入账号密码与验证码，成功后安全落盘会话文件。
     * 仅当显式设置环境变量 JWXT_ALLOW_INSECURE_HTTP=true 时允许 HTTP（仅限本机/受信网络）。
     */
    public static void main(String[] args) {
        String targetUrl = (args.length >= 1 && !args[0].isBlank()) ? args[0] : DEFAULT_TARGET_URL;
        Path statePath = Paths.get((args.length >= 2 && !args[1].isBlank()) ? args[1] : DEFAULT_STATE_PATH)
                .toAbsolutePath().normalize();
        Path cookiePath = Paths.get((args.length >= 3 && !args[2].isBlank()) ? args[2] : DEFAULT_COOKIE_PATH)
                .toAbsolutePath().normalize();
        boolean allowInsecureHttp = Boolean.parseBoolean(System.getenv("JWXT_ALLOW_INSECURE_HTTP"));
        interactiveLogin(targetUrl, statePath, cookiePath, LOGIN_TIMEOUT_MS, allowInsecureHttp);
    }

    /**
     * 打开可见 Chromium 浏览器窗口等待用户手动登录教务系统（默认仅允许 HTTPS，最长等待 3 分钟）。
     */
    public static String interactiveLogin(String targetUrl, Path statePath, Path cookiePath) {
        return interactiveLogin(targetUrl, statePath, cookiePath, LOGIN_TIMEOUT_MS, false);
    }

    /**
     * 打开可见 Chromium 浏览器窗口等待用户手动登录教务系统（可指定超时与显式 HTTP opt-in）。
     */
    public static String interactiveLogin(String targetUrl, Path statePath, Path cookiePath,
                                          long timeoutMs, boolean allowInsecureHttp) {
        String effectiveUrl = (targetUrl == null || targetUrl.isBlank()) ? DEFAULT_TARGET_URL : targetUrl;
        URI targetUri = JwxtEndpointGuard.validateEndpoint(
                effectiveUrl, List.of(EXPECTED_HOST), allowInsecureHttp);
        if ("http".equalsIgnoreCase(targetUri.getScheme())) {
            log.warn("警告：已显式开启 JWXT_ALLOW_INSECURE_HTTP=true，教务交互登录使用明文 HTTP，"
                    + "仅限本机或受信校园网络调试使用，用完请及时清理本地会话文件");
        }

        Path normalizedState = statePath.toAbsolutePath().normalize();
        Path normalizedCookie = cookiePath.toAbsolutePath().normalize();
        ensureParentDirectory(normalizedState);
        ensureParentDirectory(normalizedCookie);

        log.info("即将打开可见浏览器窗口，请手动完成矿大教务系统登录（最长等待 {} 秒）",
                Math.max(1L, timeoutMs / 1000L));
        try (Playwright playwright = Playwright.create();
             Browser browser = playwright.chromium().launch(new BrowserType.LaunchOptions().setHeadless(false));
             BrowserContext context = browser.newContext()) {

            Page page = context.newPage();
            page.navigate(targetUri.toString());

            page.waitForURL(url -> isTargetJwxtPage(url, allowInsecureHttp),
                    new Page.WaitForURLOptions().setTimeout(timeoutMs));
            page.waitForLoadState();
            verifyAuthenticatedPage(page);

            List<String> cookieQueryUrls = buildCookieQueryUrls(targetUri, allowInsecureHttp);
            List<Cookie> cookies = context.cookies(cookieQueryUrls);
            String cookieHeader = formatCookieHeader(cookies);
            if (cookieHeader.isBlank()) {
                throw new IllegalStateException("教务登录完成但未获取到有效会话 Cookie，放弃覆盖既有会话文件");
            }

            writeAtomicallyWithRestrictedPermissions(normalizedState, normalizedCookie, context, cookieHeader);

            log.info("登录成功，会话文件仅保存在本机忽略目录（严禁提交到 Git，用完建议及时删除）");
            log.info("storageState path={}", normalizedState);
            log.info("cookie file path={}", normalizedCookie);
            return cookieHeader;
        } catch (IOException ex) {
            throw new IllegalStateException("写入教务登录会话文件失败: " + ex.getMessage(), ex);
        }
    }

    private static void verifyAuthenticatedPage(Page page) {
        page.locator(AUTHENTICATED_SELECTOR).first()
                .waitFor(new Locator.WaitForOptions()
                        .setState(WaitForSelectorState.ATTACHED)
                        .setTimeout(DOM_CHECK_TIMEOUT_MS));
        Locator passwordInputs = page.locator("input[type='password']:visible");
        if (passwordInputs.count() > 0) {
            throw new IllegalStateException("教务页面仍存在可见密码输入框，未确认已登录，放弃覆盖会话文件");
        }
    }

    private static void writeAtomicallyWithRestrictedPermissions(Path statePath, Path cookiePath,
                                                                BrowserContext context,
                                                                String cookieHeader) throws IOException {
        Path stateTmp = statePath.resolveSibling(statePath.getFileName() + ".tmp");
        Path cookieTmp = cookiePath.resolveSibling(cookiePath.getFileName() + ".tmp");
        try {
            context.storageState(new BrowserContext.StorageStateOptions().setPath(stateTmp));
            JwxtEndpointGuard.restrictOwnerOnlyPermissions(stateTmp);
            Files.writeString(cookieTmp, cookieHeader, StandardCharsets.UTF_8);
            JwxtEndpointGuard.restrictOwnerOnlyPermissions(cookieTmp);
            Files.move(stateTmp, statePath, StandardCopyOption.REPLACE_EXISTING);
            Files.move(cookieTmp, cookiePath, StandardCopyOption.REPLACE_EXISTING);
            JwxtEndpointGuard.restrictOwnerOnlyPermissions(statePath);
            JwxtEndpointGuard.restrictOwnerOnlyPermissions(cookiePath);
        } finally {
            Files.deleteIfExists(stateTmp);
            Files.deleteIfExists(cookieTmp);
        }
    }

    private static void ensureParentDirectory(Path path) {
        Path parent = path.getParent();
        if (parent == null) {
            return;
        }
        try {
            Files.createDirectories(parent);
        } catch (IOException ex) {
            throw new IllegalStateException("创建教务会话目录失败: " + parent, ex);
        }
    }

    static List<String> buildCookieQueryUrls(URI targetUri, boolean allowInsecureHttp) {
        Set<String> urls = new LinkedHashSet<>();
        if (targetUri != null) {
            urls.add(targetUri.toString());
        }
        urls.add("https://" + EXPECTED_HOST + "/jwglxt/");
        if (allowInsecureHttp) {
            urls.add("http://" + EXPECTED_HOST + "/jwglxt/");
        }
        return new ArrayList<>(urls);
    }

    static String formatCookieHeader(List<Cookie> cookies) {
        if (cookies == null || cookies.isEmpty()) {
            return "";
        }
        Map<String, String> byName = new LinkedHashMap<>();
        for (Cookie cookie : cookies) {
            if (cookie == null || cookie.name == null || cookie.name.isBlank()
                    || cookie.value == null || cookie.value.isBlank()) {
                continue;
            }
            byName.put(cookie.name.trim(), cookie.value.trim());
        }
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> entry : byName.entrySet()) {
            if (!sb.isEmpty()) {
                sb.append("; ");
            }
            sb.append(entry.getKey()).append('=').append(entry.getValue());
        }
        return sb.toString();
    }

    static boolean isTargetJwxtPage(String url) {
        return isTargetJwxtPage(url, false);
    }

    static boolean isTargetJwxtPage(String url, boolean allowInsecureHttp) {
        if (url == null || url.isBlank()) {
            return false;
        }
        try {
            URI u = URI.create(url);
            String scheme = u.getScheme() == null ? "" : u.getScheme().toLowerCase(Locale.ROOT);
            boolean schemeOk = "https".equals(scheme) || (allowInsecureHttp && "http".equals(scheme));
            String path = u.getPath() == null ? "" : u.getPath().toLowerCase(Locale.ROOT);
            return schemeOk
                    && EXPECTED_HOST.equalsIgnoreCase(u.getHost())
                    && path.contains("cdjy_cxkxcdlb")
                    && !path.contains("login");
        } catch (IllegalArgumentException ex) {
            log.debug("忽略非法的教务回调 URL");
            return false;
        }
    }
}
