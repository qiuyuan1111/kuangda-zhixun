package cn.edu.cumt.campus.search.domain.port;

import cn.edu.cumt.campus.search.domain.model.GeoCoordinate;
import cn.edu.cumt.campus.search.domain.model.TravelMode;

import java.util.Optional;

/**
 * 楼栋间路径耗时端口（步行/骑行路径规划）：仅允许离线预计算任务调用，不可用/未覆盖返回 Optional.empty 回退直线估算。
 */
public interface TravelRoutePort {

    Optional<Integer> routeSeconds(GeoCoordinate from,
                                   GeoCoordinate to,
                                   TravelMode mode,
                                   String traceId);
}