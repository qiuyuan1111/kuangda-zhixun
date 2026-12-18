package cn.edu.cumt.campus.governance.domain;

import java.util.List;

public record RestrictionSnapshotView(
        List<RestrictionItem> items,
        String roomId,
        long layoutVersion,
        long snapshotVersion,
        String asOf
) {
}
