package cn.edu.cumt.campus.search.domain.model.agent;

import java.time.LocalDate;
import java.time.OffsetDateTime;

/**
 * IF-C-02 SseFallbackEvent.keep：已输入或已识别且校验通过的条件（未校验/未识别字段为 null，不序列化）。
 */
public record AgentKeep(
        LocalDate date,
        String slot,
        String building,
        Integer minFree,
        String startPlace,
        OffsetDateTime arriveAt,
        Boolean sameBuildingOnly,
        Integer walkLimit
) {
}
