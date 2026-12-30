package cn.edu.cumt.campus.search.domain.port;

import cn.edu.cumt.campus.search.domain.model.RoomTideSample;
import cn.edu.cumt.campus.search.domain.model.TideFrameSample;

import java.time.LocalDate;
import java.util.List;

/**
 * C-10 潮汐日聚合统计仓库：按教室 + 自然日 + 教学时段保存 B 事件聚合结果。
 */
public interface TideHistoryRepository {

    /**
     * 幂等写入一帧有效样本；重复 eventId 返回 false 且不重复累计。
     */
    boolean record(TideFrameSample frame, LocalDate date, String slot);

    /**
     * 读取到达日前最近 lookbackDays 内该教室该时段的历史日样本。
     */
    List<RoomTideSample> listRoomHistory(String roomId, LocalDate arrivalDate, String slot, int lookbackDays);
}