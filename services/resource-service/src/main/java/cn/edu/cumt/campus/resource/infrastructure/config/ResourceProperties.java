package cn.edu.cumt.campus.resource.infrastructure.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 模块 A 外部化配置属性（prefix: {@code campus.resource}），集中管理存储、认证与教务采集参数。
 */
@ConfigurationProperties(prefix = "campus.resource")
public class ResourceProperties {

    private Storage storage = new Storage();
    private Auth auth = new Auth();
    private Collector collector = new Collector();
    private Agent agent = new Agent();
    private Showcase showcase = new Showcase();

    public Storage getStorage() {
        return storage;
    }

    public void setStorage(Storage storage) {
        this.storage = storage;
    }

    public Auth getAuth() {
        return auth;
    }

    public void setAuth(Auth auth) {
        this.auth = auth;
    }

    public Collector getCollector() {
        return collector;
    }

    public void setCollector(Collector collector) {
        this.collector = collector;
    }

    public Agent getAgent() {
        return agent;
    }

    public void setAgent(Agent agent) {
        this.agent = agent;
    }

    public Showcase getShowcase() {
        return showcase;
    }

    public void setShowcase(Showcase showcase) {
        this.showcase = showcase;
    }

    public static class Storage {
        private String type = "local";
        private String localRoot = "./data/obs";
        private String bucket = "campus-resource-obs";
        private String endpoint = "";
        private String region = "cn-east-3";
        private String accessKey = "";
        private String secretKey = "";

        public String getType() { return type; }
        public void setType(String type) { this.type = type; }
        public String getLocalRoot() { return localRoot; }
        public void setLocalRoot(String localRoot) { this.localRoot = localRoot; }
        public String getBucket() { return bucket; }
        public void setBucket(String bucket) { this.bucket = bucket; }
        public String getEndpoint() { return endpoint; }
        public void setEndpoint(String endpoint) { this.endpoint = endpoint; }
        public String getRegion() { return region; }
        public void setRegion(String region) { this.region = region; }
        public String getAccessKey() { return accessKey; }
        public void setAccessKey(String accessKey) { this.accessKey = accessKey; }
        public String getSecretKey() { return secretKey; }
        public void setSecretKey(String secretKey) { this.secretKey = secretKey; }
    }

    public static class Auth {
        private String jwksUri = "";
        private String issuer = "";
        private String audience = "";
        private long jwksCacheSeconds = 300;
        private long jwksMaxStaleSeconds = 300;
        private long jwksFailureBackoffSeconds = 30;
        private Map<String, String> roleAliases = new HashMap<>(Map.of(
                "COLLECTOR", "COLLECTOR_SVC"
        ));
        private Map<String, String> serviceClientRoles = new HashMap<>(Map.of(
                "monitor-service", "SERVICE_B",
                "recommendation-service", "SERVICE_C",
                "student-query-service", "SERVICE_D",
                "governance-service", "SERVICE_E",
                "collector-service", "COLLECTOR_SVC"
        ));
        private Map<String, TokenPrincipal> tokens = new HashMap<>();

        public String getJwksUri() { return jwksUri; }
        public void setJwksUri(String jwksUri) { this.jwksUri = jwksUri; }
        public String getIssuer() { return issuer; }
        public void setIssuer(String issuer) { this.issuer = issuer; }
        public String getAudience() { return audience; }
        public void setAudience(String audience) { this.audience = audience; }
        public long getJwksCacheSeconds() { return jwksCacheSeconds; }
        public void setJwksCacheSeconds(long jwksCacheSeconds) { this.jwksCacheSeconds = jwksCacheSeconds; }
        public long getJwksMaxStaleSeconds() { return jwksMaxStaleSeconds; }
        public void setJwksMaxStaleSeconds(long jwksMaxStaleSeconds) { this.jwksMaxStaleSeconds = jwksMaxStaleSeconds; }
        public long getJwksFailureBackoffSeconds() { return jwksFailureBackoffSeconds; }
        public void setJwksFailureBackoffSeconds(long jwksFailureBackoffSeconds) {
            this.jwksFailureBackoffSeconds = jwksFailureBackoffSeconds;
        }
        public Map<String, String> getRoleAliases() { return roleAliases; }
        public void setRoleAliases(Map<String, String> roleAliases) { this.roleAliases = roleAliases; }
        public Map<String, String> getServiceClientRoles() { return serviceClientRoles; }
        public void setServiceClientRoles(Map<String, String> serviceClientRoles) {
            this.serviceClientRoles = serviceClientRoles;
        }
        public Map<String, TokenPrincipal> getTokens() { return tokens; }
        public void setTokens(Map<String, TokenPrincipal> tokens) { this.tokens = tokens; }
    }

