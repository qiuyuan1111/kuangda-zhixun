package cn.edu.cumt.campus.search.infrastructure.geo;

import cn.edu.cumt.campus.search.domain.model.TravelTimeMatrix;
import cn.edu.cumt.campus.search.domain.port.TravelTimeMatrixStore;
import org.springframework.stereotype.Component;

import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 进程内耗时矩阵快照：替换为原子引用交换，读请求无锁读取且不会观察到半成品矩阵。
 */
@Component
public class InMemoryTravelTimeMatrixStore implements TravelTimeMatrixStore {

    private final AtomicReference<TravelTimeMatrix> current = new AtomicReference<>();

    @Override
    public Optional<TravelTimeMatrix> current() {
        return Optional.ofNullable(current.get());
    }

    @Override
    public void replace(TravelTimeMatrix matrix) {
        current.set(Objects.requireNonNull(matrix, "matrix 不能为空"));
    }
}