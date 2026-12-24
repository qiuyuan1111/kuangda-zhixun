package cn.edu.cumt.campus.resource.infrastructure.fetcher;

import com.microsoft.playwright.options.Cookie;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link JwxtInteractiveLoginMain} 纯函数回归测试（覆盖 /jwglxt/ Cookie 作用域与目标页判定）。
 */
class JwxtInteractiveLoginMainTest {

    @Test
    void buildCookieQueryUrlsIncludesJwglxtAndRespectsHttpOptIn() {
        URI httpsTarget = URI.create(
                "https://jwxt.cumt.edu.cn/jwglxt/cdjy/cdjy_cxKxcdlb.html?gnmkdm=N2155&layout=default");
        List<String> strictUrls = JwxtInteractiveLoginMain.buildCookieQueryUrls(httpsTarget, false);
        assertTrue(strictUrls.contains(httpsTarget.toString()));
        assertTrue(strictUrls.contains("https://jwxt.cumt.edu.cn/jwglxt/"));
        assertFalse(strictUrls.stream().anyMatch(u -> u.startsWith("http://")));

        URI httpTarget = URI.create(
                "http://jwxt.cumt.edu.cn/jwglxt/cdjy/cdjy_cxKxcdlb.html?gnmkdm=N2155&layout=default");
        List<String> optInUrls = JwxtInteractiveLoginMain.buildCookieQueryUrls(httpTarget, true);
        assertTrue(optInUrls.contains(httpTarget.toString()));
        assertTrue(optInUrls.contains("https://jwxt.cumt.edu.cn/jwglxt/"));
        assertTrue(optInUrls.contains("http://jwxt.cumt.edu.cn/jwglxt/"));
        assertEquals(3, optInUrls.size());
    }

    @Test
    void formatCookieHeaderPreservesJsessionIdAndDeduplicates() {
        Cookie jsessionOld = new Cookie("JSESSIONID", "old-session");
        Cookie route = new Cookie("route", "route-val");
        Cookie jsessionNew = new Cookie("JSESSIONID", "new-session");
        Cookie blankValue = new Cookie("empty", "   ");
        Cookie blankName = new Cookie(" ", "ignored");

        String header = JwxtInteractiveLoginMain.formatCookieHeader(
                List.of(jsessionOld, route, jsessionNew, blankValue, blankName));
        assertEquals("JSESSIONID=new-session; route=route-val", header);
        assertEquals("", JwxtInteractiveLoginMain.formatCookieHeader(List.of()));
    }

    @Test
    void isTargetJwxtPageChecksSchemeHostAndPath() {
        String httpsQuery = "https://jwxt.cumt.edu.cn/jwglxt/cdjy/cdjy_cxKxcdlb.html?gnmkdm=N2155";
        String httpQuery = "http://jwxt.cumt.edu.cn/jwglxt/cdjy/cdjy_cxKxcdlb.html?gnmkdm=N2155";
        String loginPage = "https://jwxt.cumt.edu.cn/jwglxt/xtgl/login_slogin.html";
        String wrongHost = "https://evil.example.com/jwglxt/cdjy/cdjy_cxKxcdlb.html";

        assertTrue(JwxtInteractiveLoginMain.isTargetJwxtPage(httpsQuery, false));
        assertFalse(JwxtInteractiveLoginMain.isTargetJwxtPage(httpQuery, false));
        assertTrue(JwxtInteractiveLoginMain.isTargetJwxtPage(httpQuery, true));
        assertFalse(JwxtInteractiveLoginMain.isTargetJwxtPage(loginPage, true));
        assertFalse(JwxtInteractiveLoginMain.isTargetJwxtPage(wrongHost, true));
    }
}
