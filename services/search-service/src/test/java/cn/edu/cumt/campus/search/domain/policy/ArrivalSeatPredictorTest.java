package cn.edu.cumt.campus.search.domain.policy;

import cn.edu.cumt.campus.search.domain.model.ArrivalSeatPrediction;
import cn.edu.cumt.campus.search.domain.model.RoomTideSample;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * C-10 / FR-C-012 到达时空座预计、到座概率档与预测期三档标注引擎单元测试（TC-C-013 口径）。
 */
class ArrivalSeatPredictorTest {

    private static final Instant NOW = Instant.parse("2026-12-17T01:00:00Z"); // 北京时间 09:00

    @Test
    void horizonSplitsAtThirtyMinutesFourHoursAndCrossDay() {
        assertEquals("REALTIME", ArrivalSeatPredictor.horizon(NOW.plusSeconds(1800), NOW));
        assertEquals("SAME_DAY", ArrivalSeatPredictor.horizon(NOW.plusSeconds(1801), NOW));
        assertEquals("SAME_DAY", ArrivalSeatPredictor.horizon(NOW.plusSeconds(4 * 3600), NOW));
        assertEquals("OUT_OF_RANGE", ArrivalSeatPredictor.horizon(NOW.plusSeconds(4 * 3600 + 1), NOW));
        assertEquals("OUT_OF_RANGE", ArrivalSeatPredictor.horizon(NOW.plusSeconds(20 * 3600), NOW));
    }

    @Test
    void horizonRejectsCrossMidnightBeforeRealtimeAndComparesFullDuration() {
        // 23:50 -> 次日 00:10，虽仅相差 20 分钟且仍在 30 分钟内，跨日必须先判 OUT_OF_RANGE。
        Instant lateNight = Instant.parse("2026-12-17T15:50:00Z"); // 北京时间 23:50
        Instant afterMidnight = Instant.parse("2026-12-17T16:10:00Z"); // 北京时间次日 00:10
        assertEquals("OUT_OF_RANGE", ArrivalSeatPredictor.horizon(afterMidnight, lateNight));

        // 阈值恰好相等仍属当前档位；超出 1 毫秒即进入下一档（不得使用 getSeconds() 截断小数秒）。
        assertEquals("REALTIME", ArrivalSeatPredictor.horizon(NOW.plusMillis(30 * 60 * 1000L), NOW));
        assertEquals("SAME_DAY", ArrivalSeatPredictor.horizon(NOW.plusMillis(30 * 60 * 1000L + 1), NOW));
        assertEquals("SAME_DAY", ArrivalSeatPredictor.horizon(NOW.plusMillis(4 * 3600 * 1000L), NOW));
        assertEquals("OUT_OF_RANGE", ArrivalSeatPredictor.horizon(NOW.plusMillis(4 * 3600 * 1000L + 1), NOW));

        List<RoomTideSample> history = samples(1, 2, 3, 4, 5, 6, 7, 8, 9, 10);

        ArrivalSeatPrediction crossMidnight = ArrivalSeatPredictor.predict(7, history, lateNight, afterMidnight);
        assertEquals("OUT_OF_RANGE", crossMidnight.horizon());
        assertEquals("HISTORICAL", crossMidnight.basis(), "跨日按 OUT_OF_RANGE 标 HISTORICAL，即使当前有实测");
        assertNull(crossMidnight.freeSeatLow());
        assertNull(crossMidnight.freeSeatHigh());

        ArrivalSeatPrediction exactRealtime = ArrivalSeatPredictor.predict(
                7, history, NOW, NOW.plusMillis(30 * 60 * 1000L));
        assertEquals("REALTIME", exactRealtime.horizon());
        assertEquals("MEASURED", exactRealtime.basis());
        assertEquals(3, exactRealtime.freeSeatLow());
        assertEquals(8, exactRealtime.freeSeatHigh());

        ArrivalSeatPrediction oneMsPastRealtime = ArrivalSeatPredictor.predict(
                7, history, NOW, NOW.plusMillis(30 * 60 * 1000L + 1));
        assertEquals("SAME_DAY", oneMsPastRealtime.horizon());
        assertEquals("FORECAST", oneMsPastRealtime.basis());
        assertEquals(3, oneMsPastRealtime.freeSeatLow());
        assertEquals(8, oneMsPastRealtime.freeSeatHigh());

        ArrivalSeatPrediction exactSameDay = ArrivalSeatPredictor.predict(
                7, history, NOW, NOW.plusMillis(4 * 3600 * 1000L));
        assertEquals("SAME_DAY", exactSameDay.horizon());
        assertEquals("FORECAST", exactSameDay.basis());
        assertEquals(3, exactSameDay.freeSeatLow());
        assertEquals(8, exactSameDay.freeSeatHigh());

        ArrivalSeatPrediction oneMsPastSameDay = ArrivalSeatPredictor.predict(
                7, history, NOW, NOW.plusMillis(4 * 3600 * 1000L + 1));
        assertEquals("OUT_OF_RANGE", oneMsPastSameDay.horizon());
        assertEquals("HISTORICAL", oneMsPastSameDay.basis());
        assertNull(oneMsPastSameDay.freeSeatLow());
        assertNull(oneMsPastSameDay.freeSeatHigh());
    }

