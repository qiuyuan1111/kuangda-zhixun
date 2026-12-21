package cn.edu.cumt.campus.search.domain.port;

import cn.edu.cumt.campus.search.domain.model.GeoCoordinate;

import java.util.Optional;

/**
 * 楼栋名称地理编码端口（高德 GCJ-02）：不可用/超时/配额耗尽返回 Optional.empty，由调用方按缺坐标降级，禁止默认坐标补齐。
 */
public interface GeocodingPort {

    Optional<GeoCoordinate> geocode(String buildingName, String traceId);
}