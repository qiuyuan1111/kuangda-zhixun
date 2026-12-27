package cn.edu.cumt.campus.governance.domain;

import java.util.List;

/**
 * 分类统计结果视图。
 */
public record StatisticsView(String snapshotAt, List<StatisticsItem> items) {
}
