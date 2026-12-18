package cn.edu.cumt.seatmap.infrastructure;

import cn.edu.cumt.seatmap.application.DetailSnapshotReader.Pages;
import cn.edu.cumt.seatmap.application.FeedbackContextService.PageBinding;
import cn.edu.cumt.seatmap.application.PageSnapshot;
import cn.edu.cumt.seatmap.application.SeatMapQuery.Caller;
import cn.edu.cumt.seatmap.application.SeatStreamService;
import cn.edu.cumt.seatmap.domain.RoomEligibility;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.springframework.dao.DataRetrievalFailureException;
import org.springframework.data.redis.core.RedisOperations;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Duration;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Map;
import java.util.Optional;

/** 整页一次 SET NX PX，避免部分映射或无过期时间的键。Redis 不作为授权来源。 */
public final class RedisPageMappings implements Pages, cn.edu.cumt.seatmap.application.FeedbackContextService.Pages, SeatStreamService.Pages {
    private static final String PREFIX = "seatmap:page:";
    private static final ObjectMapper JSON = JsonMapper.builder()
            .addModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .build();

    private record Scope(String operator, String session, String roomId, String date, String slot,
                         String notice, String rule, long version) {
        static Scope of(Caller caller, RoomEligibility e, long version) {
            return new Scope(caller.operatorRef(), caller.sessionRef(), e.roomId(), e.date().toString(),
                    e.slot(), e.noticeVersion(), e.ruleVersion(), version);
        }
    }

    private record Page(Scope scope, Map<String, String> positions, PageSnapshot snapshot) {}

    private final ValueOperations<String, String> values;
    private final Duration ttl;

    public RedisPageMappings(RedisOperations<String, String> redis, Duration ttl) {
        if (ttl.toMillis() <= 0) {
            throw new IllegalArgumentException("页面有效期必须大于零");
        }
        this.values = redis.opsForValue();
        this.ttl = ttl;
    }

    @Override
    public boolean save(String pageId, Caller caller, RoomEligibility slot, long version,
                        Map<String, String> positions, PageSnapshot snapshot, Duration remaining) {
        if (snapshot == null) {
            throw new IllegalArgumentException("页面快照不能为空");
        }
        Duration expiry = ttl.compareTo(remaining) < 0 ? ttl : remaining;
        try {
            String value = JSON.writeValueAsString(new Page(Scope.of(caller, slot, version), positions, snapshot));
            return Boolean.TRUE.equals(values.setIfAbsent(PREFIX + pageId, value, expiry));
        } catch (JsonProcessingException failure) {
            throw new DataRetrievalFailureException("页面映射编码失败");
        }
    }

    /** D-API-05 只解析本人当前会话整页映射，并返回供资格与布局复核的绑定信息。 */
    @Override
    public Optional<PageBinding> bind(Caller caller, String roomId, String pageId, String seatKey,
                                      long layoutVersion) {
        if (caller == null || !caller.roomAllowed() || !"STUDENT".equals(caller.role())
                || caller.operatorRef() == null || caller.operatorRef().isBlank()
                || caller.sessionRef() == null || caller.sessionRef().isBlank()
                || pageId == null || pageId.isBlank() || seatKey == null || seatKey.isBlank()) {
            return Optional.empty();
        }
        String value = values.get(PREFIX + pageId);
        if (value == null) {
            return Optional.empty();
        }
        Page page;
        try {
            page = JSON.readValue(value, Page.class);
        } catch (JsonProcessingException invalid) {
            return Optional.empty();
        }
        if (page == null || page.scope() == null || page.positions() == null) {
            return Optional.empty();
        }
        Scope scope = page.scope();
        if (!caller.operatorRef().equals(scope.operator())
                || !caller.sessionRef().equals(scope.session())
                || !roomId.equals(scope.roomId())
                || scope.version() != layoutVersion) {
            return Optional.empty();
        }
        String posId = page.positions().get(seatKey);
        if (posId == null || scope.date() == null || scope.slot() == null
                || scope.notice() == null || scope.rule() == null) {
            return Optional.empty();
        }
        try {
            return Optional.of(new PageBinding(LocalDate.parse(scope.date()), scope.slot(), scope.notice(),
                    scope.rule(), scope.version(), posId));
        } catch (DateTimeParseException | IllegalArgumentException invalid) {
            return Optional.empty();
        }
    }

    /** 调用方先复核学生身份、A 资格和 D 当前版本。禁止使用请求中自报的版本作现行版本。 */
    public Optional<String> resolve(Caller caller, RoomEligibility eligible, long currentVersion,
                                    String pageId, String seatKey) {
        if (!caller.roomAllowed() || !"STUDENT".equals(caller.role())) {
            return Optional.empty();
        }
        String value = values.get(PREFIX + pageId);
        if (value == null) {
            return Optional.empty();
        }
        try {
            Page page = JSON.readValue(value, Page.class);
            if (page != null && Scope.of(caller, eligible, currentVersion).equals(page.scope())
                    && page.positions() != null) {
                return Optional.ofNullable(page.positions().get(seatKey));
            }
        } catch (JsonProcessingException invalid) {
            // 不允许将内部位置、原始映射或解析异常带出 Redis 适配层。
        }
        return Optional.empty();
    }

    /** IF-D-02 订阅前复核页面映射归属与内容完整性；不把内部位置标识返回给学生。 */
    @Override
    public SeatStreamService.Lookup findStream(Caller caller, String roomId, String pageId) {
        if (caller == null || caller.operatorRef() == null || caller.sessionRef() == null
                || roomId == null || roomId.isBlank() || pageId == null || pageId.isBlank()) {
            return new SeatStreamService.Missing();
        }
        String value = values.get(PREFIX + pageId);
        if (value == null) {
            return new SeatStreamService.Missing();
        }
        try {
            Page page = JSON.readValue(value, Page.class);
            if (page == null || page.scope() == null || page.positions() == null
                    || page.snapshot() == null) {
                return new SeatStreamService.Missing();
            }
            Scope scope = page.scope();
            if (scope.operator() == null || scope.session() == null || scope.roomId() == null
                    || scope.date() == null || scope.slot() == null
                    || scope.notice() == null || scope.rule() == null) {
                return new SeatStreamService.Missing();
            }
            if (!caller.operatorRef().equals(scope.operator())
                    || !caller.sessionRef().equals(scope.session())
                    || !roomId.equals(scope.roomId())) {
                return new SeatStreamService.Foreign();
            }
            return new SeatStreamService.Found(new SeatStreamService.StreamPage(LocalDate.parse(scope.date()),
                    scope.slot(), scope.notice(), scope.rule(), scope.version(),
                    page.positions(), page.snapshot()));
        } catch (JsonProcessingException | DateTimeParseException | IllegalArgumentException invalid) {
            // 损坏或不完整的旧映射不能用于订阅；不向调用方泄露内部位置或解析细节。
            return new SeatStreamService.Missing();
        }
    }
}
