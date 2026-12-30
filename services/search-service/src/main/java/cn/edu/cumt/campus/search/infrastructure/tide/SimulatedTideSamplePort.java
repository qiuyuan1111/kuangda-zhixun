package cn.edu.cumt.campus.search.infrastructure.tide;

import cn.edu.cumt.campus.search.domain.model.RoomTideSample;
import cn.edu.cumt.campus.search.domain.port.TideSamplePort;
import cn.edu.cumt.campus.search.infrastructure.config.SearchProperties;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * 仅测试环境使用的 10 天模拟历史样本适配器（campus.search.tide.history.mode=simulated）。
 * 真实环境默认关闭，回答文案会明确标注模拟数据，不写入数据库。
 */
@Component
@ConditionalOnProperty(prefix = "campus.search.tide.history", name = "mode", havingValue = "simulated")
public class SimulatedTideSamplePort implements TideSamplePort {

    private final SearchProperties properties;

    public SimulatedTideSamplePort(SearchProperties properties) {
        this.properties = properties;
    }

    @Override
    public List<RoomTideSample> listRoomHistory(String roomId, LocalDate arrivalDate, String slot, String traceId) {
        LocalDate end = arrivalDate == null ? LocalDate.now() : arrivalDate;
        int dayCount = Math.max(10, properties.getTide().getHistory().getSimulatedDays());
        int base = 12 + Math.floorMod((roomId + "|" + slot).hashCode(), 5);
        List<RoomTideSample> rows = new ArrayList<>(dayCount);
        for (int offset = 1; offset <= dayCount; offset++) {
            LocalDate date = end.minusDays(offset);
            int fluctuation = Math.floorMod(date.getDayOfYear() + slot.hashCode(), 5);
            rows.add(new RoomTideSample(date, true, 60, 0, base + fluctuation));
        }
        return rows;
    }

    @Override
    public boolean simulated() {
        return true;
    }
}