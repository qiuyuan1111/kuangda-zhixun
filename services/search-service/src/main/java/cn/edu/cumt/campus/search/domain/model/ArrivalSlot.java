package cn.edu.cumt.campus.search.domain.model;

/**
 * 按到达时刻匹配到的单节编号、所属双节段与时段窗口。
 */
public record ArrivalSlot(String slot, String periodPair, SlotWindow window) {
}