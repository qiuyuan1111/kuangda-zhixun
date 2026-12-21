package cn.edu.cumt.campus.search.domain.model;

/**
 * C-10 到达时空座预计引擎输出，字段与 IF-C-04 NearbyItem 的预计字段一一对应。
 *
 * <p>样本不足时 low/high 为 null、seatProbability=INSUFFICIENT；OUT_OF_RANGE 不输出预计区间（low/high=null），
 * 但可按有效历史样本给出概率档。预测值绝不允许被标为 MEASURED。</p>
 */
public record ArrivalSeatPrediction(
        Integer freeSeatLow,
        Integer freeSeatHigh,
        String seatProbability,
        String horizon,
        String basis,
        int sampleDays,
        double probabilityPercent
) {
    public static final String INSUFFICIENT = "INSUFFICIENT";
    public static final String HIGH = "HIGH";
    public static final String MEDIUM = "MEDIUM";
    public static final String LOW = "LOW";

    public static final String REALTIME = "REALTIME";
    public static final String SAME_DAY = "SAME_DAY";
    public static final String OUT_OF_RANGE = "OUT_OF_RANGE";

    public static final String MEASURED = "MEASURED";
    public static final String FORECAST = "FORECAST";
    public static final String HISTORICAL = "HISTORICAL";
}