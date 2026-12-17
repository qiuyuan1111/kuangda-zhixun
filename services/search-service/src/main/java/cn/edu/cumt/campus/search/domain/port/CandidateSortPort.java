package cn.edu.cumt.campus.search.domain.port;

import cn.edu.cumt.campus.search.domain.model.RoomCandidate;
import cn.edu.cumt.campus.search.domain.model.SortOption;

import java.util.Comparator;
import java.util.List;

/**
 * 透明排序规则可替换端口（NFR-C-012）：契约冻结的排序枚举与 sortRule 文案保持不变，
 * 仅比较器/规则实现可经配置替换；实现必须保持未知/null 置末且纯计算、不修改任何状态字段。
 */
public interface CandidateSortPort {

    Comparator<RoomCandidate> comparator(SortOption option);

    List<RoomCandidate> sort(List<RoomCandidate> candidates, SortOption option);

    List<RoomCandidate> annotate(List<RoomCandidate> sorted, SortOption option);

    String ruleText(SortOption option);
}