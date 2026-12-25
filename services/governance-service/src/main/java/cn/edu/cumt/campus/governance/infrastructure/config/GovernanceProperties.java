package cn.edu.cumt.campus.governance.infrastructure.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@ConfigurationProperties(prefix = "campus.governance")
public class GovernanceProperties {

    private String contextKey = "";
    private String serviceToken = "";
    private Duration relationWindow = Duration.ofHours(24);
    private final Auth auth = new Auth();
    private final Eligibility eligibility = new Eligibility();
    private final Health health = new Health();
    private final Report report = new Report();

    public String getContextKey() {
        return contextKey;
    }

    public void setContextKey(String contextKey) {
        this.contextKey = contextKey;
    }

    public String getServiceToken() {
        return serviceToken;
    }

    public void setServiceToken(String serviceToken) {
        this.serviceToken = serviceToken;
    }

    public Duration getRelationWindow() {
        return relationWindow;
    }

    public void setRelationWindow(Duration relationWindow) {
        this.relationWindow = relationWindow == null ? Duration.ofHours(24) : relationWindow;
    }

    public Auth getAuth() {
        return auth;
    }

    public Eligibility getEligibility() {
        return eligibility;
    }

    public Health getHealth() {
        return health;
    }

    public Report getReport() {
        return report;
    }

    public static class Auth {

        private Map<String, Identity> tokens = new LinkedHashMap<>();

        public Map<String, Identity> getTokens() {
            return tokens;
        }

        public void setTokens(Map<String, Identity> tokens) {
            this.tokens = tokens == null ? new LinkedHashMap<>() : tokens;
        }
    }

    public static class Identity {

        private String userId = "";
        private String role = "";
        private List<String> allowedRooms = new ArrayList<>();

        public String getUserId() {
            return userId;
        }

        public void setUserId(String userId) {
            this.userId = userId;
        }

        public String getRole() {
            return role;
        }

        public void setRole(String role) {
            this.role = role;
        }

        public List<String> getAllowedRooms() {
            return allowedRooms;
        }

        public void setAllowedRooms(List<String> allowedRooms) {
            this.allowedRooms = allowedRooms == null ? new ArrayList<>() : allowedRooms;
        }
    }

    public static class Eligibility {

        private String baseUrl = "http://127.0.0.1:8081";
        private long connectTimeoutMs = 200;
        private long budgetMs = 1000;

        public String getBaseUrl() {
            return baseUrl;
        }

        public void setBaseUrl(String baseUrl) {
            this.baseUrl = baseUrl;
        }

        public long getConnectTimeoutMs() {
            return connectTimeoutMs;
        }

        public void setConnectTimeoutMs(long connectTimeoutMs) {
            this.connectTimeoutMs = connectTimeoutMs;
        }

        public long getBudgetMs() {
            return budgetMs;
        }

        public void setBudgetMs(long budgetMs) {
            this.budgetMs = budgetMs;
        }
    }

    public static class Health {

        private long staleThresholdSeconds = 90;
        private Map<String, Long> staleThresholds = new LinkedHashMap<>();

        public long getStaleThresholdSeconds() {
            return staleThresholdSeconds;
        }

        public void setStaleThresholdSeconds(long staleThresholdSeconds) {
            this.staleThresholdSeconds = staleThresholdSeconds;
        }

        public Map<String, Long> getStaleThresholds() {
            return staleThresholds;
        }

        public void setStaleThresholds(Map<String, Long> staleThresholds) {
            this.staleThresholds = staleThresholds == null ? new LinkedHashMap<>() : staleThresholds;
        }
    }

    public static class Report {

        private String storageType = "local";
        private String storageDir = "target/reports";
        private String template = "classpath:report-templates/default-v1.txt";
        private String templateVersion = "V1";
        private boolean asyncEnabled = true;
        private long recoveryIntervalMs = 5000;
        private long recoveryBatchSize = 20;
        private Duration runningStale = Duration.ofMinutes(10);
        private Duration downloadTtl = Duration.ofMinutes(5);
        private String downloadSecret = "";
        private String downloadBaseUrl = "";
        private String obsEndpoint = "";
        private String obsBucket = "";
        private String obsAccessKey = "";
        private String obsSecretKey = "";
        private long obsConnectionTimeoutMs = 3000;
        private long obsSocketTimeoutMs = 10000;

        public String getStorageType() {
            return storageType;
        }

        public void setStorageType(String storageType) {
            this.storageType = storageType;
        }

        public String getStorageDir() {
            return storageDir;
        }

        public void setStorageDir(String storageDir) {
            this.storageDir = storageDir;
        }

        public String getTemplate() {
            return template;
        }

        public void setTemplate(String template) {
            this.template = template;
        }

        public String getTemplateVersion() {
            return templateVersion;
        }

        public void setTemplateVersion(String templateVersion) {
            this.templateVersion = templateVersion;
        }

        public boolean isAsyncEnabled() {
            return asyncEnabled;
        }

        public void setAsyncEnabled(boolean asyncEnabled) {
            this.asyncEnabled = asyncEnabled;
        }

        public long getRecoveryIntervalMs() {
            return recoveryIntervalMs;
        }

        public void setRecoveryIntervalMs(long recoveryIntervalMs) {
            this.recoveryIntervalMs = recoveryIntervalMs;
        }

        public long getRecoveryBatchSize() {
            return recoveryBatchSize;
        }

        public void setRecoveryBatchSize(long recoveryBatchSize) {
            this.recoveryBatchSize = recoveryBatchSize;
        }

        public Duration getRunningStale() {
            return runningStale;
        }

        public void setRunningStale(Duration runningStale) {
            this.runningStale = runningStale == null ? Duration.ofMinutes(10) : runningStale;
        }

        public Duration getDownloadTtl() {
            return downloadTtl;
        }

        public void setDownloadTtl(Duration downloadTtl) {
            this.downloadTtl = downloadTtl == null ? Duration.ofMinutes(5) : downloadTtl;
        }

        public String getDownloadSecret() {
            return downloadSecret;
        }

        public void setDownloadSecret(String downloadSecret) {
            this.downloadSecret = downloadSecret;
        }

        public String getDownloadBaseUrl() {
            return downloadBaseUrl;
        }

        public void setDownloadBaseUrl(String downloadBaseUrl) {
            this.downloadBaseUrl = downloadBaseUrl;
        }

        public String getObsEndpoint() {
            return obsEndpoint;
        }

        public void setObsEndpoint(String obsEndpoint) {
            this.obsEndpoint = obsEndpoint;
        }

        public String getObsBucket() {
            return obsBucket;
        }

        public void setObsBucket(String obsBucket) {
            this.obsBucket = obsBucket;
        }

        public String getObsAccessKey() {
            return obsAccessKey;
        }

        public void setObsAccessKey(String obsAccessKey) {
            this.obsAccessKey = obsAccessKey;
        }

        public String getObsSecretKey() {
            return obsSecretKey;
        }

        public void setObsSecretKey(String obsSecretKey) {
            this.obsSecretKey = obsSecretKey;
        }

        public long getObsConnectionTimeoutMs() {
            return obsConnectionTimeoutMs;
        }

        public void setObsConnectionTimeoutMs(long obsConnectionTimeoutMs) {
            this.obsConnectionTimeoutMs = obsConnectionTimeoutMs;
        }

        public long getObsSocketTimeoutMs() {
            return obsSocketTimeoutMs;
        }

        public void setObsSocketTimeoutMs(long obsSocketTimeoutMs) {
            this.obsSocketTimeoutMs = obsSocketTimeoutMs;
        }
    }
}
