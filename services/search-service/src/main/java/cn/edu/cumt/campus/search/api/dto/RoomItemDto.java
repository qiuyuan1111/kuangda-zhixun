package cn.edu.cumt.campus.search.api.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;

import java.time.OffsetDateTime;

/**
 * IF-C-01 RoomItem。jsonInclude ALWAYS：recommendableFree/latestCaptureTime 未知时必须显式输出 null。
 */
@JsonInclude(JsonInclude.Include.ALWAYS)
@JsonPropertyOrder({
        "roomId", "building", "floor", "roomNo", "eligibility", "noticeSlot",
        "recommendableFree", "latestCaptureTime", "stale", "sortRule"
})
public record RoomItemDto(
        String roomId,
        String building,
        int floor,
        String roomNo,
        String eligibility,
        String noticeSlot,
        Integer recommendableFree,
        OffsetDateTime latestCaptureTime,
        String stale,
        String sortRule
) {
}
