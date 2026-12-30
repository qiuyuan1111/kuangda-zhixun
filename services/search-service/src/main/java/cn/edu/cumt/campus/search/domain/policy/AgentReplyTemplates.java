package cn.edu.cumt.campus.search.domain.policy;

import cn.edu.cumt.campus.search.domain.model.BuildingBrief;
import cn.edu.cumt.campus.search.domain.model.MonitorFrame;
import cn.edu.cumt.campus.search.domain.model.OpeningSlotMapping;
import cn.edu.cumt.campus.search.domain.model.RoomEligibility;
import cn.edu.cumt.campus.search.domain.model.SeatEvaluation;
import cn.edu.cumt.campus.search.domain.model.SlotWindow;
import cn.edu.cumt.campus.search.domain.model.StaleState;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * C 模块对话的确定性解释模板：只把只读工具返回值渲染成自然语言，
 * 不生成、不推算任何数值；无数据或无有效状态时如实说明，不编造数字。
 */
public final class AgentReplyTemplates {

    private static final ZoneId BEIJING = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter HH_MM = DateTimeFormatter.ofPattern("HH:mm");
    private static final int MAX_ROOM_LIST = 20;

    private AgentReplyTemplates() {
    }

    /**
     * 开放规则（A IF-A-11a 时段映射 + 冻结默认起止时刻）。
     */
    public static String openingRule(OpeningSlotMapping mapping) {
        if (mapping == null || mapping.isEmpty()) {
            return "暂未查询到开放规则中的时段安排。";
        }
        Map<String, List<String>> slotsByPair = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : mapping.slotToPeriodPair().entrySet()) {
            slotsByPair.computeIfAbsent(entry.getValue(), key -> new ArrayList<>()).add(entry.getKey());
        }
        List<String> pairs = new ArrayList<>(slotsByPair.keySet());
        pairs.sort(Comparator.comparingInt(pair -> minSlotIndex(slotsByPair.get(pair))));
        Map<String, SlotWindow> defaultWindows = SlotWindow.defaultWindows();
        StringBuilder text = new StringBuilder("当前开放规则中的时段安排：");
        boolean first = true;
        for (String pair : pairs) {
            SlotWindow window = mapping.pairWindows().get(pair);
            if (window == null) {
                window = defaultWindows.get(pair);
            }
            if (!first) {
                text.append("；");
            }
            first = false;
            // 面向用户只展示“第几节”与时间范围，不暴露内部时段编号（如 S3）。
            text.append("第").append(pair).append("节");
            if (window != null) {
                text.append(' ').append(window.start().format(HH_MM))
                        .append('-').append(window.end().format(HH_MM));
            }
        }
        return text.append('。').toString();
    }

    /**
     * 楼栋/教学楼清单（A IF-A-12）；按问句粗略筛选类型，不改变楼栋主数据。
     */
    public static String buildingDirectory(List<BuildingBrief> buildings, String message) {
        String kind = null;
        String label = "楼栋";
        String query = message == null ? "" : message;
        if (query.contains("宿舍") || query.contains("公寓")) {
            kind = "DORM";
            label = "学生公寓";
        } else if (query.contains("教学楼") || query.contains("教室") || query.contains("自习")) {
            kind = "TEACHING";
            label = "教学楼";
        }
        List<BuildingBrief> selected = new ArrayList<>();
        if (buildings != null) {
            for (BuildingBrief building : buildings) {
                if (building == null || building.buildingId() == null || building.buildingId().isBlank()) {
                    continue;
                }
                if (kind != null && !kind.equalsIgnoreCase(building.buildingType())) {
                    continue;
                }
                selected.add(building);
            }
        }
        if (selected.isEmpty()) {
            return "暂未查询到" + label + "信息。";
        }
        StringBuilder text = new StringBuilder("当前启用的").append(label).append("有：");
        for (int i = 0; i < selected.size(); i++) {
            if (i > 0) {
                text.append("、");
            }
            BuildingBrief building = selected.get(i);
            String name = building.buildingName() == null || building.buildingName().isBlank()
                    ? building.buildingId() : building.buildingName().trim();
            text.append(name);
            if (!name.equals(building.buildingId().trim()) && building.buildingId() != null
                    && !building.buildingId().isBlank()) {
                text.append('（').append(building.buildingId().trim()).append('）');
            }
        }
        return text.append('。').toString();
    }

    /**
     * 指定楼栋的教室清单（A IF-A-01 资格清单；只列房间号，不推断资格）。
     */
    public static String roomList(BuildingBrief building, List<RoomEligibility> rooms) {
        String label = displayName(building);
        if (rooms == null || rooms.isEmpty()) {
            return "暂未查询到" + label + "的教室信息。";
        }
        Set<String> roomNos = new TreeSet<>();
        for (RoomEligibility room : rooms) {
            if (room == null) {
                continue;
            }
            String no = room.roomNo() == null || room.roomNo().isBlank() ? room.roomId() : room.roomNo();
            if (no != null && !no.isBlank()) {
                roomNos.add(no.trim());
            }
        }
        if (roomNos.isEmpty()) {
            return "暂未查询到" + label + "的教室信息。";
        }
        StringBuilder text = new StringBuilder(label).append("共有 ").append(roomNos.size()).append(" 间教室：");
        int shown = 0;
        for (String roomNo : roomNos) {
            if (shown >= MAX_ROOM_LIST) {
                break;
            }
            if (shown > 0) {
                text.append("、");
            }
            text.append(roomNo);
            shown++;
        }
        if (roomNos.size() > MAX_ROOM_LIST) {
            text.append(" 等");
        }
        return text.append('。').toString();
    }

    /**
     * 单间教室状态（A 开放资格 + B 最新监测 + E 限制快照经 SeatAvailabilityPolicy 评估）。
     * 空座数只取 evaluation.recommendableFree()，未知时不折算为 0。
     */
    public static String roomStatus(String label,
                                    LocalDate date,
                                    String slot,
                                    RoomEligibility room,
                                    MonitorFrame frame,
                                    SeatEvaluation evaluation) {
        StringBuilder text = new StringBuilder(label);
        if (date != null || slot != null) {
            text.append('（');
            if (date != null) {
                text.append(date);
            }
            if (slot != null) {
                if (date != null) {
                    text.append(' ');
                }
                text.append(periodLabel(slot));
            }
            text.append('）');
        }
        if (room == null) {
            return text.append("暂未查询到开放资格信息。").toString();
        }
        if (room.temporarilyClosed()) {
            text.append("临时关闭，暂不开放");
            appendReason(text, room.reason());
            return text.append('。').toString();
        }
        if (!RoomEligibility.AVAILABLE.equalsIgnoreCase(room.eligibility())) {
            text.append("暂不开放");
            appendReason(text, room.reason());
            return text.append('。').toString();
        }
        text.append("当前开放。");
        if (frame == null) {
            return text.append("暂无最新监测数据，暂无法判断当前可推荐空座数。").toString();
        }
        if (evaluation != null && evaluation.recommendableFree() != null
                && evaluation.stale() == StaleState.FRESH) {
            text.append("最新监测显示，当前有 ").append(evaluation.recommendableFree())
                    .append(" 个可推荐空座");
            appendCaptureTime(text, evaluation.latestCaptureTime() != null
                    ? evaluation.latestCaptureTime() : captureTime(frame));
            return text.append('。').toString();
        }
        OffsetDateTime capture = evaluation != null && evaluation.latestCaptureTime() != null
                ? evaluation.latestCaptureTime() : captureTime(frame);
        if (evaluation != null && evaluation.stale() == StaleState.EXPIRED && capture != null) {
            text.append("最新监测采集于 ").append(captureTimeText(capture))
                    .append("，已超过时效，暂无法判断当前可推荐空座数。");
            return text.toString();
        }
        String reason = evaluation == null ? null : evaluation.reason();
        if ("RESTRICTION_UNAVAILABLE".equals(reason) || "RESTRICTION_LAYOUT_MISMATCH".equals(reason)) {
            text.append("暂无法确认座位限制信息，暂无法判断当前可推荐空座数。");
        } else {
            text.append("最新监测数据不足以确认座位状态，暂无法判断当前可推荐空座数。");
        }
        return text.toString();
    }

    /** 教室展示名：楼栋名称 + 房间号（缺省回退编号）。 */
    public static String roomLabel(BuildingBrief building, String buildingId, String roomNo) {
        String buildingPart = building == null ? null : displayName(building);
        if (buildingPart == null || buildingPart.isBlank() || buildingPart.equals("楼栋")) {
            buildingPart = buildingId == null ? "" : buildingId.trim();
        }
        return (buildingPart + " " + (roomNo == null ? "" : roomNo.trim())).trim();
    }

    private static String periodLabel(String slot) {
        String pair = OpeningSlotMapping.defaults().periodPairFor(slot);
        if (pair == null || pair.isBlank()) {
            return "当前时段";
        }
        SlotWindow window = SlotWindow.defaultWindows().get(pair);
        if (window == null) {
            return "第" + pair + "节";
        }
        return "第" + pair + "节 " + window.start().format(HH_MM) + "-" + window.end().format(HH_MM);
    }

    private static int minSlotIndex(List<String> slots) {
        int min = Integer.MAX_VALUE;
        if (slots != null) {
            for (String slot : slots) {
                Integer value = SlotPolicy.parseSlotNo(slot);
                if (value != null && value < min) {
                    min = value;
                }
            }
        }
        return min;
    }

    private static String displayName(BuildingBrief building) {
        if (building == null) {
            return "该楼栋";
        }
        if (building.buildingName() != null && !building.buildingName().isBlank()) {
            return building.buildingName().trim();
        }
        if (building.buildingId() != null && !building.buildingId().isBlank()) {
            return building.buildingId().trim();
        }
        return "该楼栋";
    }

    private static void appendReason(StringBuilder text, String reason) {
        if (reason != null && !reason.isBlank()) {
            text.append("（原因：").append(reasonText(reason)).append('）');
        }
    }

    /** 只向用户展示中文原因，不暴露后端状态枚举。 */
    private static String reasonText(String reason) {
        String normalized = reason.trim().toUpperCase(java.util.Locale.ROOT);
        return switch (normalized) {
            case "NO_NOTICE" -> "暂无开放通知";
            case "EXPIRED" -> "开放通知已过期";
            case "NOT_OPEN" -> "当前不在开放时段";
            case "CLOSED" -> "临时关闭";
            default -> "暂不符合开放条件";
        };
    }

    private static OffsetDateTime captureTime(MonitorFrame frame) {
        if (frame == null || frame.captureTime() == null) {
            return null;
        }
        return frame.captureTime().atZone(BEIJING).toOffsetDateTime();
    }

    private static void appendCaptureTime(StringBuilder text, OffsetDateTime capture) {
        if (capture != null) {
            text.append("（采集时间 ").append(captureTimeText(capture)).append('）');
        }
    }

    private static String captureTimeText(OffsetDateTime capture) {
        return capture.atZoneSameInstant(BEIJING).format(HH_MM);
    }
}