package cn.edu.cumt.campus.governance.domain;

import java.util.List;

/**
 * 已认证主体信息（用户、角色与授权教室范围）。
 */
public record StudentPrincipal(String userId, String role, List<String> allowedRooms) {

    /**
     * 创建 {@link StudentPrincipal} 实例并注入所需依赖。
     *
     * @param userId 入参 {@code userId}
     * @param role 入参 {@code role}
     */
    public StudentPrincipal(String userId, String role) {
        this(userId, role, List.of());
    }

    /**
     * 判断主体是否具有 STUDENT 角色。
     *
     * @return 处理结果或查询结果
     */
    public boolean isStudent() {
        return GovernanceConstants.ROLE_STUDENT.equals(role);
    }

    /**
     * 判断主体是否具有 EXTERNAL 角色。
     *
     * @return 处理结果或查询结果
     */
    public boolean isExternal() {
        return GovernanceConstants.ROLE_EXTERNAL.equals(role);
    }

    /**
     * 判断授权教室白名单是否包含指定教室。
     *
     * @param roomId 教室标识
     * @return 处理结果或查询结果
     */
    public boolean isAuthorizedForRoom(String roomId) {
        return allowedRooms != null && roomId != null && allowedRooms.contains(roomId);
    }
}
