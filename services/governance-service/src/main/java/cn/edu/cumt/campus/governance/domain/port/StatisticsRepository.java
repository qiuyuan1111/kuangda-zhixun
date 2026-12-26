package cn.edu.cumt.campus.governance.domain.port;

import java.time.Instant;
import java.util.Map;

public interface StatisticsRepository {

    Map<String, Long> countTicketsGroupedBy(String column, String roomId, Instant from, Instant to);

    long countTickets(String roomId, Instant from, Instant to);
}
