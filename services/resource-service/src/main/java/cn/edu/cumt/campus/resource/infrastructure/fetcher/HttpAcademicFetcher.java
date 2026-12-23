package cn.edu.cumt.campus.resource.infrastructure.fetcher;

import cn.edu.cumt.campus.resource.domain.model.CollectionScope;
import cn.edu.cumt.campus.resource.domain.port.AcademicFetcher;
import cn.edu.cumt.campus.resource.infrastructure.config.ResourceProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.StringJoiner;
import java.util.function.Supplier;

/**
 * 正方教务系统（jwxt.cumt.edu.cn）纯 HTTP 直调采集适配器（JDK 21 原生 HttpClient）。
 * 1) POST cdjy_cxKxcdlb.html?doType=query&gnmkdm=N2155 获取顶层 totalResult (BR-A-019)；
 * 2) POST 正方导出接口（携带 dcclbh=JW_N2155_CXKXJS 与相同筛选条件）流式下载官方 .xlsx 原件并落盘。
 */
@Component
public class HttpAcademicFetcher implements AcademicFetcher {

    private static final Logger log = LoggerFactory.getLogger(HttpAcademicFetcher.class);
    private static final int HTTP_OK = 200;
    private static final int HTTP_FOUND = 302;
    private static final int HTTP_UNAUTHORIZED = 401;
    private static final int HTTP_FORBIDDEN = 403;
    private static final int HTTP_JWXT_SESSION_EXPIRED = 901;

    private static final List<String> DEFAULT_EXPORT_COLS = List.of(
            "cdbh@场地编号",
            "cdmc@场地名称",
            "xqmc@校区",
            "cdlbmc@场地类别",
            "zws@座位数",
            "kszws1@考试座位数",
            "lh@楼号",
            "lch@楼层号",
            "cdjylx@场地借用类型",
            "bz@场地备注信息",
            "sfkjy@是否可借用",
            "sfkpk@是否可排课"
    );

    private final ResourceProperties properties;
    private final ObjectMapper objectMapper;
    private final Supplier<String> interactiveLoginSupplier;
    private final Object loginLock = new Object();
    /** 运行期热更新的教务会话 Cookie（优先于配置文件/环境变量，开发阶段无需重启服务） */
    private volatile String runtimeCookieOverride;

    /**
     * Spring 装配构造器，默认通过可见浏览器窗口执行交互式教务重登。
     */
    @Autowired
    public HttpAcademicFetcher(ResourceProperties properties, ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.interactiveLoginSupplier = this::launchInteractiveLogin;
    }

