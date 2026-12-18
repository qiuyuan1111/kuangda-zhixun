package cn.edu.cumt.seatmap.domain;

import cn.edu.cumt.seatmap.domain.PublishedLayout.Position;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PublishedLayoutTest {
    @ParameterizedTest
    @CsvSource({
            "A,2,2,0.75,0.5",     // 位置编号重复
            "B,1,1,0.75,0.5",     // 行列重复
            "B,1,2,0.5000,0.50",  // 同点不同精度
            "B,3,1,0.75,0.5",     // 超出行数
            "B,1,3,0.75,0.5",     // 超出列数
            "B,2,1,0.1234567,0.5",
            "B,2,1,100000000,0.5",
            "B,0,1,0.75,0.5"
    })
    void rejectsAmbiguousOrLossyGeometry(String posId, int row, int col, BigDecimal x, BigDecimal y) {
        var first = new Position("A", 1, 1, new BigDecimal("0.5"), new BigDecimal("0.5"));
        assertThatThrownBy(() -> new PublishedLayout("R", 1, 2, 2, 2, Instant.EPOCH,
                List.of(first, new Position(posId, row, col, x, y)))).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void fullLayoutIsNotPaginatedOrTruncatedAtOneHundred() {
        var seats = IntStream.rangeClosed(1, 108).mapToObj(i -> new Position("P" + i, (i - 1) / 12 + 1,
                (i - 1) % 12 + 1, BigDecimal.valueOf(i, 6), BigDecimal.ZERO)).toList();
        var layout = new PublishedLayout("R", 3, 108, 9, 12, Instant.EPOCH, seats);
        assertThat(layout.positions()).hasSize(108);
        assertThat(layout.positions().getLast().x()).isEqualByComparingTo("0.000108");
    }
}
