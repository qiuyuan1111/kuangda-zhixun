package cn.edu.cumt.campus.search.domain.model;

import java.util.List;

/**
 * IF-C-01 RoomListData 结果。
 */
public record RoomListResult(
        List<RoomCandidate> items,
        int page,
        int pageSize,
        int total,
        String sortRule,
        List<UnavailableScope> unavailableScopes
) {
}
