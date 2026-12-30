package cn.edu.cumt.seatmap.domain;

/** 只读查询发现布局投影缺失或版本落后，拒绝返回并交由上层映射 PROJECTION_NOT_READY。 */
public final class ProjectionNotReadyException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public ProjectionNotReadyException(String message) {
        super(message);
    }
}
