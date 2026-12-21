package cn.edu.cumt.seatmap.infrastructure;

import cn.edu.cumt.seatmap.SeatMapAuthProperties;
import cn.edu.cumt.seatmap.api.DetailController;
import cn.edu.cumt.seatmap.application.SeatMapQuery.Caller;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class SeatMapBearerAuthFilterTest {

    @Test
    void bearerTokenSetsPrincipalAndResolvesCallerWithConfiguredRoomScope() throws Exception {
        SeatMapAuthProperties properties = propertiesWithToken();
        SeatMapBearerAuthFilter filter = new SeatMapBearerAuthFilter(properties);
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/seatmap/rooms/B2-A302");
        request.addHeader("Authorization", "Bearer test-student-token");
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(request, new MockHttpServletResponse(), chain);

        HttpServletRequest filtered = (HttpServletRequest) chain.getRequest();
        assertThat(filtered.getUserPrincipal()).isInstanceOf(SeatMapPrincipal.class);
        DetailController.IdentityResolver resolver = new SeatMapDetailIdentityResolver();
        assertThat(resolver.resolve(filtered.getUserPrincipal(), "B2-A302"))
                .isEqualTo(new Caller("STUDENT", "stu-001", "sess-001", true));
        assertThat(resolver.resolve(filtered.getUserPrincipal(), "B3-B101"))
                .isEqualTo(new Caller("STUDENT", "stu-001", "sess-001", false));
    }

    @Test
    void missingInvalidOrMalformedBearerTokenLeavesRequestUnauthenticated() throws Exception {
        SeatMapBearerAuthFilter filter = new SeatMapBearerAuthFilter(propertiesWithToken());
        for (String header : List.of("", "Basic abc", "Bearer ", "Bearer wrong-token", "Bearer test-student-token extra")) {
            MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/seatmap/rooms/B2-A302");
            if (!header.isEmpty()) {
                request.addHeader("Authorization", header);
            }
            MockFilterChain chain = new MockFilterChain();
            filter.doFilter(request, new MockHttpServletResponse(), chain);
            HttpServletRequest filtered = (HttpServletRequest) chain.getRequest();
            assertThat(filtered.getUserPrincipal()).as(header).isNull();
            assertThat(new SeatMapDetailIdentityResolver().resolve(filtered.getUserPrincipal(), "B2-A302"))
                    .isNull();
        }
    }

    private static SeatMapAuthProperties propertiesWithToken() {
        SeatMapAuthProperties properties = new SeatMapAuthProperties();
        SeatMapAuthProperties.TokenIdentity identity = new SeatMapAuthProperties.TokenIdentity();
        identity.setOperatorId("stu-001");
        identity.setRole("STUDENT");
        identity.setSessionId("sess-001");
        identity.setAllowedRooms(List.of("B2-A302"));
        properties.setTokens(Map.of("test-student-token", identity));
        return properties;
    }
}
