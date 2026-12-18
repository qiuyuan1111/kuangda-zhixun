package cn.edu.cumt.campus.search.domain.model.agent;

import cn.edu.cumt.campus.search.domain.model.BuildingBrief;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;

/**
 * 槽位解析上下文（基准日期时间按北京时间；楼栋清单来自 A IF-A-12 只读查询，仅用于槽位校验）。
 */
public record AgentParseContext(LocalDate today, OffsetDateTime now, List<BuildingBrief> buildings) {
}
