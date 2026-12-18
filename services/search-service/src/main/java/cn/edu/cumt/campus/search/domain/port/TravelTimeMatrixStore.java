package cn.edu.cumt.campus.search.domain.port;

import cn.edu.cumt.campus.search.domain.model.TravelTimeMatrix;

import java.util.Optional;

/**
 * 离线耗时矩阵快照存储端口：在线查询只读当前快照，每日预计算任务完成后原子整体替换。
 */
public interface TravelTimeMatrixStore {

    Optional<TravelTimeMatrix> current();

    void replace(TravelTimeMatrix matrix);
}