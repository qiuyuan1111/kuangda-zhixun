package cn.edu.cumt.campus.governance.domain;

import java.util.List;

public record StudentPrincipal(String userId, String role, List<String> allowedRooms) {

    public StudentPrincipal(String userId, String role) {
        this(userId, role, List.of());
    }

    public boolean isStudent() {
        return "STUDENT".equals(role);
    }

    public boolean isExternal() {
        return "EXTERNAL".equals(role);
    }

    public boolean isAuthorizedForRoom(String roomId) {
        return allowedRooms != null && roomId != null && allowedRooms.contains(roomId);
    }
}
