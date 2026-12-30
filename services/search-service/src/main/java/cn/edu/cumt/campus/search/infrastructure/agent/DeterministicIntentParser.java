package cn.edu.cumt.campus.search.infrastructure.agent;

import cn.edu.cumt.campus.search.domain.model.BuildingBrief;
import cn.edu.cumt.campus.search.domain.model.agent.AgentIntent;
import cn.edu.cumt.campus.search.domain.model.agent.AgentParseContext;
import cn.edu.cumt.campus.search.domain.model.agent.ParsedIntent;
import cn.edu.cumt.campus.search.domain.model.agent.SlotName;
import cn.edu.cumt.campus.search.domain.port.IntentParserPort;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * FR-C-008 / FR-C-016 确定性槽位解析器：只解析日期、时段、教学楼、空座数（及潮汐四项槽位），
 * 不生成、不修改任何数值；无法唯一确定的槽位记为歧义，由服务端按序澄清，不自行假定。
 */
@Component
@ConditionalOnProperty(prefix = "campus.search.agent", name = "provider", havingValue = "deterministic", matchIfMissing = true)
public class DeterministicIntentParser implements IntentParserPort {

    private static final ZoneId BEIJING = ZoneId.of("Asia/Shanghai");
    private static final Pattern ISO_DATE = Pattern.compile("(\\d{4})-(\\d{1,2})-(\\d{1,2})");
    private static final Pattern CN_DATE = Pattern.compile("(\\d{1,2})\\s*月\\s*(\\d{1,2})\\s*[日号]");
    private static final Pattern WEEKDAY = Pattern.compile("(?:周|星期|礼拜)[一二三四五六日天1-7]");
    private static final Pattern SLOT_TOKEN = Pattern.compile("(?i)(?<![A-Za-z0-9])S(\\d{1,2})(?![A-Za-z0-9])");
    private static final Pattern SLOT_CN = Pattern.compile("第\\s*(\\d{1,2})\\s*节");
    private static final Pattern SLOT_RANGE = Pattern.compile("(\\d{1,2})\\s*[-~至到]\\s*(\\d{1,2})\\s*节");
    private static final Pattern SLOT_VAGUE = Pattern.compile("上午|下午|晚上|早上|中午|傍晚|夜里");
    private static final Pattern UNKNOWN_BUILDING = Pattern.compile(
            "教(?:学楼)?\\s*[0-9一二三四五六七八九十]+|[0-9一二三四五六七八九十]+教(?![学])"
                    + "|博\\s*[0-9一二三四五六七八九十]+(?![学])");
    private static final Pattern MIN_FREE_AT_LEAST = Pattern.compile(
            "(?:至少|不少于|不小于|最少|最低|超过|多于)\\s*(\\d+|[一二两三四五六七八九十]+)\\s*个?\\s*(?:可推荐)?(?:空座|空位|座位|位置)?");
    private static final Pattern MIN_FREE_COUNT = Pattern.compile(
            "(\\d+|[一二两三四五六七八九十]+)\\s*个?\\s*(?:可推荐)?(?:空座|空位|座位|位置)\\s*(?:以上|及以上|起)?");
    private static final Pattern MIN_FREE_GE = Pattern.compile(
            "(?:空座数?|空位数?|座位数?)\\s*(?:≥|>=|达到|至少|不少于)\\s*(\\d+)");
    private static final Pattern MIN_FREE_VAGUE = Pattern.compile(
            "有(?:空)?(?:座|位置|地方)|有空座位|空座就行|空位就行");
    private static final Pattern MIN_FREE_UNSURE = Pattern.compile(
            "空一点|空一些|人少一点|人少一些|人少|宽敞|不要太满|几个空座|几个座位|十几个|几十个|一些空座");
    private static final Pattern TIME_PATTERN = Pattern.compile(
            "(?:(\\d{1,2})\\s*[:：]\\s*(\\d{2})|(\\d{1,2})\\s*点\\s*(半|\\d{1,2})?\\s*分?)");
    private static final Pattern ARRIVE_VAGUE = Pattern.compile("一会儿|待会|等会|不久|马上");
    private static final String RELATIVE_DURATION =
            "(?:(\\d+|[零一二两三四五六七八九十]+)\\s*个?\\s*(半)?\\s*(?:小时|钟头)"
                    + "|(半)\\s*个?\\s*(?:小时|钟头)"
                    + "|(\\d+|[零一二两三四五六七八九十]+)\\s*分钟)";
    private static final Pattern RELATIVE_AFTER = Pattern.compile(
            RELATIVE_DURATION + "\\s*(?:以后|之后|后)");
    private static final Pattern RELATIVE_IN = Pattern.compile("过\\s*" + RELATIVE_DURATION);
    private static final Pattern SAME_BUILDING = Pattern.compile(
            "只(?:在|要|考虑)?本楼|仅在?本楼|不跨楼|不要跨楼|限本楼|同楼|本楼内|不出本楼|只要这栋楼|别跨楼");
    private static final Pattern WALK_WITH_WORD = Pattern.compile(
            "(?:步行|走路|走|最多|最远|上限|可接受)\\s*(?:上限|时间)?\\s*(\\d{1,2})\\s*分钟");
    private static final Pattern WALK_WITHIN = Pattern.compile(
            "(\\d{1,2})\\s*分钟\\s*(?:内|以内)\\s*(?:能|可)?\\s*(?:到|走|到达)");
    private static final Pattern TIDE_KEYWORD = Pattern.compile(
            "潮汐|就近|附近|离我近|离我最近|最近的教学楼|到达前");
    private static final Pattern OCCUPANCY_KEYWORD = Pattern.compile(
            "多少人|有多少人|人多少|人多|人少|拥挤|挤不挤|上座率|空教室|空位多|空座多");
    private static final Pattern OPEN_RULE_KEYWORD = Pattern.compile(
            "开放规则|开放时间|作息时间|作息安排|作息|几点开门|几点关门|开门时间|关门时间|开关门时间|"
                    + "什么时候开门|什么时候关门|开放时段|时段安排|上课时间|下课时间|第几节.{0,4}几点|几点.{0,4}第几节");
    /** 明确的教室状态问法（不依赖房间号）；普通寻座的“有空座吗”不在此列，避免抢占搜索意图。 */
    private static final Pattern ROOM_STATUS_CUE = Pattern.compile(
            "教室状态|实时状态|最新状态|监测状态|座位状态|空座情况|座位情况|"
                    + "有课吗|有课么|有人吗|有人么|空着吗|满了吗|满员了吗|能用吗|能自习吗|可以自习吗|"
                    + "能不能自习|可不可以自习|开放吗|开放么");
    private static final Pattern ROOM_STATUS_WITH_ROOM_NO = Pattern.compile(
            "有没有空座|有没有空位|有空座吗|有空位吗|有座吗|空座吗|状态|情况");
    private static final Pattern ROOM_INFO_KEYWORD = Pattern.compile(
            "有哪些教学楼|教学楼有哪些|有哪些楼栋|楼栋有哪些|有哪些楼|楼栋清单|楼栋信息|"
                    + "教学楼清单|教学楼信息|有哪些教室|有哪些自习室|教室列表|教室清单|教室信息|"
                    + "有几间教室|多少间教室");
    private static final Pattern ROOM_NO = Pattern.compile("(?<![0-9A-Za-z-])([A-Za-z]?\\d{3,4})(?![0-9A-Za-z-])");
    private static final Pattern ROOM_ID = Pattern.compile("(?i)(?<![A-Za-z0-9-])([A-Za-z]\\d+-\\d{3,4})(?![A-Za-z0-9-])");
    private static final DateTimeFormatter HH_MM = DateTimeFormatter.ofPattern("H:mm");

