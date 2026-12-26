package cn.edu.cumt.campus.governance.domain;

import java.util.List;

/**
 * 限制快照数据（水位与生效项）。
 */
public record RestrictionSnapshotData(RestrictionSnapshotState state, List<RestrictionItem> items) {
}
