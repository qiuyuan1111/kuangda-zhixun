package cn.edu.cumt.campus.search.domain.exception;

/**
 * ASR 超时、不可用或响应不可解析，由应用层映射为 50301 并回退文字输入/普通筛选。
 */
public class AsrUnavailableException extends RuntimeException {

    public AsrUnavailableException(String message) {
        super(message);
    }

    public AsrUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}