    @Test
    void computesP25P75NearestRankAndHighProbability() {
        ArrivalSeatPrediction prediction = ArrivalSeatPredictor.predict(
                null, samples(0, 1, 2, 3, 4, 5, 6, 7, 8, 9), NOW, NOW.plusSeconds(3600));

        assertEquals(2, prediction.freeSeatLow());
        assertEquals(7, prediction.freeSeatHigh());
        assertEquals(90.0, prediction.probabilityPercent());
        assertEquals("HIGH", prediction.seatProbability());
        assertEquals("SAME_DAY", prediction.horizon());
        assertEquals("FORECAST", prediction.basis());
        assertEquals(10, prediction.sampleDays());
    }

    @Test
    void probabilityBandBoundariesAreFiftyAndEighty() {
        ArrivalSeatPrediction medium = ArrivalSeatPredictor.predict(
                null, samples(0, 0, 0, 0, 0, 1, 1, 1, 1, 1), NOW, NOW.plusSeconds(3600));
        assertEquals(50.0, medium.probabilityPercent());
        assertEquals("MEDIUM", medium.seatProbability());

        ArrivalSeatPrediction low = ArrivalSeatPredictor.predict(
                null, samples(0, 0, 0, 0, 0, 0, 1, 1, 1, 1), NOW, NOW.plusSeconds(3600));
        assertEquals(40.0, low.probabilityPercent());
        assertEquals("LOW", low.seatProbability());

        ArrivalSeatPrediction high = ArrivalSeatPredictor.predict(
                null, samples(0, 0, 1, 1, 1, 1, 1, 1, 1, 1), NOW, NOW.plusSeconds(3600));
        assertEquals(80.0, high.probabilityPercent());
        assertEquals("HIGH", high.seatProbability());
    }

    @Test
    void fewerThanTenValidDaysIsInsufficientWithoutDefaultFill() {
        ArrivalSeatPrediction prediction = ArrivalSeatPredictor.predict(
                null, samples(1, 2, 3, 4, 5, 6, 7, 8, 9), NOW, NOW.plusSeconds(3600));

        assertEquals("INSUFFICIENT", prediction.seatProbability());
        assertNull(prediction.freeSeatLow());
        assertNull(prediction.freeSeatHigh());
        assertEquals(9, prediction.sampleDays());
        assertEquals(0.0, prediction.probabilityPercent());
    }

    @Test
    void unknownRateAboveThirtyPercentOrZeroDecidableSeatsIsInsufficient() {
        List<RoomTideSample> unknownHeavy = new ArrayList<>();
        List<RoomTideSample> noDecidable = new ArrayList<>();
        for (int day = 1; day <= 10; day++) {
            LocalDate date = LocalDate.of(2026, 11, day);
            unknownHeavy.add(new RoomTideSample(date, true, 40, 20, 8));
            noDecidable.add(new RoomTideSample(date, true, 0, 10, 8));
        }

        ArrivalSeatPrediction unknown = ArrivalSeatPredictor.predict(
                null, unknownHeavy, NOW, NOW.plusSeconds(3600));
        assertEquals("INSUFFICIENT", unknown.seatProbability());
        assertNull(unknown.freeSeatLow());

        ArrivalSeatPrediction zero = ArrivalSeatPredictor.predict(
                null, noDecidable, NOW, NOW.plusSeconds(3600));
        assertEquals("INSUFFICIENT", zero.seatProbability());
        assertNull(zero.freeSeatHigh());
    }

    @Test
    void unavailableSamplesAndDuplicateDatesAreNotCountedAsValidDays() {
        List<RoomTideSample> history = new ArrayList<>();
        for (int day = 1; day <= 10; day++) {
            history.add(new RoomTideSample(LocalDate.of(2026, 11, day), false, 60, 0, 9));
        }
        history.add(new RoomTideSample(LocalDate.of(2026, 11, 11), true, 60, 0, 5));
        history.add(new RoomTideSample(LocalDate.of(2026, 11, 11), true, 60, 0, 6));
        for (int day = 13; day <= 20; day++) {
            history.add(new RoomTideSample(LocalDate.of(2026, 11, day), true, 60, 0, 4));
        }

        ArrivalSeatPrediction prediction = ArrivalSeatPredictor.predict(
                null, history, NOW, NOW.plusSeconds(3600));

        assertEquals(9, prediction.sampleDays(), "不可用样本与同日期重复样本不得放大有效日数");
        assertEquals("INSUFFICIENT", prediction.seatProbability());
    }

