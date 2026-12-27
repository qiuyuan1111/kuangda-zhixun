package cn.edu.cumt.seatmap.infrastructure;

import cn.edu.cumt.seatmap.api.AgentToolController;
import cn.edu.cumt.seatmap.application.AgentSeatTools;
import cn.edu.cumt.seatmap.application.DetailSnapshotReader;
import cn.edu.cumt.seatmap.application.SeatMapQuery;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

import java.time.Clock;

/** 独立开关默认关闭。只绑定已有授权端口和纯读取路径。 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "seatmap.agent-tools.enabled", havingValue = "true")
@Import(AgentToolController.class)
public class AgentToolsConfiguration {
    @Bean
    AgentToolController.IdentityResolver agentToolIdentityResolver() {
        return (principal, roomId) -> {
            if (!(principal instanceof SeatMapPrincipal identity) || identity.operatorId() == null
                    || identity.operatorId().isBlank() || identity.role() == null || identity.role().isBlank()) {
                return null;
            }
            return new AgentSeatTools.Access(identity.role(), identity.roomAllowed(roomId));
        };
    }

    @Bean
    AgentSeatTools agentSeatTools(SeatMapQuery.EligibilityPort eligibility, DetailSnapshotReader.Catalog catalog,
                                  JdbcLayoutProjection projection, Clock clock) {
        return new AgentSeatTools(eligibility, catalog, projection::readExisting, clock);
    }
}
