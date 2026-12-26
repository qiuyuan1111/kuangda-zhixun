package cn.edu.cumt.campus.governance.domain;

/**
 * 治理服务跨层共享的协议、角色、状态与校验常量，避免分页、字段长度、角色码和摘要算法等魔法值散落在业务代码中。
 */
public final class GovernanceConstants {

    public static final int DEFAULT_PAGE = 1;
    public static final int DEFAULT_PAGE_SIZE = 20;
    public static final int MAX_PAGE_SIZE = 100;

    public static final int MAX_IDENTIFIER_LENGTH = 64;
    public static final int MAX_IDEMPOTENCY_KEY_LENGTH = 128;
    public static final int MAX_SIGNATURE_LENGTH = 256;
    public static final int MAX_SLOT_LENGTH = 16;
    public static final int MAX_ACTION_LENGTH = 16;
    public static final int MAX_SEVERITY_LENGTH = 16;
    public static final int MAX_AUDIENCE_LENGTH = 16;
    public static final int MAX_PERIOD_PAIR_LENGTH = 16;
    public static final int MAX_RULE_VERSION_LENGTH = 24;
    public static final int MAX_HEALTH_TYPE_LENGTH = 32;
    public static final int MAX_NOTICE_VERSION_LENGTH = 36;
    public static final int MAX_TRACE_ID_LENGTH = 36;
    public static final int MAX_TOKEN_ID_LENGTH = 128;
    public static final int MAX_DATE_TEXT_LENGTH = 10;
    public static final int MAX_RELATION_ID_LENGTH = 19;
    public static final int MAX_SCOPE_KEY_LENGTH = 255;
    public static final int MAX_REASON_LENGTH = 64;
    public static final int MAX_PROMPT_LENGTH = 500;
    public static final int MAX_ERROR_MESSAGE_LENGTH = 500;

    public static final String SHA_256 = "SHA-256";
    public static final String BEARER_PREFIX = "Bearer ";
    public static final String CONTEXT_AUDIENCE_E = "E";

    public static final String ROLE_STUDENT = "STUDENT";
    public static final String ROLE_GOVERNANCE_ADMIN = "GOVERNANCE_ADMIN";
    public static final String ROLE_EXTERNAL = "EXTERNAL";
    public static final String ROLE_SERVICE_A = "SERVICE_A";
    public static final String ROLE_SERVICE_C = "SERVICE_C";
    public static final String ROLE_SERVICE_D = "SERVICE_D";

    public static final String DEFAULT_SEVERITY = "ERROR";

    private GovernanceConstants() {
    }
}
