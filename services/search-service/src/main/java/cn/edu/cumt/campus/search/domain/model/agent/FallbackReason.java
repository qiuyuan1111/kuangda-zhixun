package cn.edu.cumt.campus.search.domain.model.agent;

/**
 * IF-C-02 SseFallbackEvent.reason（契约冻结枚举）。
 */
public enum FallbackReason {
    LLM_TIMEOUT,
    LLM_UNAVAILABLE,
    PARSE_FAILED,
    CLARIFY_EXCEEDED,
    NO_VALID_DATA
}
