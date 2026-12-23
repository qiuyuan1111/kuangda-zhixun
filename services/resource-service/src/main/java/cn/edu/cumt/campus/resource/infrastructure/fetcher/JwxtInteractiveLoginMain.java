package cn.edu.cumt.campus.resource.infrastructure.fetcher;

import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserContext;
import com.microsoft.playwright.BrowserType;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;
import com.microsoft.playwright.options.Cookie;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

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
            "https://jwxt.cumt.edu.cn/jwglxt/cdjy/cdjy_cxKxcdlb.html?gnmkdm=N2155&layout=default";
    private static final String DEFAULT_STATE_PATH = "./data/collector/jwxt_auth_state.json";
    private static final String DEFAULT_COOKIE_PATH = "./data/collector/jwxt_cookie.txt";
    private static final long LOGIN_TIMEOUT_MS = 180_000L;

    private JwxtInteractiveLoginMain() {
    }

    public static void main(String[] args) throws Exception {
        String targetUrl = (args.length >= 1 && !args[0].isBlank()) ? args[0] : DEFAULT_TARGET_URL;
        URI targetUri = URI.create(targetUrl);
        if (!EXPECTED_HOST.equalsIgnoreCase(targetUri.getHost())) {
            throw new IllegalArgumentException("仅允许访问矿大教务主机: " + EXPECTED_HOST);
        }

        Path statePath = Paths.get((args.length >= 2 && !args[1].isBlank()) ? args[1] : DEFAULT_STATE_PATH)
                .toAbsolutePath().normalize();
        Path cookiePath = Paths.get((args.length >= 3 && !args[2].isBlank()) ? args[2] : DEFAULT_COOKIE_PATH)
                .toAbsolutePath().normalize();

        Files.createDirectories(statePath.getParent());
        Files.createDirectories(cookiePath.getParent());

        log.info("即将打开可见浏览器窗口，请手动完成矿大教务系统登录（最长等待 3 分钟）");
        try (Playwright playwright = Playwright.create();
             Browser browser = playwright.chromium().launch(new BrowserType.LaunchOptions().setHeadless(false));
             BrowserContext context = browser.newContext()) {

            Page page = context.newPage();
            page.navigate(targetUrl);

            page.waitForURL(url -> isTargetJwxtPage(url),
                    new Page.WaitForURLOptions().setTimeout(LOGIN_TIMEOUT_MS));
            page.waitForLoadState();

            context.storageState(new BrowserContext.StorageStateOptions().setPath(statePath));

            List<Cookie> cookies = context.cookies(List.of("https://" + EXPECTED_HOST, "http://" + EXPECTED_HOST));
            String cookieHeader = cookies.stream()
                    .map(c -> c.name + "=" + c.value)
                    .collect(Collectors.joining("; "));
            Files.writeString(cookiePath, cookieHeader, StandardCharsets.UTF_8);

            log.info("登录成功，会话文件仅保存在本机忽略目录（严禁提交到 Git）");
            log.info("storageState path={}", statePath);
            log.info("cookie file path={}", cookiePath);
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
