package cn.edu.cumt.campus.search.domain.policy;

import cn.edu.cumt.campus.search.domain.model.ArrivalSeatPrediction;
import cn.edu.cumt.campus.search.domain.model.RoomTideSample;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * C-10 到达时空座预计引擎（FR-C-012 / TC-C-013，contracts/openapi/module-c.yaml IF-C-04）：
 * <ul>
 *   <li>预测期三档：距到达 ≤30 min 为 REALTIME；同日 30 min～4 h 为 SAME_DAY；&gt;4 h 或跨日为 OUT_OF_RANGE。</li>
 *   <li>有效日与未知占比门槛：同一时段只取该教室当时 AVAILABLE 的历史有效日（同日去重），
 *       有效日 &lt;10、未知占比 &gt;30% 或可判定座位为 0 时输出 INSUFFICIENT，low/high 保持 null，禁止补默认值。</li>
 *   <li>预计空座区间：历史同时段空座分布的 P25～P75（最近秩法，整数）。</li>
 *   <li>到座概率档：有效样本中到达时至少 1 个可推荐空座的天数占比，P≥80% 为 HIGH，50%≤P&lt;80% 为 MEDIUM，
 *       P&lt;50% 为 LOW。</li>
 *   <li>依据标注：REALTIME 且有有效实测 freeSeatNow → MEASURED；SAME_DAY 或样本充足的非实测预测 → FORECAST；
 *       OUT_OF_RANGE 或样本不足且无实时实测 → HISTORICAL。预测值不得标为 MEASURED。</li>
 * </ul>
 */
public final class ArrivalSeatPredictor {

    public static final int REALTIME_MAX_SECONDS = 30 * 60;
    public static final int SAME_DAY_MAX_SECONDS = 4 * 60 * 60;
    public static final int MIN_VALID_DAYS = 10;
    public static final double MAX_UNKNOWN_RATE = 30.0;
    public static final double HIGH_PROBABILITY = 80.0;
    public static final double MEDIUM_PROBABILITY = 50.0;

    private static final ZoneId CAMPUS_ZONE = ZoneId.of("Asia/Shanghai");

    private ArrivalSeatPredictor() {
    }

    public static String horizon(Instant arrival, Instant now) {
        Instant safeNow = now == null ? Instant.now() : now;
        Instant safeArrival = arrival == null ? safeNow : arrival;
        LocalDate arrivalDate = safeArrival.atZone(CAMPUS_ZONE).toLocalDate();
        LocalDate nowDate = safeNow.atZone(CAMPUS_ZONE).toLocalDate();
        if (!arrivalDate.equals(nowDate)) {
            return ArrivalSeatPrediction.OUT_OF_RANGE;
        }
        Duration diff = Duration.between(safeNow, safeArrival);
        if (diff.isNegative()) {
            diff = Duration.ZERO;
        }
        if (diff.compareTo(Duration.ofSeconds(REALTIME_MAX_SECONDS)) <= 0) {
            return ArrivalSeatPrediction.REALTIME;
        }
        if (diff.compareTo(Duration.ofSeconds(SAME_DAY_MAX_SECONDS)) <= 0) {
            return ArrivalSeatPrediction.SAME_DAY;
        }
        return ArrivalSeatPrediction.OUT_OF_RANGE;
    }

    public static ArrivalSeatPrediction predict(Integer freeSeatNow,
                                                List<RoomTideSample> history,
                                                Instant now,
                                                Instant arrival) {
        String horizon = horizon(arrival, now);
        Stats stats = analyze(history);
        boolean sufficient = stats.sufficient();
        String probability = sufficient ? band(stats.probabilityPercent) : ArrivalSeatPrediction.INSUFFICIENT;
        Integer low = null;
        Integer high = null;
        if (sufficient && !ArrivalSeatPrediction.OUT_OF_RANGE.equals(horizon)) {
            low = stats.p25;
            high = stats.p75;
        }
        String basis = basis(horizon, freeSeatNow, sufficient);
        return new ArrivalSeatPrediction(
                low,
                high,
                probability,
                horizon,
                basis,
                stats.validDays,
                sufficient ? stats.probabilityPercent : 0.0
        );
    }

    private static String basis(String horizon, Integer freeSeatNow, boolean sufficient) {
        if (ArrivalSeatPrediction.OUT_OF_RANGE.equals(horizon)) {
            return ArrivalSeatPrediction.HISTORICAL;
        }
        if (ArrivalSeatPrediction.REALTIME.equals(horizon) && freeSeatNow != null) {
            return ArrivalSeatPrediction.MEASURED;
        }
        if (sufficient || ArrivalSeatPrediction.SAME_DAY.equals(horizon)) {
            return ArrivalSeatPrediction.FORECAST;
        }
        return ArrivalSeatPrediction.HISTORICAL;
    }

    private static Stats analyze(List<RoomTideSample> history) {
        if (history == null || history.isEmpty()) {
            return Stats.insufficient();
        }
        // 同一自然日只保留一条有效样本，避免重复日期放大样本量。
        // 重复日期采用确定性 first-wins 策略（保留首次出现条目，其余忽略）；数据适配层应保证每天仅返回一条同口径聚合样本。
        Map<LocalDate, RoomTideSample> byDate = new LinkedHashMap<>();
        for (RoomTideSample sample : history) {
            if (sample == null || sample.date() == null || !sample.roomAvailable()) {
                continue;
            }
            byDate.putIfAbsent(sample.date(), sample);
        }
        int validDays = byDate.size();
        if (validDays == 0) {
            return Stats.insufficient();
        }
        long decidableTotal = 0L;
        long unknownTotal = 0L;
        List<Integer> freeSeats = new ArrayList<>(validDays);
        for (RoomTideSample sample : byDate.values()) {
            decidableTotal += sample.decidableSeats();
            unknownTotal += sample.unknownSeats();
            freeSeats.add(sample.recommendableFree());
        }
        long observed = decidableTotal + unknownTotal;
        double unknownRate = observed <= 0L ? 100.0 : unknownTotal * 100.0 / observed;
        if (validDays < MIN_VALID_DAYS || decidableTotal <= 0L || unknownRate > MAX_UNKNOWN_RATE) {
            return new Stats(validDays, 0.0, null, null, false);
        }
        freeSeats.sort(Comparator.naturalOrder());
        int p25 = percentile(freeSeats, 25);
        int p75 = percentile(freeSeats, 75);
        long daysWithSeat = freeSeats.stream().filter(v -> v >= 1).count();
        double probability = roundOneDecimal(daysWithSeat * 100.0 / validDays);
        return new Stats(validDays, probability, p25, p75, true);
    }

    private static int percentile(List<Integer> sorted, double percent) {
        int index = (int) Math.ceil(percent / 100.0 * sorted.size()) - 1;
        index = Math.max(0, Math.min(sorted.size() - 1, index));
        return sorted.get(index);
    }

    private static String band(double probabilityPercent) {
        if (probabilityPercent >= HIGH_PROBABILITY) {
            return ArrivalSeatPrediction.HIGH;
        }
        if (probabilityPercent >= MEDIUM_PROBABILITY) {
            return ArrivalSeatPrediction.MEDIUM;
        }
        return ArrivalSeatPrediction.LOW;
    }

    private static double roundOneDecimal(double value) {
        return Math.round(value * 10.0) / 10.0;
    }

    private record Stats(int validDays, double probabilityPercent, Integer p25, Integer p75, boolean sufficient) {
        private static Stats insufficient() {
            return new Stats(0, 0.0, null, null, false);
        }
    }
}