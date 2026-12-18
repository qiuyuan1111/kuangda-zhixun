package cn.edu.cumt.campus.search.domain.exception;

/**
 * 上游只读依赖（A/B/E 投影）不可读或返回非 0 业务码时抛出，由应用层按契约降级或映射 50301。
 */
public class UpstreamUnavailableException extends RuntimeException {

    public UpstreamUnavailableException(String message) {
        super(message);
    }

    public UpstreamUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
