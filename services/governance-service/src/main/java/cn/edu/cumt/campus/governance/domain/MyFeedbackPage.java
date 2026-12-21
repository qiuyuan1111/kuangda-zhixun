package cn.edu.cumt.campus.governance.domain;

import java.util.List;

public record MyFeedbackPage(
        List<MyFeedbackItem> items,
        int page,
        int pageSize,
        long total
) {
}
