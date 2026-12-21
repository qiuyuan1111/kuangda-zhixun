package cn.edu.cumt.seatmap.domain;

/** 上游事件已通过契约校验，但业务范围或布局映射无效时拒绝并回滚事务。 */
public final class InvalidProjectionEventException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public InvalidProjectionEventException(String message) {
        super(message);
    }
}
