package cn.edu.cumt.campus.search.domain.model;

/**
 * A A-API-20 校历映射条目。
 */
public record CalendarDay(
        String calendarDate,
        Integer academicWeek,
        Integer weekday,
        String dayType,
        Boolean collectionEnabled
) {
}
