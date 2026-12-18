package cn.edu.cumt.campus.governance.domain.port;

import cn.edu.cumt.campus.governance.domain.HealthEvent;
import cn.edu.cumt.campus.governance.domain.HealthEventLogItem;
import cn.edu.cumt.campus.governance.domain.HealthEventPage;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface HealthEventRepository {

    Optional<HealthEvent> findById(String eventId);

    Optional<HealthEvent> findActive(String sourceModule, String healthType, String scopeKey);

    List<HealthEvent> findActiveByScope(String sourceModule, String scopeKey);

    void insertEvent(HealthEvent event);

    boolean updateEvent(HealthEvent event);

    void insertLog(
            String eventId,
            String action,
            String operatorId,
            String evidenceJson,
            String beforeStatus,
            String afterStatus,
            Instant occurredAt,
            String traceId
    );

    List<HealthEventLogItem> findLogs(String eventId);

    HealthEventPage search(String roomId, String status, int page, int pageSize);
}
