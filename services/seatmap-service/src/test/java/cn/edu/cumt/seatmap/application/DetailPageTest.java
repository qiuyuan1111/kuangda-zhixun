package cn.edu.cumt.seatmap.application;

import cn.edu.cumt.seatmap.application.DetailPage.Detail;
import cn.edu.cumt.seatmap.application.DetailPage.InvalidInfo;
import cn.edu.cumt.seatmap.application.DetailPage.Room;
import cn.edu.cumt.seatmap.application.DetailPage.Seat;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;

import static cn.edu.cumt.seatmap.application.DetailPage.DisplayState.FREE;
import static java.math.BigDecimal.ONE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

class DetailPageTest {
    private static final Room ROOM = new Room(null, 0, null);
    private static final Seat SEAT = new Seat("key", ONE, ONE, FREE, null);

    @Test
    void detailRequiresScopeAndUniqueSeatBindings() {
        var seats = List.of(SEAT);
        assertThatIllegalArgumentException().isThrownBy(() -> detail(null, 1, "S1", seats));
        assertThatIllegalArgumentException().isThrownBy(() -> detail(ROOM, 0, "S1", seats));
        assertThatIllegalArgumentException().isThrownBy(() -> detail(ROOM, 1, null, seats));
        assertThatIllegalArgumentException().isThrownBy(() -> detail(ROOM, 1, " ", seats));
        assertThatIllegalArgumentException().isThrownBy(() -> detail(ROOM, 1, "S1", null));
        assertThatIllegalArgumentException().isThrownBy(() -> detail(ROOM, 1, "S1", List.of()));
        assertThatIllegalArgumentException().isThrownBy(() -> detail(ROOM, 1, "S1", List.of(SEAT, SEAT)));
        assertThatIllegalArgumentException().isThrownBy(() -> new DetailPage("key\n", detail(ROOM, 1, "S1", seats)));
        assertThatIllegalArgumentException().isThrownBy(() -> new Room(null, -1, null));
    }

    @Test
    void coordinatesHaveAtMostSixFractionDigitsAndAreNeverRounded() {
        var extra = new BigDecimal("1.0000001");
        assertThatIllegalArgumentException().isThrownBy(() -> new Seat("k", extra, ONE, FREE, null));
        assertThatIllegalArgumentException().isThrownBy(() -> new Seat("k", ONE, extra, FREE, true));
        var seat = new Seat("k", new BigDecimal("0.1234560"), new BigDecimal("0.000001"), FREE, false);
        assertThat(seat.x()).isEqualTo(new BigDecimal("0.123456"));
        assertThat(seat.y()).isEqualTo(new BigDecimal("0.000001"));
    }

    @Test
    void invalidSeatAndInvalidationFieldsAreRejected() {
        assertThatIllegalArgumentException().isThrownBy(() -> new Seat(null, ONE, ONE, FREE, null));
        assertThatIllegalArgumentException().isThrownBy(() -> new Seat(" ", ONE, ONE, FREE, null));
        assertThatIllegalArgumentException().isThrownBy(() -> new Seat("k", null, ONE, FREE, null));
        assertThatIllegalArgumentException().isThrownBy(() -> new Seat("k", ONE, null, FREE, null));
        assertThatIllegalArgumentException().isThrownBy(() -> new Seat("k", ONE, ONE, null, null));
        assertThatIllegalArgumentException().isThrownBy(() -> new InvalidInfo(null, OffsetDateTime.MAX));
        assertThatIllegalArgumentException().isThrownBy(() -> new InvalidInfo(DetailPage.InvalidType.STALE, null));
    }

    private static Detail detail(Room room, long version, String slot, List<Seat> seats) {
        return new Detail(room, version, slot, null, null, null, false, seats);
    }
}
