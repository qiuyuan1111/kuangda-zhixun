package cn.edu.cumt.campus.search.domain.model;

import java.time.LocalDate;

/**
 * C-10 教室同日同时段历史样本（仅保留该教室当时为 AVAILABLE 的有效日记录）。
 *
 * <p>样本只包含聚合座位数，不包含任何个体字段；数据来源与授权由 {@code TideSamplePort} 适配，
 * 本模块不在仓库内落库历史明细。</p>
 */
public record RoomTideSample(
        LocalDate date,
        boolean roomAvailable,
        int decidableSeats,
        int unknownSeats,
        int recommendableFree
) {
    public RoomTideSample {
        decidableSeats = Math.max(0, decidableSeats);
        unknownSeats = Math.max(0, unknownSeats);
        recommendableFree = Math.max(0, recommendableFree);
    }
}