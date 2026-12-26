package cn.edu.cumt.campus.governance.domain.port;

/**
 * A 模块开放资格核验结果枚举。
 */
public enum EligibilityOutcome {
    AVAILABLE,
    ROOM_UNAVAILABLE,
    ROOM_NOT_FOUND,
    INVALID_REQUEST,
    DEPENDENCY_UNAVAILABLE
}
