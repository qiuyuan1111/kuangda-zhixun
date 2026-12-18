package cn.edu.cumt.campus.governance.domain;

public record StudentPrincipal(String userId, String role) {

    public boolean isStudent() {
        return "STUDENT".equals(role);
    }
}