    public static class TokenPrincipal {
        private String operatorId;
        private String role;

        public String getOperatorId() {
            return operatorId;
        }

        public void setOperatorId(String operatorId) {
            this.operatorId = operatorId;
        }

        public String getRole() {
            return role;
        }

        public void setRole(String role) {
            this.role = role;
        }
    }

    public static class Collector {
        private boolean enabled = true;
        private boolean hourlyPollingEnabled = false;
        private Integer dailyRunHour;
        private String fetcherMode = "mock";
        private String workDir = "./data/collector";
        private String campus = "南湖校区";
        private String venueCategory = "公用多媒体";
        private List<String> buildingIds = List.of("B1", "B2", "B3", "B4", "B5");
        private List<String> periodPairs = List.of("1-2", "3-4", "5-6", "7-8", "9-10");
        private PlaywrightConfig playwright = new PlaywrightConfig();
        private HttpConfig http = new HttpConfig();
        private String selfUploadBaseUrl = "http://127.0.0.1:8081";
        private String selfUploadToken = "collector-token";
        private boolean interactiveLoginOnExpired = false;
        private boolean promptLoginBeforeRound = false;
        private boolean allowInsecureHttp = false;
        private List<String> allowedHosts = List.of("jwxt.cumt.edu.cn");

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public boolean isHourlyPollingEnabled() {
            return hourlyPollingEnabled;
        }

        public void setHourlyPollingEnabled(boolean hourlyPollingEnabled) {
            this.hourlyPollingEnabled = hourlyPollingEnabled;
        }

        public Integer getDailyRunHour() {
            return dailyRunHour;
        }

        public void setDailyRunHour(Integer dailyRunHour) {
            this.dailyRunHour = dailyRunHour;
        }

        public String getFetcherMode() {
            return fetcherMode;
        }

        public void setFetcherMode(String fetcherMode) {
            this.fetcherMode = fetcherMode;
        }

        public String getWorkDir() {
            return workDir;
        }

        public void setWorkDir(String workDir) {
            this.workDir = workDir;
        }

        public String getCampus() {
            return campus;
        }

        public void setCampus(String campus) {
            this.campus = campus;
        }

        public String getVenueCategory() {
            return venueCategory;
        }

        public void setVenueCategory(String venueCategory) {
            this.venueCategory = venueCategory;
        }

        public List<String> getBuildingIds() {
            return buildingIds;
        }

        public void setBuildingIds(List<String> buildingIds) {
            this.buildingIds = buildingIds;
        }

        public List<String> getPeriodPairs() {
            return periodPairs;
        }

        public void setPeriodPairs(List<String> periodPairs) {
            this.periodPairs = periodPairs;
        }

        public PlaywrightConfig getPlaywright() {
            return playwright;
        }

        public void setPlaywright(PlaywrightConfig playwright) {
            this.playwright = playwright;
        }

        public HttpConfig getHttp() {
            return http;
        }

        public void setHttp(HttpConfig http) {
            this.http = http;
        }

        public String getSelfUploadBaseUrl() {
            return selfUploadBaseUrl;
        }

