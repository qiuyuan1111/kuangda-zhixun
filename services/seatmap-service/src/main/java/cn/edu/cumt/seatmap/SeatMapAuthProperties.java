package cn.edu.cumt.seatmap;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@ConfigurationProperties(prefix = "seatmap.auth")
public class SeatMapAuthProperties {

    private Map<String, TokenIdentity> tokens = new HashMap<>();

    public Map<String, TokenIdentity> getTokens() {
        return tokens;
    }

    public void setTokens(Map<String, TokenIdentity> tokens) {
        this.tokens = tokens == null ? new HashMap<>() : tokens;
    }

    public static class TokenIdentity {
        private String operatorId;
        private String role;
        private String sessionId;
        private List<String> allowedRooms = new ArrayList<>();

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

        public String getSessionId() {
            return sessionId;
        }

        public void setSessionId(String sessionId) {
            this.sessionId = sessionId;
        }

        public List<String> getAllowedRooms() {
            return allowedRooms;
        }

        public void setAllowedRooms(List<String> allowedRooms) {
            this.allowedRooms = allowedRooms == null ? new ArrayList<>() : allowedRooms;
        }
    }
}
