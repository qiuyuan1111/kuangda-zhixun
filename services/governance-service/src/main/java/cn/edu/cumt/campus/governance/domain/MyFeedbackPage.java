package cn.edu.cumt.campus.governance.domain;

import java.util.List;

/**
 * 学生本人反馈分页结果。
 */
public record MyFeedbackPage(
        List<MyFeedbackItem> items,
        int page,
        int pageSize,
        long total
) {
}
