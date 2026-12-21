package cn.edu.cumt.campus.search.domain.model.agent;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.LocalDate;
import java.time.OffsetDateTime;

/**
 * IF-C-02 SseFallbackEvent.keep：已输入或已识别且校验通过的条件。
 * 契约要求未识别/未校验字段应省略，不得输出 null（module-c.yaml SseFallbackEvent.keep）。
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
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