    @Override
    public ParsedIntent parse(String message, AgentParseContext context) {
        String text = message == null ? "" : message.trim();
        List<BuildingBrief> buildings = context.buildings() == null ? List.of() : context.buildings();
        EnumSet<SlotName> ambiguous = EnumSet.noneOf(SlotName.class);
        EnumSet<SlotName> invalid = EnumSet.noneOf(SlotName.class);

        // 统一业务 Agent 的只读信息意图：先于普通寻座槽位解析识别，不触发潮汐与澄清。
        String roomNo = parseRoomNo(text);
        AgentIntent intent = detectInfoIntent(text, roomNo);
        if (intent != AgentIntent.SEARCH) {
            String building = parseBuilding(text, buildings, ambiguous, invalid);
            return new ParsedIntent(null, null, building, null, null, null, null, null,
                    false, ambiguous, invalid, intent, intent == AgentIntent.ROOM_STATUS ? roomNo : null);
        }

        LocalDate date = parseDate(text, context.today(), ambiguous, invalid);
        String slot = parseSlot(text, ambiguous, invalid);
        String startPlace = parseStartPlace(text, buildings, ambiguous);
        // 目标楼只从“去除起点短语后的剩余文本”里解析：避免把起点当目的地，
        // 也避免起点与目的地为同一栋楼时被跳过，或带起点的未知目标（如“去博六”）被静默丢弃。
        String destinationText = stripStartPhrases(text, buildings);
        String building = parseBuilding(destinationText, buildings, ambiguous, invalid);
        Integer minFree = parseMinFree(text, ambiguous, invalid);

        OffsetDateTime arriveAt = parseArriveAt(text, date, context, ambiguous, invalid);
        Boolean sameBuildingOnly = SAME_BUILDING.matcher(text).find() ? Boolean.TRUE : null;
        Integer walkLimit = parseWalkLimit(text, ambiguous, invalid);

        boolean tide = startPlace != null || arriveAt != null || sameBuildingOnly != null
                || walkLimit != null || TIDE_KEYWORD.matcher(text).find()
                || OCCUPANCY_KEYWORD.matcher(text).find();

        return new ParsedIntent(date, slot, building, minFree, startPlace, arriveAt,
                sameBuildingOnly, walkLimit, tide, ambiguous, invalid);
    }

