package cn.edu.cumt.campus.search.api.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;

/**
 * IF-C-01 RoomListData。
 */
@JsonInclude(JsonInclude.Include.ALWAYS)
public record RoomListDataDto(
        List<RoomItemDto> items,
        int page,
        int pageSize,
        int total,
        String sortRule,
        List<UnavailableScopeDto> unavailableScopes
) {
}
