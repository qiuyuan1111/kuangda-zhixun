package cn.edu.cumt.campus.governance.domain;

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
