package cn.edu.cumt.campus.search.infrastructure.upstream;

import cn.edu.cumt.campus.search.domain.model.RoomTideSample;
import cn.edu.cumt.campus.search.domain.port.TideSamplePort;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.List;

/**
 * C-10 历史样本默认适配器：当前冻结基线未授权 C 读取 B 历史数据源，故返回空样本；
 * 预测引擎按契约如实降级为 INSUFFICIENT + NO_SAMPLE，不编造样本。
 * 待组长确认历史数据授权与接入方式后由真实适配器替换。
 */
@Component
public class UnavailableTideSamplePort implements TideSamplePort {

    @Override
    public List<RoomTideSample> listRoomHistory(String roomId, LocalDate arrivalDate, String slot, String traceId) {
        return List.of();
    }
}