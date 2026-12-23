package cn.edu.cumt.campus.resource.infrastructure.fetcher;

import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserContext;
import com.microsoft.playwright.BrowserType;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;
import com.microsoft.playwright.options.Cookie;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.stream.Collectors;

/**
 * 矿大教务系统本地交互式登录会话保存工具（仅限本机开发调试使用，严禁提交生成的会话文件）。
 * 不存储任何账号密码，不绕过验证码；会话输出至 .gitignore 已忽略的 data/collector/ 目录。
 */
public final class JwxtInteractiveLoginMain {

    private static final Logger log = LoggerFactory.getLogger(JwxtInteractiveLoginMain.class);
    private static final String EXPECTED_HOST = "jwxt.cumt.edu.cn";
    private static final String DEFAULT_TARGET_URL =
            "http://jwxt.cumt.edu.cn/jwglxt/cdjy/cdjy_cxKxcdlb.html?gnmkdm=N2155&layout=default";
    private static final String DEFAULT_STATE_PATH = "./data/collector/jwxt_auth_state.json";
    private static final String DEFAULT_COOKIE_PATH = "./data/collector/jwxt_cookie.txt";
    private static final long LOGIN_TIMEOUT_MS = 180_000L;

    private JwxtInteractiveLoginMain() {
    }

    /**
     * 命令行入口：打开可见浏览器供用户输入账号密码与验证码，成功后保存会话文件。
     */
    public static void main(String[] args) {
        String targetUrl = (args.length >= 1 && !args[0].isBlank()) ? args[0] : DEFAULT_TARGET_URL;
        Path statePath = Paths.get((args.length >= 2 && !args[1].isBlank()) ? args[1] : DEFAULT_STATE_PATH)
                .toAbsolutePath().normalize();
        Path cookiePath = Paths.get((args.length >= 3 && !args[2].isBlank()) ? args[2] : DEFAULT_COOKIE_PATH)
                .toAbsolutePath().normalize();
        interactiveLogin(targetUrl, statePath, cookiePath);
    }

    /**
     * 打开可见 Chromium 浏览器窗口等待用户手动登录教务系统（默认等待 3 分钟），
     * 登录后保存 storageState 与 Cookie 文件（不打印任何凭据或 Cookie 内容）。
     */
    public static String interactiveLogin(String targetUrl, Path statePath, Path cookiePath) {
        return interactiveLogin(targetUrl, statePath, cookiePath, LOGIN_TIMEOUT_MS);
    }

    /**
     * 打开可见 Chromium 浏览器窗口等待用户手动登录教务系统（可指定超时毫秒数），
     * 登录后保存 storageState 与 Cookie 文件并返回 Cookie 请求头字符串。
     */
    public static String interactiveLogin(String targetUrl, Path statePath, Path cookiePath, long timeoutMs) {
        String effectiveUrl = (targetUrl == null || targetUrl.isBlank()) ? DEFAULT_TARGET_URL : targetUrl;
        URI targetUri = URI.create(effectiveUrl);
        if (!EXPECTED_HOST.equalsIgnoreCase(targetUri.getHost())) {
            throw new IllegalArgumentException("仅允许访问矿大教务主机: " + EXPECTED_HOST);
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
            page.navigate(effectiveUrl);

            page.waitForURL(JwxtInteractiveLoginMain::isTargetJwxtPage,
                    new Page.WaitForURLOptions().setTimeout(timeoutMs));
            page.waitForLoadState();

            context.storageState(new BrowserContext.StorageStateOptions().setPath(normalizedState));

            List<Cookie> cookies = context.cookies(
                    List.of("http://" + EXPECTED_HOST, "https://" + EXPECTED_HOST));
            String cookieHeader = cookies.stream()
                    .map(c -> c.name + "=" + c.value)
                    .collect(Collectors.joining("; "));
            if (cookieHeader.isBlank()) {
                throw new IllegalStateException("教务登录完成但未获取到有效会话 Cookie");
            }
            Files.writeString(normalizedCookie, cookieHeader, StandardCharsets.UTF_8);

            log.info("登录成功，会话文件仅保存在本机忽略目录（严禁提交到 Git）");
            log.info("storageState path={}", normalizedState);
            log.info("cookie file path={}", normalizedCookie);
            return cookieHeader;
        } catch (IOException ex) {
            throw new IllegalStateException("写入教务登录会话文件失败: " + ex.getMessage(), ex);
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

    static boolean isTargetJwxtPage(String url) {
        if (url == null || url.isBlank()) {
            return false;
        }
        try {
            URI u = URI.create(url);
            return EXPECTED_HOST.equalsIgnoreCase(u.getHost())
                    && u.getPath() != null
                    && u.getPath().contains("cdjy_cxKxcdlb");
        } catch (IllegalArgumentException ex) {
            log.debug("忽略非法的教务回调 URL");
            return false;
        }
    }
}
