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
}
