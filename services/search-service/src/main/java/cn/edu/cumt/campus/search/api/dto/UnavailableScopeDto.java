package cn.edu.cumt.campus.search.api.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.LocalDate;

/**
 * IF-C-01 unavailableScopes 条目：A IF-A-01 范围级来源失败原样透传。
 */
@JsonInclude(JsonInclude.Include.ALWAYS)
public record UnavailableScopeDto(
        String campus,
        String buildingId,
        String venueCategory,
        LocalDate date,
        String periodPair,
        String reason
) {
}
