package cn.edu.cumt.campus.governance.domain;

import java.util.List;

/**
 * 外部座位状态查询结果。
 */
public record SeatConditionPage(List<SeatConditionItem> items) {
}
