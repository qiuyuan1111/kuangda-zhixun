package cn.edu.cumt.campus.search.infrastructure.sort;

import cn.edu.cumt.campus.search.domain.model.RoomCandidate;
import cn.edu.cumt.campus.search.domain.model.SortOption;
import cn.edu.cumt.campus.search.domain.policy.CandidateSortPolicy;
import cn.edu.cumt.campus.search.domain.port.CandidateSortPort;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.Comparator;
import java.util.List;

/**
 * 默认透明排序实现（NFR-C-012）：委托既有 CandidateSortPolicy，保持 FREE_DESC/LOCATION_ASC
 * 比较器、null 置末与 sortRule 文案逐位一致，仅通过 provider 配置支持替换规则实现。
 */
@Component
@ConditionalOnProperty(prefix = "campus.search.sort", name = "provider", havingValue = "default", matchIfMissing = true)
public class DefaultCandidateSortPort implements CandidateSortPort {

    @Override
    public Comparator<RoomCandidate> comparator(SortOption option) {
        return CandidateSortPolicy.comparator(option);
    }

    @Override
    public List<RoomCandidate> sort(List<RoomCandidate> candidates, SortOption option) {
        return CandidateSortPolicy.sort(candidates, option);
    }

    @Override
    public List<RoomCandidate> annotate(List<RoomCandidate> sorted, SortOption option) {
        return CandidateSortPolicy.annotate(sorted, option);
    }

    @Override
    public String ruleText(SortOption option) {
        return option.ruleText();
    }
}