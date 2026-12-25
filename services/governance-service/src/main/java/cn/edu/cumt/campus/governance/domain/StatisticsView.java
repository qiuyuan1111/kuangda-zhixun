package cn.edu.cumt.campus.governance.domain;

import java.util.List;

public record StatisticsView(String snapshotAt, List<StatisticsItem> items) {
}