    /**
     * 识别只读信息意图：
     * 开放规则 > 教室状态（有房间号或明确状态问法）> 楼栋/教室清单（排除“空教室/空座”等寻座句）。
     */
    private AgentIntent detectInfoIntent(String text, String roomNo) {
        if (OPEN_RULE_KEYWORD.matcher(text).find()) {
            return AgentIntent.OPEN_RULE;
        }
        if (ROOM_STATUS_CUE.matcher(text).find()) {
            return AgentIntent.ROOM_STATUS;
        }
        if (roomNo != null && ROOM_STATUS_WITH_ROOM_NO.matcher(text).find()) {
            return AgentIntent.ROOM_STATUS;
        }
        if (!containsSeatSearchWord(text) && ROOM_INFO_KEYWORD.matcher(text).find()) {
            return AgentIntent.ROOM_INFO;
        }
        return AgentIntent.SEARCH;
    }

    private static boolean containsSeatSearchWord(String text) {
        return text.contains("空教室") || text.contains("空座") || text.contains("空位")
                || text.contains("有空") || text.contains("空一点") || text.contains("人少");
    }

    private String parseRoomNo(String text) {
        Matcher id = ROOM_ID.matcher(text);
        if (id.find()) {
            return id.group(1).toUpperCase(java.util.Locale.ROOT);
        }
        Matcher matcher = ROOM_NO.matcher(text);
        if (matcher.find()) {
            return matcher.group(1);
        }
        return null;
    }

