package cn.edu.cumt.campus.search.domain.model;

/**
 * 楼栋坐标来源：MANUAL=人工校正，GEOCODED=高德地理编码，MISSING=未取得坐标（不得用默认值补齐）。
 */
public enum GeoSource {
    MANUAL,
    GEOCODED,
    MISSING
}