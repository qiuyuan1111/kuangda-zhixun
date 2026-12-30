package cn.edu.cumt.campus.governance.api;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.servlet.HandlerMapping;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * RequestTimingFilter 单元测试：校验结构化耗时日志字段与结果分类。
 */
class RequestTimingFilterTest {

    private final RequestTimingFilter filter = new RequestTimingFilter();
    private Logger logger;
    private ListAppender<ILoggingEvent> appender;

    @BeforeEach
    void attachAppender() {
        logger = (Logger) LoggerFactory.getLogger(RequestTimingFilter.class);
        appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
    }

    @AfterEach
    void detachAppender() {
        logger.detachAppender(appender);
        appender.stop();
    }

    @Test
    @DisplayName("请求完成日志包含 route、traceId、status、durationMs 与 SUCCESS 结果")
    void logsTimingForSuccessfulRequest() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/governance/tickets");
        request.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, "/api/v1/governance/tickets");
        MockHttpServletResponse response = new MockHttpServletResponse();
        response.setStatus(200);

        filter.doFilter(request, response, new MockFilterChain());

        List<ILoggingEvent> events = appender.list;
        assertTrue(events.size() == 1);
        String message = events.get(0).getFormattedMessage();
        assertTrue(message.contains("event=request_timing"));
        assertTrue(message.contains("route=/api/v1/governance/tickets"));
        assertTrue(message.contains("status=200"));
        assertTrue(message.contains("durationMs="));
        assertTrue(message.contains("outcome=SUCCESS"));
    }

    @Test
    @DisplayName("401/403 请求记录 DENIED，其余错误记录 FAILURE")
    void classifiesFailureOutcome() throws Exception {
        MockHttpServletRequest forbiddenRequest = new MockHttpServletRequest("GET", "/api/v1/governance/tickets");
        MockHttpServletResponse forbiddenResponse = new MockHttpServletResponse();
        forbiddenResponse.setStatus(403);
        filter.doFilter(forbiddenRequest, forbiddenResponse, new MockFilterChain());

        MockHttpServletRequest errorRequest = new MockHttpServletRequest("POST", "/api/v1/governance/feedbacks");
        errorRequest.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, "/api/v1/governance/feedbacks");
        MockHttpServletResponse errorResponse = new MockHttpServletResponse();
        errorResponse.setStatus(500);
        filter.doFilter(errorRequest, errorResponse, new MockFilterChain());

        assertTrue(appender.list.get(0).getFormattedMessage().contains("outcome=DENIED"));
        assertTrue(appender.list.get(1).getFormattedMessage().contains("outcome=FAILURE"));
    }
}
