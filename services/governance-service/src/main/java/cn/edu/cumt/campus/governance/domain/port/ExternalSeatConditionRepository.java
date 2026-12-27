package cn.edu.cumt.campus.governance.domain.port;

import cn.edu.cumt.campus.governance.domain.RestrictionCaseRow;

import java.util.List;
import java.util.Optional;

/**
 * 外部维修故障项查询端口。
 */
public interface ExternalSeatConditionRepository {

    /**
     * 查询指定教室全部已核实故障项（含已修复）。
     *
     * @param roomId 教室标识
     * @return 处理结果或查询结果
     */
    List<RestrictionCaseRow> findCasesByRoom(String roomId);

    /**
     * 按故障项编号查询故障项记录。
     *
     * @param conditionId 故障项编号
     * @return 处理结果或查询结果
     */
    Optional<RestrictionCaseRow> findCase(String conditionId);
}