    private LocalDate parseDate(String text, LocalDate today,
                                Set<SlotName> ambiguous, Set<SlotName> invalid) {
        Set<LocalDate> dates = new LinkedHashSet<>();
        if (text.contains("今天") || text.contains("今日")) {
            dates.add(today);
        }
        if (text.contains("明天") || text.contains("明日")) {
            dates.add(today.plusDays(1));
        }
        if (text.contains("后天")) {
            dates.add(today.plusDays(2));
        }
        Matcher iso = ISO_DATE.matcher(text);
        while (iso.find()) {
            try {
                dates.add(LocalDate.of(Integer.parseInt(iso.group(1)),
                        Integer.parseInt(iso.group(2)), Integer.parseInt(iso.group(3))));
            } catch (DateTimeException ex) {
                invalid.add(SlotName.DATE);
            }
        }
        Matcher cn = CN_DATE.matcher(text);
        while (cn.find()) {
            try {
                dates.add(LocalDate.of(today.getYear(),
                        Integer.parseInt(cn.group(1)), Integer.parseInt(cn.group(2))));
            } catch (DateTimeException ex) {
                invalid.add(SlotName.DATE);
            }
        }
        if (dates.size() > 1) {
            ambiguous.add(SlotName.DATE);
            return null;
        }
        if (dates.size() == 1) {
            return dates.iterator().next();
        }
        if (WEEKDAY.matcher(text).find()) {
            // 未指明是哪一周的“周三”不唯一 → 澄清 DATE，不自行假定。
            ambiguous.add(SlotName.DATE);
        }
        return null;
    }

    private String parseSlot(String text, Set<SlotName> ambiguous, Set<SlotName> invalid) {
        Set<String> slots = new LinkedHashSet<>();
        Matcher token = SLOT_TOKEN.matcher(text);
        while (token.find()) {
            addSlot(slots, token.group(1), invalid);
        }
        Matcher cn = SLOT_CN.matcher(text);
        while (cn.find()) {
            addSlot(slots, cn.group(1), invalid);
        }
        Matcher range = SLOT_RANGE.matcher(text);
        while (range.find()) {
            // “第3-4节/3-4节”就是一个双节段，映射到该双节段的起始内部时段 S3；
            // 只有跨越两个双节段（如 4-5 节）或非相邻范围才视为无法唯一映射，走歧义澄清。
            int start;
            int end;
            try {
                start = Integer.parseInt(range.group(1));
                end = Integer.parseInt(range.group(2));
            } catch (NumberFormatException ex) {
                invalid.add(SlotName.SLOT);
                continue;
            }
            if (start >= 1 && end <= 12 && end == start + 1 && start % 2 == 1) {
                addSlot(slots, range.group(1), invalid);
            } else {
                addSlot(slots, range.group(1), invalid);
                addSlot(slots, range.group(2), invalid);
            }
        }
        if (slots.size() > 1) {
            ambiguous.add(SlotName.SLOT);
            return null;
        }
        if (slots.size() == 1) {
            return slots.iterator().next();
        }
        if (SLOT_VAGUE.matcher(text).find()) {
            // 上午/下午/晚上无法唯一映射到单节时段 → 澄清 SLOT。
            ambiguous.add(SlotName.SLOT);
        }
        return null;
    }

    private void addSlot(Set<String> slots, String digits, Set<SlotName> invalid) {
        int n;
        try {
            n = Integer.parseInt(digits);
        } catch (NumberFormatException ex) {
            invalid.add(SlotName.SLOT);
            return;
        }
        if (n < 1 || n > 12) {
            invalid.add(SlotName.SLOT);
        } else {
            slots.add("S" + n);
        }
    }

    private String parseBuilding(String destinationText, List<BuildingBrief> buildings,
                                 Set<SlotName> ambiguous, Set<SlotName> invalid) {
        Set<String> matched = new LinkedHashSet<>();
        if (buildings != null) {
            for (BuildingBrief b : buildings) {
                if (b == null || b.buildingId() == null || b.buildingId().isBlank()
                        || !BuildingAliasResolver.isTeaching(b)) {
                    continue;
                }
                if (BuildingAliasResolver.matchesText(destinationText, b)) {
                    matched.add(b.buildingId());
                }
            }
        }
        if (matched.size() > 1) {
            ambiguous.add(SlotName.BUILDING);
            return null;
        }
        if (matched.size() == 1) {
            return matched.iterator().next();
        }
        String withoutSlots = SLOT_TOKEN.matcher(destinationText).replaceAll(" ");
        if (UNKNOWN_BUILDING.matcher(withoutSlots).find()) {
            invalid.add(SlotName.BUILDING);
        }
        return null;
    }

