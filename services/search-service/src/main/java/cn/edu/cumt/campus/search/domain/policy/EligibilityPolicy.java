package cn.edu.cumt.campus.search.domain.policy;

import cn.edu.cumt.campus.search.domain.model.RoomEligibility;
import cn.edu.cumt.campus.search.domain.model.UnavailableScope;

import java.time.LocalDate;
import java.util.List;

/**
 * FR-C-001/FR-C-004：A 严格二态过滤。不推断资格，A 不可用/临时关闭/范围失败一律剔除。
 */
public final class EligibilityPolicy {

    private EligibilityPolicy() {
    }

    /**
     * 是否可作为候选：A 判定 AVAILABLE 且未临时关闭，且不落入范围级来源失败。
     */
    public static boolean isAvailable(RoomEligibility room,
                                      LocalDate date,
                                      String periodPair,
                                      List<UnavailableScope> scopes) {
        if (room == null || !RoomEligibility.AVAILABLE.equals(room.eligibility()) || room.temporarilyClosed()) {
            return false;
        }
        if (scopes != null) {
            for (UnavailableScope scope : scopes) {
                if (scope == null) {
                    continue;
                }
                if (date.equals(scope.date())
                        && periodPair.equals(scope.periodPair())
                        && equalsTrim(room.buildingId(), scope.buildingId())
                        && equalsTrim(room.venueCategory(), scope.venueCategory())) {
                    return false;
                }
            }
        }
        return true;
    }

    private static boolean equalsTrim(String left, String right) {
        if (left == null || right == null) {
            return false;
        }
        return left.trim().equals(right.trim());
    }
}
