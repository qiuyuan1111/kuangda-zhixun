package cn.edu.cumt.campus.governance.domain;

import java.util.List;

public record RestrictionSnapshotData(RestrictionSnapshotState state, List<RestrictionItem> items) {
}