    /**
     * 去除“从X(出发) / 我在X / X出发”等起点短语，只保留可能描述目的地的文本。
     */
    private String stripStartPhrases(String text, List<BuildingBrief> buildings) {
        if (text == null || text.isEmpty() || buildings == null) {
            return text == null ? "" : text;
        }
        String remaining = text;
        for (BuildingBrief b : buildings) {
            if (b == null || b.buildingId() == null || b.buildingId().isBlank()) {
                continue;
            }
            for (String token : BuildingAliasResolver.tokens(b)) {
                String quoted = Pattern.quote(token);
                remaining = Pattern.compile(
                        "(?:从|起点(?:是|为)?|出发地(?:是|为)?|我在|现在在|位于)\\s*['\"]?\\s*"
                                + quoted + "(?:\\s*(?:出发|过去|走|前往))?", Pattern.CASE_INSENSITIVE)
                        .matcher(remaining).replaceAll(" ");
                remaining = Pattern.compile(quoted + "\\s*(?:出发|过去|走|前往)", Pattern.CASE_INSENSITIVE)
                        .matcher(remaining).replaceAll(" ");
            }
        }
        return remaining;
    }

    private Integer parseMinFree(String text, Set<SlotName> ambiguous, Set<SlotName> invalid) {
        Set<Integer> values = new LinkedHashSet<>();
        collectCounts(MIN_FREE_AT_LEAST.matcher(text), values, invalid);
        collectCounts(MIN_FREE_COUNT.matcher(text), values, invalid);
        Matcher ge = MIN_FREE_GE.matcher(text);
        while (ge.find()) {
            values.add(Integer.parseInt(ge.group(1)));
        }
        if (values.size() > 1) {
            ambiguous.add(SlotName.MIN_FREE);
            return null;
        }
        if (values.size() == 1) {
            int v = values.iterator().next();
            if (v < 0 || v > 200) {
                invalid.add(SlotName.MIN_FREE);
                return null;
            }
            return v;
        }
        if (MIN_FREE_UNSURE.matcher(text).find()) {
            ambiguous.add(SlotName.MIN_FREE);
            return null;
        }
        if (MIN_FREE_VAGUE.matcher(text).find()) {
            // “有座就行”等模糊量词按“至少 1 个可推荐空座”解释（TASK-71302945 §3.1）。
            return 1;
        }
        return null;
    }

    private void collectCounts(Matcher m, Set<Integer> values, Set<SlotName> invalid) {
        while (m.find()) {
            Integer v = toInt(m.group(1));
            if (v == null) {
                invalid.add(SlotName.MIN_FREE);
            } else {
                values.add(v);
            }
        }
    }

