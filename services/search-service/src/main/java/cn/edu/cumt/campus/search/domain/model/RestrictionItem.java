package cn.edu.cumt.campus.search.domain.model;

/**
 * E IF-E-03 座位级限制条目。
 */
public record RestrictionItem(
        String posId,
        boolean restricted,
        String reason
) {
}
