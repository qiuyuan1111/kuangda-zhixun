package cn.edu.cumt.campus.resource.infrastructure.fetcher;

import cn.edu.cumt.campus.resource.domain.model.CollectionScope;
import cn.edu.cumt.campus.resource.domain.port.AcademicFetcher;
import cn.edu.cumt.campus.resource.infrastructure.config.ResourceProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.StringJoiner;

/**
 * 正方教务系统（jwxt.cumt.edu.cn）纯 HTTP 直调采集适配器（JDK 21 原生 HttpClient）。
 * 1) POST cdjy_cxKxcdlb.html?doType=query&gnmkdm=N2155 获取顶层 totalResult (BR-A-019)；
 * 2) POST 正方导出接口（携带 dcclbh=JW_N2155_CXKXJS 与相同筛选条件）流式下载官方 .xlsx 原件并落盘。
 */
@Component
public class HttpAcademicFetcher implements AcademicFetcher {

    private static final Logger log = LoggerFactory.getLogger(HttpAcademicFetcher.class);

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
    /** 运行期热更新的教务会话 Cookie（优先于配置文件/环境变量，开发阶段无需重启服务） */
    private volatile String runtimeCookieOverride;

    public HttpAcademicFetcher(ResourceProperties properties, ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
    }

    public void updateRuntimeCookie(String cookie) {
        this.runtimeCookieOverride = (cookie == null) ? null : cookie.trim();
    }

    public boolean hasActiveCookie() {
        String c = resolveCookie();
        return c != null && !c.isBlank();
    }

    private String resolveCookie() {
        if (runtimeCookieOverride != null && !runtimeCookieOverride.isBlank()) {
            return runtimeCookieOverride;
        }
        return properties.getCollector().getHttp().getCookie();
    }

    @Override
    public String mode() {
        return "http";
    }

    @Override
    public FetchResult fetch(FetchRequest request) {
        ResourceProperties.HttpConfig cfg = properties.getCollector().getHttp();
        String activeCookie = resolveCookie();
        if (activeCookie == null || activeCookie.isBlank()) {
            throw new IllegalStateException("未配置教务授权会话 Cookie（请通过环境变量 JWXT_COOKIE 或管理员接口更新）");
        }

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

            HttpRequest queryReq = HttpRequest.newBuilder(URI.create(cfg.getQueryUrl()))
                    .timeout(timeout)
                    .header("Cookie", activeCookie)
                    .header("Referer", cfg.getRefererUrl())
                    .header("X-Requested-With", "XMLHttpRequest")
                    .header("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
                    .header("User-Agent", "Mozilla/5.0")
                    .POST(HttpRequest.BodyPublishers.ofString(queryBody))
                    .build();

            HttpResponse<String> queryResp = client.send(
                    queryReq, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (queryResp.statusCode() != 200) {
                throw new IllegalStateException("教务查询失败 HTTP=" + queryResp.statusCode()
                        + "（可能登录态 Cookie 已过期，需重新登录）");
            }
            String respText = queryResp.body();
            if (!respText.trim().startsWith("{")) {
                throw new IllegalStateException("教务查询未返回 JSON（疑似登录态失效被重定向），前 120 字符: "
                        + respText.substring(0, Math.min(120, respText.length())));
            }
            JsonNode json = objectMapper.readTree(respText);
            int expectedRowCount = json.path("totalResult").asInt(0);
            Instant capturedAt = Instant.now();

            // 2. 再调用导出接口下载官方 .xlsx 原件
            List<Map.Entry<String, String>> exportExtra = new java.util.ArrayList<>();
            exportExtra.add(Map.entry("dcclbh", cfg.getDcclbh()));
            exportExtra.add(Map.entry("exportModel.exportWjgs", "xlsx"));
            exportExtra.add(Map.entry("exportModel.dcclbh", cfg.getDcclbh()));
            for (String col : DEFAULT_EXPORT_COLS) {
                exportExtra.add(Map.entry("exportModel.selectCol", col));
            }
            String exportBody = buildFormBody(buildBaseFilterParams(request, cfg), exportExtra);

            HttpRequest exportReq = HttpRequest.newBuilder(URI.create(cfg.getExportUrl()))
                    .timeout(timeout)
                    .header("Cookie", activeCookie)
                    .header("Referer", cfg.getRefererUrl())
                    .header("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
                    .header("User-Agent", "Mozilla/5.0")
                    .POST(HttpRequest.BodyPublishers.ofString(exportBody))
                    .build();

            HttpResponse<byte[]> exportResp = client.send(exportReq, HttpResponse.BodyHandlers.ofByteArray());
            byte[] excelBytes = exportResp.body();
            if (exportResp.statusCode() != 200 || !isZipXlsx(excelBytes)) {
                String preview = new String(excelBytes, 0, Math.min(800, excelBytes.length), StandardCharsets.UTF_8);
                throw new IllegalStateException("教务导出未返回有效 .xlsx 文件 HTTP=" + exportResp.statusCode()
                        + " url=" + cfg.getExportUrl() + " bodyPreview=" + preview);
            }

            Files.createDirectories(request.targetRawFilePath().getParent());
            Files.write(request.targetRawFilePath(), excelBytes);

            log.info("HTTP 教务采集成功 taskId={} building={} period={} expectedRowCount={} bytes={}",
                    request.taskId(), request.academicBuildingCode(), request.scope().toPeriodPair(),
                    expectedRowCount, excelBytes.length);
            return new FetchResult(request.targetRawFilePath(), expectedRowCount, capturedAt);
        } catch (Exception ex) {
            throw new IllegalStateException("HTTP 教务采集失败: " + ex.getMessage(), ex);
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
