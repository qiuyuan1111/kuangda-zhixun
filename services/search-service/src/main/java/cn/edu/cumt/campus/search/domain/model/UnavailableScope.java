package cn.edu.cumt.campus.search.domain.model;

import java.time.LocalDate;

/**
 * A IF-A-01 返回的范围级来源失败（unavailableScopes），C 原样透传，不做推断。
 */
public record UnavailableScope(
        String campus,
        String buildingId,
        String venueCategory,
        LocalDate date,
        String periodPair,
        String reason
) {
}
