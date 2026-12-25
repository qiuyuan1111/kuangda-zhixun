package cn.edu.cumt.campus.governance.infrastructure.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

@ConfigurationProperties(prefix = "campus.governance")
public class GovernanceProperties {

    private String contextKey = "";
    private String serviceToken = "";
    private Duration relationWindow = Duration.ofHours(24);
    private final Auth auth = new Auth();
    private final Eligibility eligibility = new Eligibility();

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
}