    @Test
    void duplicateDateKeepsFirstSampleDeterministically() {
        List<RoomTideSample> history = new ArrayList<>();
        history.add(new RoomTideSample(LocalDate.of(2026, 11, 1), true, 60, 0, 0));
        history.add(new RoomTideSample(LocalDate.of(2026, 11, 1), true, 60, 0, 9));
        for (int day = 2; day <= 10; day++) {
            history.add(new RoomTideSample(LocalDate.of(2026, 11, day), true, 60, 0, 0));
        }

        ArrivalSeatPrediction prediction = ArrivalSeatPredictor.predict(
                null, history, NOW, NOW.plusSeconds(3600));

        assertEquals(10, prediction.sampleDays());
        assertEquals(0.0, prediction.probabilityPercent(), "同日重复条目忽略后续值，不改变首条样本");
        assertEquals("LOW", prediction.seatProbability());
    }

    @Test
    void basisBoundariesForInsufficientSamplesAndOutOfRangeMeasuredNow() {
        List<RoomTideSample> history = samples(1, 2, 3, 4, 5, 6, 7, 8, 9, 10);

        ArrivalSeatPrediction sameDayInsufficient = ArrivalSeatPredictor.predict(
                null, List.of(), NOW, NOW.plusSeconds(3600));
        assertEquals("SAME_DAY", sameDayInsufficient.horizon());
        assertEquals("FORECAST", sameDayInsufficient.basis(), "同日远期即使样本不足仍按预测期标 FORECAST");
        assertEquals("INSUFFICIENT", sameDayInsufficient.seatProbability());
        assertNull(sameDayInsufficient.freeSeatLow());
        assertNull(sameDayInsufficient.freeSeatHigh());

        ArrivalSeatPrediction realtimeInsufficientWithLive = ArrivalSeatPredictor.predict(
                7, List.of(), NOW, NOW.plusSeconds(600));
        assertEquals("REALTIME", realtimeInsufficientWithLive.horizon());
        assertEquals("MEASURED", realtimeInsufficientWithLive.basis(), "freeSeatNow 有效实测优先标 MEASURED");
        assertEquals("INSUFFICIENT", realtimeInsufficientWithLive.seatProbability());
        assertNull(realtimeInsufficientWithLive.freeSeatLow());

        ArrivalSeatPrediction outOfRangeWithLive = ArrivalSeatPredictor.predict(
                7, history, NOW, NOW.plusSeconds(5 * 3600));
        assertEquals("OUT_OF_RANGE", outOfRangeWithLive.horizon());
        assertEquals("HISTORICAL", outOfRangeWithLive.basis());
        assertEquals("HIGH", outOfRangeWithLive.seatProbability());
        assertNull(outOfRangeWithLive.freeSeatLow());
        assertNull(outOfRangeWithLive.freeSeatHigh());
    }

    @Test
    void outOfRangeOmitsPredictedIntervalButKeepsProbabilityBand() {
        ArrivalSeatPrediction prediction = ArrivalSeatPredictor.predict(
                null, samples(1, 2, 3, 4, 5, 6, 7, 8, 9, 10), NOW, NOW.plusSeconds(5 * 3600));

        assertEquals("OUT_OF_RANGE", prediction.horizon());
        assertEquals("HISTORICAL", prediction.basis());
        assertNull(prediction.freeSeatLow());
        assertNull(prediction.freeSeatHigh());
        assertEquals("HIGH", prediction.seatProbability());
    }

    @Test
    void basisMarksOnlyRealtimeLiveStateAsMeasured() {
        List<RoomTideSample> history = samples(1, 2, 3, 4, 5, 6, 7, 8, 9, 10);

        ArrivalSeatPrediction measured = ArrivalSeatPredictor.predict(
                7, history, NOW, NOW.plusSeconds(600));
        assertEquals("REALTIME", measured.horizon());
        assertEquals("MEASURED", measured.basis());

        ArrivalSeatPrediction realtimeForecast = ArrivalSeatPredictor.predict(
                null, history, NOW, NOW.plusSeconds(600));
        assertEquals("REALTIME", realtimeForecast.horizon());
        assertEquals("FORECAST", realtimeForecast.basis());

        ArrivalSeatPrediction noSample = ArrivalSeatPredictor.predict(
                null, List.of(), NOW, NOW.plusSeconds(600));
        assertEquals("REALTIME", noSample.horizon());
        assertEquals("HISTORICAL", noSample.basis());
        assertEquals("INSUFFICIENT", noSample.seatProbability());

        ArrivalSeatPrediction sameDayWithMeasuredNow = ArrivalSeatPredictor.predict(
                7, history, NOW, NOW.plusSeconds(2700));
        assertEquals("SAME_DAY", sameDayWithMeasuredNow.horizon());
        assertEquals("FORECAST", sameDayWithMeasuredNow.basis(), "同日远期即使当前有实测也必须标预计");
    }

    private static List<RoomTideSample> samples(int... freeSeats) {
        List<RoomTideSample> list = new ArrayList<>();
        for (int i = 0; i < freeSeats.length; i++) {
            list.add(new RoomTideSample(LocalDate.of(2026, 11, i + 1), true, 60, 0, freeSeats[i]));
        }
        return list;
    }
}