    private Integer toInt(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return Integer.parseInt(raw);
        } catch (NumberFormatException ex) {
            return switch (raw) {
                case "一" -> 1;
                case "二", "两" -> 2;
                case "三" -> 3;
                case "四" -> 4;
                case "五" -> 5;
                case "六" -> 6;
                case "七" -> 7;
                case "八" -> 8;
                case "九" -> 9;
                case "十" -> 10;
                default -> null;
            };
        }
    }

    private String parseStartPlace(String text, List<BuildingBrief> buildings, Set<SlotName> ambiguous) {
        Set<String> starts = new LinkedHashSet<>();
        for (BuildingBrief b : buildings) {
            if (b == null || b.buildingId() == null || b.buildingId().isBlank()) {
                continue;
            }
            boolean matchedByCue = false;
            for (String token : BuildingAliasResolver.tokens(b)) {
                Pattern fromPattern = Pattern.compile(
                        "(?:从|起点(?:是|为)?|出发地(?:是|为)?|我在|现在在|位于)\\s*['\"]?\\s*"
                                + Pattern.quote(token), Pattern.CASE_INSENSITIVE);
                Pattern leavePattern = Pattern.compile(
                        Pattern.quote(token) + "\\s*(?:出发|过去|走|前往)", Pattern.CASE_INSENSITIVE);
                if (fromPattern.matcher(text).find() || leavePattern.matcher(text).find()) {
                    matchedByCue = true;
                    break;
                }
            }
            // 宿舍只做“某苑”级统称：学生写“梅一/梅二/梅苑/在梅附近”都按梅苑学生公寓起点，
            // 不拆成独立楼栋；泛称“宿舍”不在 tokens 中，仍需澄清。
            if (matchedByCue || (BuildingAliasResolver.isDorm(b) && BuildingAliasResolver.matchesText(text, b))) {
                starts.add(b.buildingId());
            }
        }
        if (starts.size() > 1) {
            ambiguous.add(SlotName.START_PLACE);
            return null;
        }
        return starts.isEmpty() ? null : starts.iterator().next();
    }

    private OffsetDateTime parseArriveAt(String text, LocalDate date, AgentParseContext context,
                                         Set<SlotName> ambiguous, Set<SlotName> invalid) {
        OffsetDateTime relative = parseRelativeArriveAt(text, context, ambiguous, invalid);
        if (relative != null || ambiguous.contains(SlotName.ARRIVE_AT) || invalid.contains(SlotName.ARRIVE_AT)) {
            return relative;
        }
        // 明确出现的时刻（如“明天10点”“下午3点”）本身就是到达时间，不要求再带“到/去”等路线动词；
        // 未出现任何时刻时返回 null，由上游按当前时刻查询。
        Matcher m = TIME_PATTERN.matcher(text);
        Set<LocalTime> times = new LinkedHashSet<>();
        while (m.find()) {
            LocalTime time = toLocalTime(m, text);
            if (time == null) {
                invalid.add(SlotName.ARRIVE_AT);
            } else {
                times.add(time);
            }
        }
        if (times.size() > 1) {
            ambiguous.add(SlotName.ARRIVE_AT);
            return null;
        }
        if (times.size() == 1) {
            LocalDate targetDate = date != null ? date : context.today();
            OffsetDateTime value = targetDate.atTime(times.iterator().next())
                    .atZone(BEIJING).toOffsetDateTime();
            if (value.toInstant().isBefore(context.now().toInstant())) {
                if (date != null) {
                    invalid.add(SlotName.ARRIVE_AT);
                }
                // 无日期裸时刻（如澄清阶段只回复“10:00”）可能需结合会话已确认日期，交由上游处理。
                return null;
            }
            return value;
        }
        if (ARRIVE_VAGUE.matcher(text).find()) {
            ambiguous.add(SlotName.ARRIVE_AT);
        }
        return null;
    }

    /**
     * 解析“30分钟后/半小时后/一个半小时后/过20分钟”等相对到达时长。
     * 未提具体到达时刻的“现在”仍返回 null，由上游按当前时刻查询。
     */
    private OffsetDateTime parseRelativeArriveAt(String text, AgentParseContext context,
                                                  Set<SlotName> ambiguous, Set<SlotName> invalid) {
        Set<Integer> durations = new LinkedHashSet<>();
        boolean matched = collectRelativeDurations(RELATIVE_AFTER.matcher(text), durations, invalid);
        matched |= collectRelativeDurations(RELATIVE_IN.matcher(text), durations, invalid);
        if (!matched) {
            return null;
        }
        if (durations.size() > 1) {
            ambiguous.add(SlotName.ARRIVE_AT);
            return null;
        }
        if (durations.size() != 1 || invalid.contains(SlotName.ARRIVE_AT)) {
            return null;
        }
        return context.now().plusMinutes(durations.iterator().next());
    }

    private boolean collectRelativeDurations(Matcher m, Set<Integer> durations, Set<SlotName> invalid) {
        boolean matched = false;
        while (m.find()) {
            matched = true;
            Integer minutes = relativeMinutes(m);
            if (minutes == null || minutes <= 0 || minutes > 7 * 24 * 60) {
                invalid.add(SlotName.ARRIVE_AT);
            } else {
                durations.add(minutes);
            }
        }
        return matched;
    }

    private Integer relativeMinutes(Matcher m) {
        if (m.group(3) != null) {
            return 30;
        }
        if (m.group(4) != null) {
            return parseRelativeNumber(m.group(4));
        }
        Integer hours = parseRelativeNumber(m.group(1));
        if (hours == null) {
            return null;
        }
        return hours * 60 + (m.group(2) != null ? 30 : 0);
    }

    private Integer parseRelativeNumber(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return Integer.parseInt(raw);
        } catch (NumberFormatException ex) {
            // 支持“十/二十/三十”等日常中文计数
        }
        int ten = raw.indexOf('十');
        if (ten >= 0) {
            String left = raw.substring(0, ten);
            String right = raw.substring(ten + 1);
            int tens = left.isEmpty() ? 1 : singleDigit(left);
            int ones = right.isEmpty() ? 0 : singleDigit(right);
            if (tens < 0 || ones < 0) {
                return null;
            }
            return tens * 10 + ones;
        }
        return singleDigit(raw);
    }

    private int singleDigit(String raw) {
        if (raw == null || raw.length() != 1) {
            return -1;
        }
        return switch (raw.charAt(0)) {
            case '零' -> 0;
            case '一' -> 1;
            case '二', '两' -> 2;
            case '三' -> 3;
            case '四' -> 4;
            case '五' -> 5;
            case '六' -> 6;
            case '七' -> 7;
            case '八' -> 8;
            case '九' -> 9;
            default -> -1;
        };
    }

    private LocalTime toLocalTime(Matcher m, String text) {
        try {
            int hour;
            int minute;
            if (m.group(1) != null) {
                hour = Integer.parseInt(m.group(1));
                minute = Integer.parseInt(m.group(2));
            } else {
                hour = Integer.parseInt(m.group(3));
                String tail = m.group(4);
                if (tail == null || tail.isBlank()) {
                    minute = 0;
                } else if ("半".equals(tail)) {
                    minute = 30;
                } else {
                    minute = Integer.parseInt(tail);
                }
            }
            hour = applyDayPeriod(text, m.start(), hour);
            if (hour < 0 || hour > 23 || minute < 0 || minute > 59) {
                return null;
            }
            return LocalTime.of(hour, minute);
        } catch (NumberFormatException | DateTimeException ex) {
            return null;
        }
    }

    /**
     * 处理“下午3点/晚上7点半/傍晚6点”等 12 小时制时段词：小时 1~11 时加 12。
     */
    private int applyDayPeriod(String text, int matchStart, int hour) {
        if (hour < 1 || hour > 11) {
            return hour;
        }
        int from = Math.max(0, matchStart - 3);
        String prefix = text.substring(from, matchStart);
        if (prefix.contains("下午") || prefix.contains("晚上") || prefix.contains("傍晚")
                || prefix.contains("夜里") || prefix.contains("晚间")) {
            return hour + 12;
        }
        return hour;
    }

    private Integer parseWalkLimit(String text, Set<SlotName> ambiguous, Set<SlotName> invalid) {
        Set<Integer> values = new LinkedHashSet<>();
        Matcher m1 = WALK_WITH_WORD.matcher(text);
        while (m1.find()) {
            values.add(Integer.parseInt(m1.group(1)));
        }
        Matcher m2 = WALK_WITHIN.matcher(text);
        while (m2.find()) {
            values.add(Integer.parseInt(m2.group(1)));
        }
        if (values.size() > 1) {
            ambiguous.add(SlotName.WALK_LIMIT);
            return null;
        }
        if (values.size() == 1) {
            int v = values.iterator().next();
            if (v < 1 || v > 30) {
                invalid.add(SlotName.WALK_LIMIT);
                return null;
            }
            return v;
        }
        return null;
    }
}
