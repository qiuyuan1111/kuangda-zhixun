package cn.edu.cumt.campus.search.infrastructure.tide;

import cn.edu.cumt.campus.search.domain.model.RoomTideSample;
import cn.edu.cumt.campus.search.domain.port.TideHistoryRepository;
import cn.edu.cumt.campus.search.domain.port.TideSamplePort;
import cn.edu.cumt.campus.search.infrastructure.config.SearchProperties;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.List;

/**
 * 真实环境默认适配器：从 C 自有库的 room_tide_daily 读取历史日聚合样本。
 * 样本不足 10 个有效日时原样返回已有记录，由 ArrivalSeatPredictor 判定 INSUFFICIENT/NO_SAMPLE。
 */
@Component
@ConditionalOnProperty(prefix = "campus.search.tide.history", name = "mode",
        havingValue = "kafka", matchIfMissing = true)
public class JdbcTideSamplePort implements TideSamplePort {

    private final TideHistoryRepository repository;
    private final SearchProperties properties;

    public JdbcTideSamplePort(TideHistoryRepository repository, SearchProperties properties) {
        this.repository = repository;
        this.properties = properties;
    }

    @Override
    public List<RoomTideSample> listRoomHistory(String roomId, LocalDate arrivalDate, String slot, String traceId) {
        int lookbackDays = properties.getTide().getHistory().getLookbackDays();
        return repository.listRoomHistory(roomId, arrivalDate, slot, lookbackDays);
    }

    @Override
    public boolean simulated() {
        return false;
    }
}