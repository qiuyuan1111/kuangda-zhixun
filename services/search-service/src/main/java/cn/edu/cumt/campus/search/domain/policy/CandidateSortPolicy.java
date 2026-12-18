package cn.edu.cumt.campus.search.domain.policy;

import cn.edu.cumt.campus.search.domain.model.RoomCandidate;
import cn.edu.cumt.campus.search.domain.model.SortOption;

import java.util.Comparator;

/**
 * FR-C-007 / 评审项 R-06：透明排序与并列/缺失值处理。
 */
public final class CandidateSortPolicy {

    private static final Comparator<RoomCandidate> STABLE_TIE =
            Comparator.comparing(RoomCandidate::building)
                    .thenComparingInt(RoomCandidate::floor)
                    .thenComparing(RoomCandidate::roomNo)
                    .thenComparing(RoomCandidate::roomId);

    private static final Comparator<RoomCandidate> FREE_DESC =
            Comparator.comparing((RoomCandidate c) -> c.recommendableFree(),
                            Comparator.nullsLast(Comparator.reverseOrder()))
                    .thenComparing(RoomCandidate::building)
                    .thenComparing(RoomCandidate::roomNo)
                    .thenComparing(RoomCandidate::roomId);

    private CandidateSortPolicy() {
    }

    public static Comparator<RoomCandidate> comparator(SortOption option) {
        if (option == SortOption.LOCATION_ASC) {
            return STABLE_TIE;
        }
        return FREE_DESC;
    }
}
