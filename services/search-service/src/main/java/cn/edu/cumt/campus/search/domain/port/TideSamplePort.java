package cn.edu.cumt.campus.search.domain.port;

import cn.edu.cumt.campus.search.domain.model.RoomTideSample;

import java.time.LocalDate;
import java.util.List;

/**
 * C-10 历史样本只读端口：按教室、到达日期与教学时段返回同日同时段历史有效日聚合样本。
 *
 * <p>默认无授权数据源时返回空列表，由预测引擎如实降级为 NO_SAMPLE / INSUFFICIENT；
 * 不得用默认值、经验值或估算值补空。</p>
 */
public interface TideSamplePort {

    List<RoomTideSample> listRoomHistory(String roomId, LocalDate arrivalDate, String slot, String traceId);
}