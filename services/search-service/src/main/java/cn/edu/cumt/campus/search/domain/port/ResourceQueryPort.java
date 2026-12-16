package cn.edu.cumt.campus.search.domain.port;

import cn.edu.cumt.campus.search.domain.model.BuildingBrief;
import cn.edu.cumt.campus.search.domain.model.CalendarDay;
import cn.edu.cumt.campus.search.domain.model.EligibilitySnapshot;
import cn.edu.cumt.campus.search.domain.model.OpeningSlotMapping;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

/**
 * 模块 A 只读接口端口（IF-A-01 / IF-A-12 / A-API-20）。C 不落 A 数据，不跨库访问。
 */
public interface ResourceQueryPort {

    /**
     * IF-A-01：读取指定日期、节次、楼栋的开放资格清单（内部合并全部分页）。
     */
    EligibilitySnapshot listRoomEligibility(LocalDate date, String slot, String building, String traceId);

    /**
     * IF-A-12：启用楼栋清单（buildingId / buildingName / buildingType）。
     */
    List<BuildingBrief> listBuildings(String traceId);

    /**
     * A-API-20：按日期查询校历映射，用于开放周校验。
     */
    Optional<CalendarDay> findCalendarDay(LocalDate date, String traceId);

    /**
     * IF-A-11a：读取当前开放规则中的时段映射（slotMapping.doubleSlots）。
     * 规则未定义任何双节段时返回空映射，由应用层使用 A 冻结的默认口径。
     */
    OpeningSlotMapping getOpeningSlotMapping(String traceId);
}