    HttpAcademicFetcher(ResourceProperties properties, ObjectMapper objectMapper,
                        Supplier<String> interactiveLoginSupplier) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.interactiveLoginSupplier = interactiveLoginSupplier;
    }

    /**
     * 运行期热更新教务会话 Cookie（不打印 Cookie 内容）。
     */
    public void updateRuntimeCookie(String cookie) {
        this.runtimeCookieOverride = (cookie == null) ? null : cookie.trim();
    }

    /**
     * 判断当前是否已持有非空教务会话 Cookie（内存热更新 -> 环境变量 -> Cookie 文件）。
     */
    public boolean hasActiveCookie() {
        String c = resolveCookie();
        return c != null && !c.isBlank();
    }

    private String resolveCookie() {
        if (runtimeCookieOverride != null && !runtimeCookieOverride.isBlank()) {
            return runtimeCookieOverride;
        }
        ResourceProperties.HttpConfig cfg = properties.getCollector().getHttp();
        if (cfg.getCookie() != null && !cfg.getCookie().isBlank()) {
            return cfg.getCookie().trim();
        }
        String cookieFilePath = cfg.getCookieFilePath();
        if (cookieFilePath == null || cookieFilePath.isBlank()) {
            return "";
        }
        Path path = Paths.get(cookieFilePath);
        if (!Files.exists(path) || !Files.isRegularFile(path)) {
            return "";
        }
        try {
            return Files.readString(path, StandardCharsets.UTF_8).trim();
        } catch (IOException ex) {
            log.warn("读取教务 Cookie 文件失败 path={} reason={}", path, ex.getMessage());
            return "";
        }
    }

    @Override
    public String mode() {
        return "http";
    }

    @Override
    public void prepareSessionForRound() {
        ResourceProperties.Collector collector = properties.getCollector();
        if (collector.isPromptLoginBeforeRound()) {
            refreshSessionInteractively(resolveCookie(), true);
        } else if (collector.isInteractiveLoginOnExpired() && !hasActiveCookie()) {
            refreshSessionInteractively(null, false);
        }
    }

    @Override
    public FetchResult fetch(FetchRequest request) {
        ResourceProperties.Collector collector = properties.getCollector();
        ResourceProperties.HttpConfig cfg = collector.getHttp();
        String activeCookie = resolveCookie();
        if (activeCookie == null || activeCookie.isBlank()) {
            if (collector.isInteractiveLoginOnExpired()) {
                activeCookie = refreshSessionInteractively(null, false);
            } else {
                throw new IllegalStateException(
                        "未配置教务授权会话 Cookie（请设置 JWXT_COOKIE、写入 JWXT_COOKIE_FILE，"
                                + "或开启 JWXT_INTERACTIVE_LOGIN_ON_EXPIRED=true）");
            }
        }

        try {
            return fetchWithCookie(request, cfg, activeCookie);
        } catch (SessionExpiredException ex) {
            if (!collector.isInteractiveLoginOnExpired()) {
                throw ex;
            }
            log.warn("检测到教务会话失效，准备触发交互式重登并重试一次 taskId={} reason={}",
                    request.taskId(), ex.getMessage());
            String freshCookie = refreshSessionInteractively(activeCookie, false);
            return fetchWithCookie(request, cfg, freshCookie);
        }
    }

    private FetchResult fetchWithCookie(FetchRequest request, ResourceProperties.HttpConfig cfg,
                                        String activeCookie) {
        ResourceProperties.Collector collector = properties.getCollector();
        URI queryUri = JwxtEndpointGuard.validateEndpoint(
                cfg.getQueryUrl(), collector.getAllowedHosts(), collector.isAllowInsecureHttp());
        URI exportUri = JwxtEndpointGuard.validateEndpoint(
                cfg.getExportUrl(), collector.getAllowedHosts(), collector.isAllowInsecureHttp());
        JwxtEndpointGuard.validateSameOrigin(queryUri, exportUri);
        URI refererUri = JwxtEndpointGuard.validateEndpoint(
                cfg.getRefererUrl(), collector.getAllowedHosts(), collector.isAllowInsecureHttp());

        Duration timeout = Duration.ofMillis(cfg.getTimeoutMs());
        HttpClient client = HttpClient.newBuilder()
                .connectTimeout(timeout)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();

        try {
            // 1. 先调用查询接口获取精确的页面结果总条数 totalResult (BR-A-019)
            String queryBody = buildFormBody(buildBaseFilterParams(request, cfg), List.of(
                    Map.entry("_search", "false"),
                    Map.entry("nd", String.valueOf(System.currentTimeMillis())),
                    Map.entry("queryModel.showCount", "15"),
                    Map.entry("queryModel.currentPage", "1"),
                    Map.entry("queryModel.sortName", "cdbh"),
                    Map.entry("queryModel.sortOrder", "asc")
            ));

            HttpRequest queryReq = HttpRequest.newBuilder(queryUri)
                    .timeout(timeout)
                    .header("Cookie", activeCookie)
                    .header("Referer", refererUri.toString())
                    .header("X-Requested-With", "XMLHttpRequest")
                    .header("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
                    .header("User-Agent", "Mozilla/5.0")
                    .POST(HttpRequest.BodyPublishers.ofString(queryBody))
                    .build();

            HttpResponse<String> queryResp = client.send(
                    queryReq, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (isSessionExpiredStatus(queryResp.statusCode())) {
                throw new SessionExpiredException("教务查询返回登录态失效状态 HTTP=" + queryResp.statusCode());
            }
            if (queryResp.statusCode() != HTTP_OK) {
                throw new IllegalStateException("教务查询失败 HTTP=" + queryResp.statusCode());
            }
            String respText = queryResp.body();
            if (respText == null || !respText.trim().startsWith("{")) {
                String safeText = respText == null ? "" : respText;
                throw new SessionExpiredException("教务查询未返回 JSON（疑似登录态失效被重定向），前 120 字符: "
                        + safeText.substring(0, Math.min(120, safeText.length())));
            }
            JsonNode json = objectMapper.readTree(respText);
            int expectedRowCount = json.path("totalResult").asInt(0);
            Instant capturedAt = Instant.now();

            // 2. 再调用导出接口下载官方 .xlsx 原件
            List<Map.Entry<String, String>> exportExtra = new ArrayList<>();
            exportExtra.add(Map.entry("dcclbh", cfg.getDcclbh()));
            exportExtra.add(Map.entry("exportModel.exportWjgs", "xlsx"));
            exportExtra.add(Map.entry("exportModel.dcclbh", cfg.getDcclbh()));
            for (String col : DEFAULT_EXPORT_COLS) {
                exportExtra.add(Map.entry("exportModel.selectCol", col));
            }
            String exportBody = buildFormBody(buildBaseFilterParams(request, cfg), exportExtra);

            HttpRequest exportReq = HttpRequest.newBuilder(exportUri)
                    .timeout(timeout)
                    .header("Cookie", activeCookie)
                    .header("Referer", refererUri.toString())
                    .header("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
                    .header("User-Agent", "Mozilla/5.0")
                    .POST(HttpRequest.BodyPublishers.ofString(exportBody))
                    .build();

            HttpResponse<byte[]> exportResp = client.send(exportReq, HttpResponse.BodyHandlers.ofByteArray());
            byte[] excelBytes = exportResp.body();
            if (isSessionExpiredStatus(exportResp.statusCode())) {
                throw new SessionExpiredException("教务导出返回登录态失效状态 HTTP=" + exportResp.statusCode());
            }
            if (exportResp.statusCode() != HTTP_OK || !isZipXlsx(excelBytes)) {
                String preview = new String(
                        excelBytes, 0, Math.min(800, excelBytes.length), StandardCharsets.UTF_8);
                if (looksLikeLoginRedirect(preview)) {
                    throw new SessionExpiredException("教务导出被重定向至登录页 HTTP=" + exportResp.statusCode());
                }
                throw new IllegalStateException("教务导出未返回有效 .xlsx 文件 HTTP=" + exportResp.statusCode()
                        + " url=" + cfg.getExportUrl() + " bodyPreview=" + preview);
            }

            Files.createDirectories(request.targetRawFilePath().getParent());
            Files.write(request.targetRawFilePath(), excelBytes);

            log.info("HTTP 教务采集成功 taskId={} building={} period={} expectedRowCount={} bytes={}",
                    request.taskId(), request.academicBuildingCode(), request.scope().toPeriodPair(),
                    expectedRowCount, excelBytes.length);
            return new FetchResult(request.targetRawFilePath(), expectedRowCount, capturedAt);
        } catch (SessionExpiredException ex) {
            throw ex;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("HTTP 教务采集被中断: " + ex.getMessage(), ex);
        } catch (Exception ex) {
            throw new IllegalStateException("HTTP 教务采集失败: " + ex.getMessage(), ex);
        }
    }

    private String refreshSessionInteractively(String expiredCookie, boolean force) {
        synchronized (loginLock) {
            if (!force) {
                String current = resolveCookie();
                if (current != null && !current.isBlank() && !current.equals(expiredCookie)) {
                    return current;
                }
            }
            String freshCookie = interactiveLoginSupplier.get();
            if (freshCookie == null || freshCookie.isBlank()) {
                throw new IllegalStateException("交互式教务登录未返回有效 Cookie");
            }
            String trimmed = freshCookie.trim();
            this.runtimeCookieOverride = trimmed;
            return trimmed;
        }
    }

    private String launchInteractiveLogin() {
        ResourceProperties.Collector collector = properties.getCollector();
        String targetUrl = collector.getHttp().getRefererUrl();
        Path statePath = Paths.get(collector.getPlaywright().getStorageStatePath());
        Path cookiePath = Paths.get(collector.getHttp().getCookieFilePath());
        return JwxtInteractiveLoginMain.interactiveLogin(
                targetUrl, statePath, cookiePath, 180_000L, collector.isAllowInsecureHttp());
    }

    private boolean isSessionExpiredStatus(int statusCode) {
        return statusCode == HTTP_JWXT_SESSION_EXPIRED
                || statusCode == HTTP_FOUND
                || statusCode == HTTP_UNAUTHORIZED
                || statusCode == HTTP_FORBIDDEN;
    }

    private boolean looksLikeLoginRedirect(String preview) {
        if (preview == null || preview.isBlank()) {
            return false;
        }
        String trimmed = preview.trim();
        String lower = trimmed.toLowerCase(Locale.ROOT);
        return trimmed.startsWith("<") || lower.contains("login") || trimmed.contains("统一身份认证");
    }

    static class SessionExpiredException extends IllegalStateException {
        SessionExpiredException(String message) {
            super(message);
        }
    }

    private Map<String, String> buildBaseFilterParams(FetchRequest request, ResourceProperties.HttpConfig cfg) {
        CollectionScope scope = request.scope();
        Map<String, String> params = new LinkedHashMap<>();
        params.put("xqh_id", cfg.getCampusId());
        params.put("xnm", scope.toZfYearCode());
        params.put("xqm", scope.toZfTermCode());
        params.put("cdlb_id", cfg.getVenueCategoryId());
        params.put("cdejlb_id", "");
        params.put("qszws", "");
        params.put("jszws", "");
        params.put("cdmc", "");
        params.put("lh", request.academicBuildingCode());
        params.put("jyfs", "0");
        params.put("cdjylx", "");
        params.put("sfbhkc", "");
        params.put("sfkpk", "");
        params.put("sfkjy", "");
        params.put("zcd", String.valueOf(scope.toZfWeekBitmask()));
        params.put("xqj", String.valueOf(scope.weekday()));
        params.put("jcd", String.valueOf(scope.toZfPeriodBitmask()));
        return params;
    }

    private String buildFormBody(Map<String, String> base, List<Map.Entry<String, String>> extra) {
        StringJoiner joiner = new StringJoiner("&");
        for (Map.Entry<String, String> e : base.entrySet()) {
            joiner.add(urlEncode(e.getKey()) + "=" + urlEncode(e.getValue()));
        }
        for (Map.Entry<String, String> e : extra) {
            joiner.add(urlEncode(e.getKey()) + "=" + urlEncode(e.getValue()));
        }
        return joiner.toString();
    }

    private String urlEncode(String s) {
        return URLEncoder.encode(s == null ? "" : s, StandardCharsets.UTF_8);
    }

    private boolean isZipXlsx(byte[] bytes) {
        return bytes != null && bytes.length > 4
                && bytes[0] == 0x50 && bytes[1] == 0x4B
                && bytes[2] == 0x03 && bytes[3] == 0x04;
    }
}
