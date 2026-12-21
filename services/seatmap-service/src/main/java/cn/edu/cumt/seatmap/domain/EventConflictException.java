package cn.edu.cumt.seatmap.domain;

/** 同 eventId 或同业务键出现不同内容，必须回滚并隔离该事件。 */
public final class EventConflictException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public EventConflictException(String message) {
        super(message);
    }
}