        public void setSelfUploadBaseUrl(String selfUploadBaseUrl) {
            this.selfUploadBaseUrl = selfUploadBaseUrl;
        }

        public String getSelfUploadToken() {
            return selfUploadToken;
        }

        public void setSelfUploadToken(String selfUploadToken) {
            this.selfUploadToken = selfUploadToken;
        }

        public boolean isInteractiveLoginOnExpired() {
            return interactiveLoginOnExpired;
        }

        public void setInteractiveLoginOnExpired(boolean interactiveLoginOnExpired) {
            this.interactiveLoginOnExpired = interactiveLoginOnExpired;
        }

        public boolean isPromptLoginBeforeRound() {
            return promptLoginBeforeRound;
        }

        public void setPromptLoginBeforeRound(boolean promptLoginBeforeRound) {
            this.promptLoginBeforeRound = promptLoginBeforeRound;
        }

        public boolean isAllowInsecureHttp() {
            return allowInsecureHttp;
        }

        public void setAllowInsecureHttp(boolean allowInsecureHttp) {
            this.allowInsecureHttp = allowInsecureHttp;
        }

        public List<String> getAllowedHosts() {
            return allowedHosts;
        }

        public void setAllowedHosts(List<String> allowedHosts) {
            this.allowedHosts = allowedHosts;
        }
    }

    public static class PlaywrightConfig {
        private String baseUrl =
                "https://jwxt.cumt.edu.cn/jwglxt/cdjy/cdjy_cxKxcdlb.html?gnmkdm=N2155&layout=default";
        private String storageStatePath = "./data/collector/jwxt_auth_state.json";
        private boolean headless = true;
        private int queryTimeoutMs = 15000;
        private int downloadTimeoutMs = 30000;

        public String getBaseUrl() {
            return baseUrl;
        }

        public void setBaseUrl(String baseUrl) {
            this.baseUrl = baseUrl;
        }

        public String getStorageStatePath() {
            return storageStatePath;
        }

        public void setStorageStatePath(String storageStatePath) {
            this.storageStatePath = storageStatePath;
        }

        public boolean isHeadless() {
            return headless;
        }

        public void setHeadless(boolean headless) {
            this.headless = headless;
        }

        public int getQueryTimeoutMs() {
            return queryTimeoutMs;
        }

        public void setQueryTimeoutMs(int queryTimeoutMs) {
            this.queryTimeoutMs = queryTimeoutMs;
        }

        public int getDownloadTimeoutMs() {
            return downloadTimeoutMs;
        }

        public void setDownloadTimeoutMs(int downloadTimeoutMs) {
            this.downloadTimeoutMs = downloadTimeoutMs;
        }
    }

    public static class HttpConfig {
        private String queryUrl =
                "https://jwxt.cumt.edu.cn/jwglxt/cdjy/cdjy_cxKxcdlb.html?doType=query&gnmkdm=N2155";
        private String exportUrl =
                "https://jwxt.cumt.edu.cn/jwglxt/cdjy/cdjy_cxDcKxcdlb.html?gnmkdm=N2155";
        private String refererUrl =
                "https://jwxt.cumt.edu.cn/jwglxt/cdjy/cdjy_cxKxcdlb.html?gnmkdm=N2155&layout=default";
        private String dcclbh = "JW_N2155_CXKXJS";
        private String campusId = "2";
        private String venueCategoryId = "021";
        private String cookie = "";
        private String cookieFilePath = "./data/collector/jwxt_cookie.txt";
        private int timeoutMs = 20000;

