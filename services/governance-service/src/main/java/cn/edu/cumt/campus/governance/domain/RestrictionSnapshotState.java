package cn.edu.cumt.campus.governance.domain;

import java.time.Instant;

/**
 * 限制快照水位状态。
 */
public record RestrictionSnapshotState(long snapshotVersion, Instant updatedAt) {
}
