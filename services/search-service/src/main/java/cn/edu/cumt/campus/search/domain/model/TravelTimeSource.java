package cn.edu.cumt.campus.search.domain.model;

/**
 * 耗时来源：ROUTE=高德路径规划返回，STRAIGHT_LINE=路径未覆盖/配额耗尽时按直线距离估算（须标注，不得冒充路径规划）。
 */
public enum TravelTimeSource {
    ROUTE,
    STRAIGHT_LINE
}