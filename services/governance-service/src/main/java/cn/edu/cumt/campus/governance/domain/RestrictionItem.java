package cn.edu.cumt.campus.governance.domain;

/**
 * 推荐限制快照中的受限座位项。
 */
public record RestrictionItem(
        String roomId,
        String posId,
        long layoutVersion,
        boolean restricted,
        String reason,
        long version,
        String updatedAt
) {
}
