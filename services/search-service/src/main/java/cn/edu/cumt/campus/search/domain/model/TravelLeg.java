package cn.edu.cumt.campus.search.domain.model;

/**
 * 单条楼栋间耗时（秒）及来源标注。
 */
public record TravelLeg(int durationSeconds, TravelTimeSource source) {

    public TravelLeg {
        if (durationSeconds < 0) {
            throw new IllegalArgumentException("耗时不能为负");
        }
        if (source == null) {
            throw new IllegalArgumentException("source 不能为空");
        }
    }
}