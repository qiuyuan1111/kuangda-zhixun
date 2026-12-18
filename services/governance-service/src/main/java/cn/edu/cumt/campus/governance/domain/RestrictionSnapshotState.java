package cn.edu.cumt.campus.governance.domain;

import java.time.Instant;

public record RestrictionSnapshotState(long snapshotVersion, Instant updatedAt) {
}
