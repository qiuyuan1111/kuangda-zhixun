package cn.edu.cumt.campus.search.domain.model;

/**
 * B IF-B-02 逐座四态观测。
 */
public record SeatState(
        String posId,
        String state,
        boolean valid
) {
    public static final String AVAILABLE = "AVAILABLE";
    public static final String OCCUPIED = "OCCUPIED";
    public static final String UNKNOWN = "UNKNOWN";
    public static final String RESERVED_BY_ITEM = "RESERVED_BY_ITEM";
}