        public String getQueryUrl() { return queryUrl; }
        public void setQueryUrl(String queryUrl) { this.queryUrl = queryUrl; }
        public String getExportUrl() { return exportUrl; }
        public void setExportUrl(String exportUrl) { this.exportUrl = exportUrl; }
        public String getRefererUrl() { return refererUrl; }
        public void setRefererUrl(String refererUrl) { this.refererUrl = refererUrl; }
        public String getDcclbh() { return dcclbh; }
        public void setDcclbh(String dcclbh) { this.dcclbh = dcclbh; }
        public String getCampusId() { return campusId; }
        public void setCampusId(String campusId) { this.campusId = campusId; }
        public String getVenueCategoryId() { return venueCategoryId; }
        public void setVenueCategoryId(String venueCategoryId) { this.venueCategoryId = venueCategoryId; }
        public String getCookie() { return cookie; }
        public void setCookie(String cookie) { this.cookie = cookie; }
        public String getCookieFilePath() { return cookieFilePath; }
        public void setCookieFilePath(String cookieFilePath) { this.cookieFilePath = cookieFilePath; }
        public int getTimeoutMs() { return timeoutMs; }
        public void setTimeoutMs(int timeoutMs) { this.timeoutMs = timeoutMs; }
    }

    public static class Agent {
        private boolean enabled = true;
        private String defaultPlanner = "AUTO";
        private String llmBaseUrl = "";
        private String llmApiKey = "";
        private String llmModel = "gpt-4o-mini";
        private int timeoutMs = 3000;
        private int maxSteps = 4;
        private String promptVersion = "RESOURCE-COPILOT-V1.0";
        private String workDir = "./data/agent";

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }
        public String getDefaultPlanner() { return defaultPlanner; }
        public void setDefaultPlanner(String defaultPlanner) { this.defaultPlanner = defaultPlanner; }
        public String getLlmBaseUrl() { return llmBaseUrl; }
        public void setLlmBaseUrl(String llmBaseUrl) { this.llmBaseUrl = llmBaseUrl; }
        public String getLlmApiKey() { return llmApiKey; }
        public void setLlmApiKey(String llmApiKey) { this.llmApiKey = llmApiKey; }
        public String getLlmModel() { return llmModel; }
        public void setLlmModel(String llmModel) { this.llmModel = llmModel; }
        public int getTimeoutMs() { return timeoutMs; }
        public void setTimeoutMs(int timeoutMs) { this.timeoutMs = timeoutMs; }
        public int getMaxSteps() { return maxSteps; }
        public void setMaxSteps(int maxSteps) { this.maxSteps = maxSteps; }
        public String getPromptVersion() { return promptVersion; }
        public void setPromptVersion(String promptVersion) { this.promptVersion = promptVersion; }
        public String getWorkDir() { return workDir; }
        public void setWorkDir(String workDir) { this.workDir = workDir; }
    }

    /**
     * 固定展示教室覆盖配置（默认关闭，仅通过外部部署配置启用，不改动历史数据库记录）。
     */
    public static class Showcase {
        private boolean enabled = false;
        private String layoutsFile = "";
        private int layoutVersion = 1;
        private String noticeVersionPrefix = "SHOWCASE-FIXED";
        private String publishedAt = "2026-12-30T12:00:00Z";
        private List<String> alwaysOpenRooms = List.of();

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public String getLayoutsFile() {
            return layoutsFile;
        }

        public void setLayoutsFile(String layoutsFile) {
            this.layoutsFile = layoutsFile;
        }

        public int getLayoutVersion() {
            return layoutVersion;
        }

        public void setLayoutVersion(int layoutVersion) {
            this.layoutVersion = layoutVersion;
        }

        public String getNoticeVersionPrefix() {
            return noticeVersionPrefix;
        }

        public void setNoticeVersionPrefix(String noticeVersionPrefix) {
            this.noticeVersionPrefix = noticeVersionPrefix;
        }

        public String getPublishedAt() {
            return publishedAt;
        }

        public void setPublishedAt(String publishedAt) {
            this.publishedAt = publishedAt;
        }

        public List<String> getAlwaysOpenRooms() {
            return alwaysOpenRooms;
        }

        public void setAlwaysOpenRooms(List<String> alwaysOpenRooms) {
            this.alwaysOpenRooms = alwaysOpenRooms;
        }
    }
}
