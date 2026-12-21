package cn.edu.cumt.campus.search.domain.model.agent;

/**
 * IF-C-02 SSE 事件名（module-c.yaml x-sse-events）。
 */
public enum AgentEventName {
    SESSION("session"),
    DELTA("delta"),
    CLARIFY("clarify"),
    CANDIDATES("candidates"),
    TIDE("tide"),
    FALLBACK("fallback"),
    REJECTED("rejected"),
    DONE("done");

    private final String wireName;

    AgentEventName(String wireName) {
        this.wireName = wireName;
    }

    public String wireName() {
        return wireName;
    }
}
