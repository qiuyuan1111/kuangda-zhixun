package cn.edu.cumt.campus.search.domain.model;

import java.time.LocalDate;

/**
 * IF-C-01 查询条件（原始入参，合法性校验在应用层完成）。
 */
public record CandidateQuery(
        LocalDate date,
        String slot,
        String building,
        int minFree,
        String sort,
        int page,
        int pageSize
) {
}
