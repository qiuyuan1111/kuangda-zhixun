package cn.edu.cumt.campus.search.domain.model;

/**
 * IF-C-01 RoomItem.stale 三态（V0.2 冻结输出枚举）。
 */
public enum StaleState {
    /** 快照年龄≤T 且无失效信号，存在可判定座位状态。 */
    FRESH,
    /** 有观测但超龄或已失效。 */
    EXPIRED,
    /** 无有效监测、观测未知或依赖不可读无法判定。 */
    UNKNOWN
}
