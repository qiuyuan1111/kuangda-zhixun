package cn.edu.cumt.campus.search.domain.exception;

/**
 * 槽位解析依赖不可用（对应 IF-C-02 fallback LLM_UNAVAILABLE / 50301 语义）。
 */
public class IntentParserUnavailableException extends RuntimeException {

    public IntentParserUnavailableException(String message) {
        super(message);
    }

    public IntentParserUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
