package cn.edu.cumt.seatmap.domain;

/** 上游依赖或布局暂不可用，消费端应有限重试并在耗尽后转入 DLT。 */
public final class RetryableProjectionException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public RetryableProjectionException(String message) {
        super(message);
    }
}
