package cn.edu.cumt.seatmap.domain;

import java.time.LocalDate;

public record RoomSlot(String roomId, LocalDate date, String slot) {
}
