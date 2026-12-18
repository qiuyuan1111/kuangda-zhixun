package cn.edu.cumt.campus.search.domain.policy;

import cn.edu.cumt.campus.search.domain.model.RoomCandidate;
import cn.edu.cumt.campus.search.domain.model.SortOption;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * FR-C-007 / 评审项 R-06：透明排序与并列/缺失值处理，并统一生成用于界面标注的排序依据（sortRule）。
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

    /**
     * 按选项对候选列表原地排序（纯计算，不修改任何状态字段）。
     */
    public static List<RoomCandidate> sort(List<RoomCandidate> candidates, SortOption option) {
        candidates.sort(comparator(option));
        return candidates;
    }

    /**
     * 为排序后的列表项统一回显本次排序依据文案（与响应数据级 sortRule 一致）。
     */
    public static List<RoomCandidate> annotate(List<RoomCandidate> sorted, SortOption option) {
        String sortRule = option.ruleText();
        List<RoomCandidate> annotated = new ArrayList<>(sorted.size());
        for (RoomCandidate c : sorted) {
            annotated.add(new RoomCandidate(
                    c.roomId(), c.building(), c.floor(), c.roomNo(), c.eligibility(),
                    c.noticeSlot(), c.recommendableFree(), c.latestCaptureTime(), c.stale(), sortRule));
        }
        return annotated;
    }
}
