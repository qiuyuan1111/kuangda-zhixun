package cn.edu.cumt.campus.governance.domain;

import java.util.List;

/**
 * 推荐限制快照接口响应视图。
 */
public record RestrictionSnapshotView(
        List<RestrictionItem> items,
        String roomId,
        long layoutVersion,
        long snapshotVersion,
        String asOf
) {
}
