package cn.edu.cumt.campus.search.domain.model;

import java.util.List;

/**
 * E IF-E-03 完整教室布局限制快照（items=[] 表示已确认无生效限制，不是未知）。
 */
public record RestrictionSnapshot(
        String roomId,
        Integer layoutVersion,
        Integer snapshotVersion,
        List<RestrictionItem> items
) {
}
