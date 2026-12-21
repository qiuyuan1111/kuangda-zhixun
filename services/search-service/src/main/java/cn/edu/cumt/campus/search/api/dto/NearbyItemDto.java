package cn.edu.cumt.campus.search.api.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * IF-C-04 NearbyItem（contracts/openapi/module-c.yaml NearbyItem）。
 * freeSeatNow/freeSeatLow/freeSeatHigh 未知时必须显式输出 null，禁止以默认值补空。
 */
@JsonInclude(JsonInclude.Include.ALWAYS)
public record NearbyItemDto(
        String roomId,
        String building,
        int floor,
        String roomNo,
        String eligibility,
        Integer freeSeatNow,
        Integer freeSeatLow,
        Integer freeSeatHigh,
        String seatProbability,
        String horizon,
        String basis,
        int selectedCount,
        String sortRule
) {
}