package cn.edu.cumt.campus.search.infrastructure.agent;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 审计日志控制字符转义：防止 anonymousSessionId 等字段携带换行伪造日志行。
 */
class LoggingAgentAuditPortTest {

    @Test
    void sanitizeEscapesNewlinesAndControlCharacters() {
        String sanitized = LoggingAgentAuditPort.sanitize("sess-1\nINFO forged\r\t\u0000\u2028line");
        assertFalse(sanitized.contains("\n"));
        assertFalse(sanitized.contains("\r"));
        assertFalse(sanitized.contains("\t"));
        assertTrue(sanitized.contains("\\nINFO forged"));
        assertTrue(sanitized.contains("\\r"));
        assertTrue(sanitized.contains("\\t"));
        assertTrue(sanitized.contains("\\u0000"));
        assertTrue(sanitized.contains("\\u2028"));
    }

    @Test
    void sanitizeKeepsNormalValueAndMarksNull() {
        assertEquals("sess-9", LoggingAgentAuditPort.sanitize("sess-9"));
        assertEquals("-", LoggingAgentAuditPort.sanitize(null));
    }
}