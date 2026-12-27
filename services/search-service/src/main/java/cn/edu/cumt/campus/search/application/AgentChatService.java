package cn.edu.cumt.campus.search.application;

import cn.edu.cumt.campus.search.domain.exception.BizException;
import cn.edu.cumt.campus.search.domain.exception.ErrorCode;
import cn.edu.cumt.campus.search.domain.exception.IntentParserUnavailableException;
import cn.edu.cumt.campus.search.domain.exception.UpstreamUnavailableException;
import cn.edu.cumt.campus.search.domain.model.BuildingBrief;
import cn.edu.cumt.campus.search.domain.model.CalendarDay;
import cn.edu.cumt.campus.search.domain.model.CandidateQuery;
import cn.edu.cumt.campus.search.domain.model.NearbyBuilding;
import cn.edu.cumt.campus.search.domain.model.NearbyQuery;
import cn.edu.cumt.campus.search.domain.model.NearbyResult;
import cn.edu.cumt.campus.search.domain.model.NearbyRoomItem;
import cn.edu.cumt.campus.search.domain.model.OpeningSlotMapping;
import cn.edu.cumt.campus.search.domain.model.RoomCandidate;
import cn.edu.cumt.campus.search.domain.model.RoomListResult;
import cn.edu.cumt.campus.search.domain.model.SortOption;
import cn.edu.cumt.campus.search.domain.model.StaleState;
import cn.edu.cumt.campus.search.domain.model.TravelMode;
import cn.edu.cumt.campus.search.domain.model.agent.AgentAuditRecord;
import cn.edu.cumt.campus.search.domain.model.agent.AgentCandidatesPayload;
import cn.edu.cumt.campus.search.domain.model.agent.AgentClarifyPayload;
import cn.edu.cumt.campus.search.domain.model.agent.AgentDeltaPayload;
import cn.edu.cumt.campus.search.domain.model.agent.AgentDonePayload;
import cn.edu.cumt.campus.search.domain.model.agent.AgentEventName;
import cn.edu.cumt.campus.search.domain.model.agent.AgentFallbackPayload;
import cn.edu.cumt.campus.search.domain.model.agent.AgentKeep;
import cn.edu.cumt.campus.search.domain.model.agent.AgentParseContext;
import cn.edu.cumt.campus.search.domain.model.agent.AgentRejectedPayload;
import cn.edu.cumt.campus.search.domain.model.agent.AgentSessionPayload;
import cn.edu.cumt.campus.search.domain.model.agent.AgentSlots;
import cn.edu.cumt.campus.search.domain.model.agent.AgentStreamEvent;
import cn.edu.cumt.campus.search.domain.model.agent.AgentTidePayload;
import cn.edu.cumt.campus.search.domain.model.agent.FallbackReason;
import cn.edu.cumt.campus.search.domain.model.agent.ParsedIntent;
import cn.edu.cumt.campus.search.domain.model.agent.SlotName;
import cn.edu.cumt.campus.search.domain.policy.AgentSafetyPolicy;
import cn.edu.cumt.campus.search.domain.policy.SlotPolicy;
import cn.edu.cumt.campus.search.domain.port.AgentAuditPort;
import cn.edu.cumt.campus.search.domain.port.IntentParserPort;
import cn.edu.cumt.campus.search.domain.port.ProjectionCache;
import cn.edu.cumt.campus.search.domain.port.ProjectionCacheFactory;
import cn.edu.cumt.campus.search.domain.port.ResourceQueryPort;
import cn.edu.cumt.campus.search.infrastructure.config.SearchProperties;
import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * IF-C-02 流式自然语言寻座（FR-C-008 / FR-C-009 / FR-C-016）：
 * 服务端内部完成 写意图/提示注入预筛 → 槽位解析（3 秒硬超时、同句 10 分钟缓存）→ 槽位校验 →
 * 缺失/歧义澄清（一次一问、最多 2 轮）→ 白名单只读工具（IF-C-01 候选查询）→ 确定性解释与 candidates 事件；
 * 模型/解析器只解析槽位与渲染解释，不生成、不修改任何数值。
 */
@Service
public class AgentChatService {

    private static final ZoneId BEIJING = ZoneId.of("Asia/Shanghai");
    private static final String ALLOWED_ACTION_SEARCH = "SEARCH";
    private static final String ACTION_AGENT_REJECTED = "AGENT_REJECTED";
    private static final String ACTION_AGENT_SEARCH = "AGENT_SEARCH";
    private static final String ACTION_AGENT_FALLBACK = "AGENT_FALLBACK";
    private static final int GLOBAL_QPS_WINDOW_MS = 1000;
    /** 等待 ARRIVE_AT 的澄清回复：可带 今天/明天/后天 + 时段词 + 时分，整句仅为时刻。 */
    private static final Pattern BARE_TIME_REPLY = Pattern.compile(
            "^(?:(今天|今日|明天|明日|后天)\\s*)?(上午|早上|早晨|中午|下午|傍晚|晚上|夜里|晚间)?\\s*"
                    + "(\\d{1,2})\\s*(?:[:：]|点|时)\\s*(?:(\\d{1,2})\\s*分?|(半)分?)?"
                    + "\\s*(?:到|到达|左右|整|吧)?$");

    private final IntentParserPort intentParser;
    private final ResourceQueryPort resourceQueryPort;
    private final AgentReadOnlyToolRegistry readOnlyTools;
    private final SearchProperties properties;
    private final AgentAuditPort auditPort;
    private final ProjectionCache<String, ParsedIntent> parseCache;
    private final ProjectionCache<String, SessionState> sessionCache;
    private final ProjectionCache<String, IdempotentResult> idempotencyCache;
    private final ExecutorService parserExecutor = Executors.newVirtualThreadPerTaskExecutor();
    private final ParseCircuitBreaker parseCircuitBreaker;
    private final ConcurrentHashMap<String, Object> idempotencyLocks = new ConcurrentHashMap<>();
    /** 会话级引用计数锁：同一会话的所有读改写始终使用同一锁对象串行执行，最后一个持有/等待者退出后才移除。 */
    private final ConcurrentHashMap<String, SessionLock> sessionLocks = new ConcurrentHashMap<>();
    private final Deque<Long> globalQpsWindow = new ArrayDeque<>();

    private static final class SessionLock {
        private final Object mutex = new Object();
        private int references;
    }

    private SessionLock acquireSessionLock(String sessionKey) {
        return sessionLocks.compute(sessionKey, (key, existing) -> {
            SessionLock lock = existing == null ? new SessionLock() : existing;
            lock.references++;
            return lock;
        });
    }

    private void releaseSessionLock(String sessionKey, SessionLock lock) {
        sessionLocks.computeIfPresent(sessionKey, (key, existing) -> {
            if (existing != lock) {
                return existing;
            }
            existing.references--;
            return existing.references <= 0 ? null : existing;
        });
    }

    public AgentChatService(IntentParserPort intentParser,
                            ResourceQueryPort resourceQueryPort,
                            CandidateQueryService candidateQueryService,
                            NearbySearchService nearbySearchService,
                            SearchProperties properties,
                            AgentAuditPort auditPort,
                            ProjectionCacheFactory cacheFactory) {
        this.intentParser = intentParser;
        this.resourceQueryPort = resourceQueryPort;
        this.readOnlyTools = new AgentReadOnlyToolRegistry(candidateQueryService, nearbySearchService);
        this.properties = properties;
        this.auditPort = auditPort;
        int maxEntries = Math.max(16, properties.getCache().getMaxEntries());
        SearchProperties.Agent agent = properties.getAgent();
        this.parseCache = cacheFactory.create(secondsToMillis(agent.getParseCacheTtlSeconds()), maxEntries);
        this.sessionCache = cacheFactory.create(secondsToMillis(agent.getSessionTtlSeconds()), maxEntries);
        this.idempotencyCache = cacheFactory.create(secondsToMillis(agent.getIdempotencyTtlSeconds()), maxEntries);
        this.parseCircuitBreaker = new ParseCircuitBreaker(
                agent.getParseCircuitFailureThreshold(), agent.getParseCircuitOpenMs());
    }

    @PreDestroy
    public void close() {
        parserExecutor.shutdownNow();
    }

    /**
     * 处理一次 IF-C-02 请求，返回完整有序事件列表（session → ... → done）。
     * 建流前的业务错误（并发限流、幂等摘要冲突）抛 {@link BizException} 由统一异常处理器输出 JSON。
     */
    public List<AgentStreamEvent> chat(AgentChatCommand command, String operatorId, String traceId) {
        if (!tryAcquireGlobalQps()) {
            throw new BizException(ErrorCode.TOO_MANY_REQUESTS, "请求过于频繁，请稍后重试");
        }
        String idemKey = operatorId + "|" + command.idempotencyKey();
        String digest = digest(command.message() + "\u0000"
                + (command.anonymousSessionId() == null ? "" : command.anonymousSessionId()));
        // 幂等串行化：锁对象须在持有监视器期间仍是当前映射值，且仅在持有监视器时移除；
        // 若首个 doChat 抛异常，等待旧锁的线程重新获取新锁并重试，避免与新锁持有者并发执行 doChat。
        while (true) {
            Object lock = idempotencyLocks.computeIfAbsent(idemKey, k -> new Object());
            synchronized (lock) {
                if (idempotencyLocks.get(idemKey) != lock) {
                    continue;
                }
                try {
                    Optional<IdempotentResult> existing = idempotencyCache.get(idemKey);
                    if (existing.isPresent()) {
                        if (!existing.get().digest().equals(digest)) {
                            throw new BizException(ErrorCode.CONFLICT, "幂等键已用于不同请求内容");
                        }
                        return existing.get().events();
                    }
                    List<AgentStreamEvent> events = doChat(command, operatorId, traceId);
                    idempotencyCache.put(idemKey, new IdempotentResult(digest, List.copyOf(events)));
                    return events;
                } finally {
                    idempotencyLocks.remove(idemKey, lock);
                }
            }
        }
    }

    private List<AgentStreamEvent> doChat(AgentChatCommand command, String operatorId, String traceId) {
        String sessionId = command.anonymousSessionId() != null && !command.anonymousSessionId().isBlank()
                ? command.anonymousSessionId() : UUID.randomUUID().toString();
        List<AgentStreamEvent> events = new ArrayList<>();
        events.add(new AgentStreamEvent(AgentEventName.SESSION,
                new AgentSessionPayload(sessionId, traceId)));

        if (AgentSafetyPolicy.isWriteOrInjection(command.message())) {
            sessionCache.remove(operatorId + "|" + sessionId);
            audit(traceId, sessionId, ALLOWED_ACTION_SEARCH, "WARN", ACTION_AGENT_REJECTED, "WRITE_OR_INJECTION");
            events.add(new AgentStreamEvent(AgentEventName.REJECTED,
                    new AgentRejectedPayload(ErrorCode.FORBIDDEN.getCode(),
                            "仅支持只读寻座查询，不支持修改数据或执行其他指令")));
            events.add(done(sessionId, traceId));
            return events;
        }

        String sessionKey = operatorId + "|" + sessionId;
        SessionLock sessionLock = acquireSessionLock(sessionKey);
        try {
            synchronized (sessionLock.mutex) {
                SessionState state = sessionCache.get(sessionKey).orElse(SessionState.empty());
                AgentSlots slots = state.slots().copy();
                int round = state.clarifyRound();
                boolean tide = state.tide();
                TravelMode travelMode = state.travelMode();

                List<BuildingBrief> buildings;
                try {
                    buildings = resourceQueryPort.listBuildings(traceId);
                    if (buildings == null) {
                        buildings = List.of();
                    }
                } catch (UpstreamUnavailableException ex) {
                    return fail(events, sessionCache, sessionKey, sessionId, traceId,
                            FallbackReason.LLM_UNAVAILABLE, "暂时无法获取楼栋信息，已切换到普通筛选。", keep(slots));
                }

                LocalDate today = LocalDate.now(BEIJING);
                OffsetDateTime now = OffsetDateTime.now(BEIJING);
                // 本句解析前会话正在等待的槽位：仅 ARRIVE_AT 需要按“已确认日期 + 裸时分回复”兜底组合。
                SlotName awaitingBeforeParse = firstMissing(slots, tide, today);
                AgentParseContext context = new AgentParseContext(today, now, buildings);
                ParsedIntent parsed;
                Optional<ParsedIntent> cachedParse = parseCache.get(parseCacheKey(operatorId, today, command.message()));
                if (cachedParse.isPresent()) {
                    parsed = cachedParse.get();
                } else {
                    try {
                        parsed = parseWithTimeout(command.message(), context);
                        parseCache.put(parseCacheKey(operatorId, today, command.message()), parsed);
                    } catch (ParseTimeoutException ex) {
                        return fail(events, sessionCache, sessionKey, sessionId, traceId,
                                FallbackReason.LLM_TIMEOUT, "暂时没能理解你的话，已切换到普通筛选。", keep(slots));
                    } catch (IntentParserUnavailableException ex) {
                        return fail(events, sessionCache, sessionKey, sessionId, traceId,
                                FallbackReason.LLM_UNAVAILABLE, "智能寻座暂时不可用，已切换到普通筛选。", keep(slots));
                    } catch (RuntimeException ex) {
                        return fail(events, sessionCache, sessionKey, sessionId, traceId,
                                FallbackReason.PARSE_FAILED, "未能准确理解查询条件，已切换到普通筛选，请核对条件后重试。",
                                keep(slots));
                    }
                }

                applyParsed(slots, parsed);
                tide = tide || parsed.tide();
                TravelMode explicitMode = explicitTravelMode(command.message());
                if (explicitMode != null) {
                    travelMode = explicitMode;
                } else if (travelMode == null && slots.value(SlotName.WALK_LIMIT, Integer.class) != null) {
                    travelMode = TravelMode.WALK;
                }
                if (awaitingBeforeParse == SlotName.ARRIVE_AT && !slots.has(SlotName.ARRIVE_AT)) {
                    OffsetDateTime bareArrival = parseBareArrivalReply(command.message(),
                            slots.value(SlotName.DATE, LocalDate.class), today, now);
                    if (bareArrival != null) {
                        slots.put(SlotName.ARRIVE_AT, bareArrival);
                    }
                }

                if (!parsed.invalidSlots().isEmpty()) {
                    sessionCache.put(sessionKey, new SessionState(slots, round, tide, travelMode));
                    return fail(events, sessionCache, sessionKey, sessionId, traceId,
                            FallbackReason.PARSE_FAILED, "未能准确理解查询条件，已切换到普通筛选，请核对条件后重试。",
                            keep(slots));
                }

                String validationError = validateAgainstUpstream(slots, buildings, now, traceId);
                if (validationError == ValidationError.DATE_OUT_OF_OPEN_WEEK) {
                    sessionCache.put(sessionKey, new SessionState(slots, round, tide, travelMode));
                    return fail(events, sessionCache, sessionKey, sessionId, traceId,
                            FallbackReason.PARSE_FAILED, "查询日期不在开放周内，已切换到普通筛选，请重新选择日期。",
                            keep(slots));
                }
                if (validationError == ValidationError.BUILDING_UNKNOWN) {
                    sessionCache.put(sessionKey, new SessionState(slots, round, tide, travelMode));
                    return fail(events, sessionCache, sessionKey, sessionId, traceId,
                            FallbackReason.PARSE_FAILED, "未找到该教学楼，已切换到普通筛选，请核对楼栋。",
                            keep(slots));
                }
                if (validationError == ValidationError.ARRIVE_AT_IN_PAST) {
                    sessionCache.put(sessionKey, new SessionState(slots, round, tide, travelMode));
                    return fail(events, sessionCache, sessionKey, sessionId, traceId,
                            FallbackReason.PARSE_FAILED, "期望到达时刻已早于当前时间，已切换到普通筛选。",
                            keep(slots));
                }
                if (validationError == ValidationError.UPSTREAM_UNAVAILABLE) {
                    sessionCache.put(sessionKey, new SessionState(slots, round, tide, travelMode));
                    return fail(events, sessionCache, sessionKey, sessionId, traceId,
                            FallbackReason.LLM_UNAVAILABLE, "暂时无法校验查询条件，已切换到普通筛选。", keep(slots));
                }
                if (!ValidationError.NONE.equals(validationError)) {
                    sessionCache.put(sessionKey, new SessionState(slots, round, tide, travelMode));
                    return fail(events, sessionCache, sessionKey, sessionId, traceId,
                            FallbackReason.PARSE_FAILED, "未能准确理解查询条件，已切换到普通筛选，请核对条件后重试。",
                            keep(slots));
                }

                SlotName missing = firstMissing(slots, tide, today);
                if (missing != null) {
                    int nextRound = round + 1;
                    int maxRounds = Math.max(1, properties.getAgent().getMaxClarifyRounds());
                    if (nextRound > maxRounds) {
                        sessionCache.remove(sessionKey);
                        return fail(events, sessionCache, sessionKey, sessionId, traceId,
                                FallbackReason.CLARIFY_EXCEEDED, "查询条件尚未补齐，已切换到普通筛选，请补充条件后重试。",
                                keep(slots));
                    }
                    events.add(new AgentStreamEvent(AgentEventName.CLARIFY,
                            new AgentClarifyPayload(nextRound, List.of(missing), questionFor(missing))));
                    sessionCache.put(sessionKey, new SessionState(slots, nextRound, tide, travelMode));
                    events.add(done(sessionId, traceId));
                    return events;
                }

                if (tide) {
                    return handleTide(events, slots, travelMode, sessionKey, sessionId, traceId);
                }

                LocalDate date = slots.value(SlotName.DATE, LocalDate.class);
                String slot = slots.stringValue(SlotName.SLOT);
                String building = slots.stringValue(SlotName.BUILDING);
                Integer minFree = slots.value(SlotName.MIN_FREE, Integer.class);
                RoomListResult result;
                try {
                    result = readOnlyTools.roomSearch(new CandidateQuery(
                            date, slot, building, minFree == null ? 0 : minFree,
                            SortOption.FREE_DESC.name(), 1, 20), traceId);
                } catch (BizException ex) {
                    FallbackReason reason = ex.getErrorCode() == ErrorCode.SERVICE_UNAVAILABLE
                            ? FallbackReason.LLM_UNAVAILABLE : FallbackReason.PARSE_FAILED;
                    sessionCache.remove(sessionKey);
                    return fail(events, sessionCache, sessionKey, sessionId, traceId, reason,
                            messageFor(reason), keep(slots));
                } catch (UpstreamUnavailableException ex) {
                    sessionCache.remove(sessionKey);
                    return fail(events, sessionCache, sessionKey, sessionId, traceId,
                            FallbackReason.LLM_UNAVAILABLE, messageFor(FallbackReason.LLM_UNAVAILABLE), keep(slots));
                } catch (RuntimeException ex) {
                    sessionCache.remove(sessionKey);
                    return fail(events, sessionCache, sessionKey, sessionId, traceId,
                            FallbackReason.PARSE_FAILED, messageFor(FallbackReason.PARSE_FAILED), keep(slots));
                }

                List<RoomCandidate> valid = new ArrayList<>();
                for (RoomCandidate candidate : result.items()) {
                    if (candidate.recommendableFree() != null && candidate.stale() == StaleState.FRESH) {
                        valid.add(candidate);
                    }
                }
                if (result.items().isEmpty() || valid.isEmpty()) {
                    sessionCache.remove(sessionKey);
                    return fail(events, sessionCache, sessionKey, sessionId, traceId,
                            FallbackReason.NO_VALID_DATA, messageFor(FallbackReason.NO_VALID_DATA), keep(slots));
                }
                RoomCandidate top = valid.get(0);
                events.add(new AgentStreamEvent(AgentEventName.DELTA, new AgentDeltaPayload(
                        "为你找到 " + top.building() + " " + top.roomNo() + "，现在有 "
                                + top.recommendableFree() + " 个可推荐空座。")));
                events.add(new AgentStreamEvent(AgentEventName.CANDIDATES, new AgentCandidatesPayload(
                        result.items(), result.sortRule(),
                        result.unavailableScopes() == null ? List.of() : result.unavailableScopes(),
                        OffsetDateTime.now(BEIJING))));
                sessionCache.remove(sessionKey);
                audit(traceId, sessionId, ALLOWED_ACTION_SEARCH, "INFO", ACTION_AGENT_SEARCH, "OK");
                events.add(done(sessionId, traceId));
                return events;
            }
        } finally {
            releaseSessionLock(sessionKey, sessionLock);
        }
    }

    private List<AgentStreamEvent> handleTide(List<AgentStreamEvent> events, AgentSlots slots,
                                               TravelMode travelMode, String sessionKey,
                                               String sessionId, String traceId) {
        Integer walkLimit = slots.value(SlotName.WALK_LIMIT, Integer.class);
        NearbyQuery query = new NearbyQuery(
                slots.stringValue(SlotName.START_PLACE),
                slots.value(SlotName.ARRIVE_AT, OffsetDateTime.class),
                travelMode,
                slots.value(SlotName.SAME_BUILDING_ONLY, Boolean.class) != null
                        && slots.value(SlotName.SAME_BUILDING_ONLY, Boolean.class),
                sessionId);
        NearbyResult result;
        try {
            result = readOnlyTools.nearbyTide(query, traceId);
        } catch (BizException ex) {
            FallbackReason reason = ex.getErrorCode() == ErrorCode.SERVICE_UNAVAILABLE
                    ? FallbackReason.LLM_UNAVAILABLE : FallbackReason.PARSE_FAILED;
            sessionCache.remove(sessionKey);
            return fail(events, sessionCache, sessionKey, sessionId, traceId, reason,
                    messageFor(reason), keep(slots));
        } catch (UpstreamUnavailableException ex) {
            sessionCache.remove(sessionKey);
            return fail(events, sessionCache, sessionKey, sessionId, traceId,
                    FallbackReason.LLM_UNAVAILABLE, messageFor(FallbackReason.LLM_UNAVAILABLE), keep(slots));
        } catch (RuntimeException ex) {
            sessionCache.remove(sessionKey);
            return fail(events, sessionCache, sessionKey, sessionId, traceId,
                    FallbackReason.PARSE_FAILED, messageFor(FallbackReason.PARSE_FAILED), keep(slots));
        }

        AgentTidePayload payload = result == null ? null : selectTidePayload(AgentTidePayload.from(result), slots);
        if (payload == null) {
            sessionCache.remove(sessionKey);
            return fail(events, sessionCache, sessionKey, sessionId, traceId,
                    FallbackReason.NO_VALID_DATA, messageFor(FallbackReason.NO_VALID_DATA), keep(slots));
        }
        events.add(new AgentStreamEvent(AgentEventName.DELTA, new AgentDeltaPayload(tideDelta(payload))));
        events.add(new AgentStreamEvent(AgentEventName.TIDE, payload));
        sessionCache.remove(sessionKey);
        audit(traceId, sessionId, ALLOWED_ACTION_SEARCH, "INFO", ACTION_AGENT_SEARCH, "OK");
        events.add(done(sessionId, traceId));
        return events;
    }

    /**
     * 仅识别当前句明确说出的出行方式；未提及返回 null，由会话状态沿用此前已确认的方式。
     */
    private static TravelMode explicitTravelMode(String message) {
        String text = message == null ? "" : message;
        if (containsAny(text, "骑行", "骑车", "单车", "自行车")) {
            return TravelMode.RIDE;
        }
        if (containsAny(text, "步行", "走路")) {
            return TravelMode.WALK;
        }
        return null;
    }

    /**
     * 会话正在等待 ARRIVE_AT 时，接受只回复时分（如“10:00”“10点半”“下午3点”，可带今天/明天/后天）的澄清；
     * 日期取会话已确认的 DATE（缺省为今天）后再交给后续校验，避免因缺“到/去”提示词而反复追问直至超轮次。
     */
    private static OffsetDateTime parseBareArrivalReply(String message, LocalDate confirmedDate,
                                                        LocalDate today, OffsetDateTime now) {
        String text = message == null ? "" : message.trim();
        Matcher m = BARE_TIME_REPLY.matcher(text);
        if (!m.matches()) {
            return null;
        }
        int hour;
        int minute;
        try {
            hour = Integer.parseInt(m.group(3));
            if (m.group(4) != null) {
                minute = Integer.parseInt(m.group(4));
            } else if ("半".equals(m.group(5))) {
                minute = 30;
            } else if (m.group(5) != null) {
                minute = Integer.parseInt(m.group(5));
            } else {
                minute = 0;
            }
        } catch (NumberFormatException ex) {
            return null;
        }
        String period = m.group(2);
        if (hour >= 1 && hour <= 11 && period != null
                && (period.contains("下午") || period.contains("晚上") || period.contains("傍晚")
                || period.contains("夜里") || period.contains("晚间"))) {
            hour += 12;
        }
        if (hour < 0 || hour > 23 || minute < 0 || minute > 59) {
            return null;
        }
        LocalDate date = confirmedDate != null ? confirmedDate : today;
        String dayWord = m.group(1);
        if (dayWord != null) {
            if (dayWord.startsWith("明天") || dayWord.startsWith("明日")) {
                date = today.plusDays(1);
            } else if (dayWord.startsWith("后天")) {
                date = today.plusDays(2);
            } else {
                date = today;
            }
        }
        return date.atTime(hour, minute).atZone(BEIJING).toOffsetDateTime();
    }

    private static boolean containsAny(String text, String... values) {
        for (String value : values) {
            if (text.contains(value)) {
                return true;
            }
        }
        return false;
    }

    private static AgentTidePayload selectTidePayload(AgentTidePayload payload, AgentSlots slots) {
        List<NearbyBuilding> buildings = payload.targetBuildings() == null ? List.of()
                : payload.targetBuildings().stream().filter(java.util.Objects::nonNull).toList();
        List<NearbyRoomItem> items = payload.items() == null ? List.of()
                : payload.items().stream().filter(java.util.Objects::nonNull).toList();

        Integer walkLimit = slots.value(SlotName.WALK_LIMIT, Integer.class);
        if (walkLimit != null) {
            buildings = buildings.stream().filter(b -> b.walkMinutes() <= walkLimit).toList();
            List<String> allowed = buildings.stream().map(NearbyBuilding::buildingId).toList();
            items = items.stream().filter(item -> allowed.contains(item.building())).toList();
            if (buildings.isEmpty() || items.isEmpty()) {
                return null;
            }
        }

        String target = slots.stringValue(SlotName.BUILDING);
        if (target != null) {
            NearbyBuilding selected = buildings.stream()
                    .filter(b -> target.equals(b.buildingId())).findFirst().orElse(null);
            List<NearbyRoomItem> selectedItems = items.stream()
                    .filter(item -> target.equals(item.building())).toList();
            if (selected == null || selectedItems.isEmpty()) {
                return null;
            }
            return payload.withSelection(List.of(selected), selectedItems);
        }
        return items.isEmpty() ? null : payload.withSelection(buildings, items);
    }

    private static String tideDelta(AgentTidePayload payload) {
        NearbyRoomItem first = payload.items().get(0);
        StringBuilder text = new StringBuilder("为你找到 ")
                .append(first.building()).append(' ').append(first.roomNo()).append('。');
        if (first.freeSeatNow() != null) {
            text.append("现在有 ").append(first.freeSeatNow()).append(" 个可推荐空座。");
        } else if (first.freeSeatLow() != null && first.freeSeatHigh() != null) {
            text.append("到达时预计有 ").append(first.freeSeatLow()).append('~')
                    .append(first.freeSeatHigh()).append(" 个可推荐空座。");
        } else {
            text.append("当前暂无有效实时空座数据。");
            if (first.freeSeatLow() != null) {
                text.append("到达时预计空座下界为 ").append(first.freeSeatLow()).append(" 个。");
            }
            if (first.freeSeatHigh() != null) {
                text.append("到达时预计空座上界为 ").append(first.freeSeatHigh()).append(" 个。");
            }
        }
        if ("INSUFFICIENT".equals(first.seatProbability())) {
            text.append("样本不足，暂无法判断到座概率。");
        }

        NearbyBuilding path = payload.targetBuildings().stream()
                .filter(b -> java.util.Objects.equals(b.buildingId(), first.building()))
                .findFirst().orElse(null);
        if (path != null) {
            if (path.buildingName() != null && !path.buildingName().isBlank()) {
                text.append(path.buildingName()).append('：');
            }
            text.append("步行 ").append(path.walkMinutes()).append(" 分钟，骑行 ")
                    .append(path.rideMinutes()).append(" 分钟");
            if ("FALLBACK".equals(path.pathSource())) {
                text.append("（估算）");
            }
            text.append('。');
        }

        List<String> reasons = payload.degradeReason() == null ? List.of() : payload.degradeReason();
        if (reasons.contains("NO_SAMPLE")) {
            text.append("历史样本不足，预计结果仅供参考。");
        }
        if (reasons.contains("NO_LIVE_STATE") && first.freeSeatNow() != null) {
            text.append("当前实时空座数据已降级，请以最新监测为准。");
        }
        if (reasons.contains("NO_COORD")) {
            text.append("部分楼栋缺少坐标，路径耗时按估算展示。");
        }
        if (reasons.contains("QUOTA_LIMIT")) {
            text.append("推荐配额已达上限，已为你提供其他可用选择。");
        }
        return text.toString();
    }

    private void applyParsed(AgentSlots slots, ParsedIntent parsed) {
        if (parsed.date() != null) {
            slots.put(SlotName.DATE, parsed.date());
        }
        if (parsed.slot() != null) {
            slots.put(SlotName.SLOT, parsed.slot());
        }
        if (parsed.building() != null) {
            slots.put(SlotName.BUILDING, parsed.building());
        }
        if (parsed.minFree() != null) {
            slots.put(SlotName.MIN_FREE, parsed.minFree());
        }
        if (parsed.startPlace() != null) {
            slots.put(SlotName.START_PLACE, parsed.startPlace());
        }
        if (parsed.arriveAt() != null) {
            slots.put(SlotName.ARRIVE_AT, parsed.arriveAt());
        }
        if (parsed.sameBuildingOnly() != null) {
            slots.put(SlotName.SAME_BUILDING_ONLY, parsed.sameBuildingOnly());
        }
        if (parsed.walkLimit() != null) {
            slots.put(SlotName.WALK_LIMIT, parsed.walkLimit());
        }
        for (SlotName ambiguous : parsed.ambiguousSlots()) {
            slots.remove(ambiguous);
        }
    }

    /**
     * 槽位校验：日期须在 A 开放周、楼栋/起点楼须在 A 楼栋清单、到达时刻不得早于当前、空座 0..200、步行 1..30。
     * 未通过校验的槽位移除，不进入 keep。
     */
    private String validateAgainstUpstream(AgentSlots slots, List<BuildingBrief> buildings,
                                           OffsetDateTime now, String traceId) {
        if (slots.has(SlotName.DATE) && properties.getOpenWeek().isEnabled()) {
            LocalDate date = slots.value(SlotName.DATE, LocalDate.class);
            try {
                Optional<CalendarDay> day = resourceQueryPort.findCalendarDay(date, traceId);
                if (day == null || day.isEmpty() || day.get().academicWeek() == null) {
                    slots.remove(SlotName.DATE);
                    return ValidationError.DATE_OUT_OF_OPEN_WEEK;
                }
            } catch (UpstreamUnavailableException ex) {
                return ValidationError.UPSTREAM_UNAVAILABLE;
            }
        }
        if (slots.has(SlotName.SLOT)) {
            String slot = slots.stringValue(SlotName.SLOT);
            if (SlotPolicy.parseSlotNo(slot) == null) {
                slots.remove(SlotName.SLOT);
                return ValidationError.PARSE_FAILED;
            }
            OpeningSlotMapping mapping;
            try {
                mapping = resourceQueryPort.getOpeningSlotMapping(traceId);
            } catch (UpstreamUnavailableException ex) {
                slots.remove(SlotName.SLOT);
                return ValidationError.UPSTREAM_UNAVAILABLE;
            }
            if (mapping == null || mapping.isEmpty()) {
                mapping = OpeningSlotMapping.defaults();
            }
            if (mapping.periodPairFor(slot) == null) {
                // 时段不在 A 规则映射内（如默认口径未定义的 S11/S12）：移除后再回退，不进入 keep。
                slots.remove(SlotName.SLOT);
                return ValidationError.PARSE_FAILED;
            }
        }
        for (SlotName name : List.of(SlotName.BUILDING, SlotName.START_PLACE)) {
            if (!slots.has(name)) {
                continue;
            }
            String id = slots.stringValue(name);
            boolean found = buildings.stream()
                    .filter(java.util.Objects::nonNull)
                    .anyMatch(b -> id != null && id.equals(b.buildingId()));
            if (!found) {
                slots.remove(name);
                return ValidationError.BUILDING_UNKNOWN;
            }
        }
        if (slots.has(SlotName.ARRIVE_AT)) {
            OffsetDateTime arriveAt = slots.value(SlotName.ARRIVE_AT, OffsetDateTime.class);
            if (arriveAt != null && arriveAt.toInstant().isBefore(now.toInstant())) {
                slots.remove(SlotName.ARRIVE_AT);
                return ValidationError.ARRIVE_AT_IN_PAST;
            }
        }
        Integer minFree = slots.value(SlotName.MIN_FREE, Integer.class);
        if (minFree != null && (minFree < 0 || minFree > 200)) {
            slots.remove(SlotName.MIN_FREE);
            return ValidationError.PARSE_FAILED;
        }
        Integer walkLimit = slots.value(SlotName.WALK_LIMIT, Integer.class);
        if (walkLimit != null && (walkLimit < 1 || walkLimit > 30)) {
            slots.remove(SlotName.WALK_LIMIT);
            return ValidationError.PARSE_FAILED;
        }
        return ValidationError.NONE;
    }

    private SlotName firstMissing(AgentSlots slots, boolean tide, LocalDate today) {
        if (tide) {
            if (!slots.has(SlotName.START_PLACE)) {
                return SlotName.START_PLACE;
            }
            LocalDate date = slots.value(SlotName.DATE, LocalDate.class);
            boolean futureDateWithoutArrival = date != null && !date.equals(today);
            if (!slots.has(SlotName.ARRIVE_AT)
                    && (futureDateWithoutArrival || slots.has(SlotName.SLOT))) {
                return SlotName.ARRIVE_AT;
            }
            return null;
        }
        for (SlotName name : List.of(SlotName.DATE, SlotName.SLOT, SlotName.BUILDING, SlotName.MIN_FREE)) {
            if (!slots.has(name)) {
                return name;
            }
        }
        return null;
    }

    private static String questionFor(SlotName name) {
        return switch (name) {
            case DATE -> "你想查询哪一天的教室？请说明今天、明天或具体日期（如 2026-12-18）。";
            case SLOT -> "你想查询哪一节时段的教室？请给出 S1~S12 中的一个，例如 S3。";
            case BUILDING -> "你想查询哪栋教学楼的教室？可直接说“博二”（博学楼2号楼）等简称或楼栋编号。";
            case MIN_FREE -> "你至少需要多少个可推荐空座？请给出一个数字（0~200）。";
            case START_PLACE -> "你现在从哪里出发？可直接说“梅一/梅二/梅苑”（均按梅苑学生公寓）或宿舍楼名称。";
            case ARRIVE_AT -> "你期望什么时候到达？请给出具体时刻，例如 10:00。";
            case SAME_BUILDING_ONLY -> "是否只考虑本楼的教室？请回答是或否。";
            case WALK_LIMIT -> "可接受的步行上限是多少分钟？请给出 1~30 的数字。";
        };
    }

    private static String messageFor(FallbackReason reason) {
        return switch (reason) {
            case LLM_TIMEOUT -> "暂时没能理解你的话，已切换到普通筛选。";
            case LLM_UNAVAILABLE -> "智能寻座暂时不可用，已切换到普通筛选。";
            case PARSE_FAILED -> "未能准确理解查询条件，已切换到普通筛选，请核对条件后重试。";
            case CLARIFY_EXCEEDED -> "查询条件尚未补齐，已切换到普通筛选，请补充条件后重试。";
            case NO_VALID_DATA -> "没有找到符合条件的教室，请调整条件或使用普通筛选。";
        };
    }

    private ParsedIntent parseWithTimeout(String message, AgentParseContext context) {
        ParseCircuitBreaker.Admission admission = parseCircuitBreaker.acquire();
        if (admission.decision() == ParseCircuitBreaker.Decision.REJECT_TIMEOUT) {
            throw new ParseTimeoutException();
        }
        if (admission.decision() == ParseCircuitBreaker.Decision.REJECT_UNAVAILABLE) {
            throw new IntentParserUnavailableException("语义解析熔断中，已降级回退普通筛选");
        }
        ParseCircuitBreaker.Permit permit = admission.permit();
        long timeoutMs = Math.max(1, properties.getAgent().getParseTimeoutMs());
        Future<ParsedIntent> future;
        try {
            future = parserExecutor.submit(() -> intentParser.parse(message, context));
        } catch (RuntimeException ex) {
            // 线程池拒绝提交等未进入执行路径：归还许可/半开探测槽位，避免熔断器永久拒绝。
            parseCircuitBreaker.onUnavailable(permit);
            throw new IntentParserUnavailableException("槽位解析器不可用", ex);
        } catch (Error error) {
            parseCircuitBreaker.onOtherFailure(permit);
            throw error;
        }
        boolean settled = false;
        try {
            ParsedIntent parsed = future.get(timeoutMs, TimeUnit.MILLISECONDS);
            parseCircuitBreaker.onSuccess(permit);
            settled = true;
            return parsed;
        } catch (TimeoutException ex) {
            future.cancel(true);
            parseCircuitBreaker.onTimeout(permit);
            settled = true;
            throw new ParseTimeoutException();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            future.cancel(true);
            parseCircuitBreaker.onUnavailable(permit);
            settled = true;
            throw new IntentParserUnavailableException("槽位解析被中断", ex);
        } catch (ExecutionException ex) {
            Throwable cause = ex.getCause();
            if (cause instanceof IntentParserUnavailableException unavailable) {
                parseCircuitBreaker.onUnavailable(permit);
                settled = true;
                throw unavailable;
            }
            if (cause instanceof RuntimeException runtime) {
                parseCircuitBreaker.onOtherFailure(permit);
                settled = true;
                throw runtime;
            }
            if (cause instanceof Error error) {
                parseCircuitBreaker.onOtherFailure(permit);
                settled = true;
                throw error;
            }
            parseCircuitBreaker.onUnavailable(permit);
            settled = true;
            throw new IntentParserUnavailableException("槽位解析失败", cause);
        } finally {
            if (!settled) {
                // 兜底：任何未预期异常（如取消）都必须归还许可，绝不让半开探测槽位泄漏。
                parseCircuitBreaker.onOtherFailure(permit);
            }
        }
    }

    private AgentKeep keep(AgentSlots slots) {
        return new AgentKeep(
                slots.value(SlotName.DATE, LocalDate.class),
                slots.stringValue(SlotName.SLOT),
                slots.stringValue(SlotName.BUILDING),
                slots.value(SlotName.MIN_FREE, Integer.class),
                slots.stringValue(SlotName.START_PLACE),
                slots.value(SlotName.ARRIVE_AT, OffsetDateTime.class),
                slots.value(SlotName.SAME_BUILDING_ONLY, Boolean.class),
                slots.value(SlotName.WALK_LIMIT, Integer.class)
        );
    }

    private List<AgentStreamEvent> fail(List<AgentStreamEvent> events,
                                        ProjectionCache<String, SessionState> sessions,
                                        String sessionKey,
                                        String sessionId,
                                        String traceId,
                                        FallbackReason reason,
                                        String message,
                                        AgentKeep keep) {
        sessions.remove(sessionKey);
        audit(traceId, sessionId, "DEGRADE", "WARN", ACTION_AGENT_FALLBACK, reason.name());
        events.add(new AgentStreamEvent(AgentEventName.FALLBACK,
                new AgentFallbackPayload(reason, message, keep)));
        events.add(done(sessionId, traceId));
        return events;
    }

    private static AgentStreamEvent done(String sessionId, String traceId) {
        return new AgentStreamEvent(AgentEventName.DONE, new AgentDonePayload(sessionId, traceId));
    }

    private void audit(String traceId, String sessionId, String eventType, String level,
                       String action, String reason) {
        auditPort.record(new AgentAuditRecord(
                UUID.randomUUID().toString(),
                traceId,
                eventType,
                level,
                properties.getAgent().getServiceVersion(),
                sessionId,
                action,
                reason,
                OffsetDateTime.now(BEIJING)
        ));
    }

    private static String parseCacheKey(String operatorId, LocalDate today, String message) {
        return operatorId + "|" + today + "|" + normalize(message);
    }

    private static String normalize(String message) {
        return message == null ? "" : message.trim().replaceAll("\\s+", " ");
    }

    private static String digest(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    private boolean tryAcquireGlobalQps() {
        int limit = properties.getAgent().getParseQps();
        if (limit <= 0) {
            return true;
        }
        long now = System.currentTimeMillis();
        synchronized (globalQpsWindow) {
            while (!globalQpsWindow.isEmpty() && now - globalQpsWindow.peekFirst() >= GLOBAL_QPS_WINDOW_MS) {
                globalQpsWindow.pollFirst();
            }
            if (globalQpsWindow.size() >= limit) {
                return false;
            }
            globalQpsWindow.addLast(now);
            return true;
        }
    }

    private static long secondsToMillis(int seconds) {
        return seconds <= 0 ? 0L : seconds * 1000L;
    }

    private record SessionState(AgentSlots slots, int clarifyRound, boolean tide, TravelMode travelMode) {
        static SessionState empty() {
            return new SessionState(new AgentSlots(), 0, false, null);
        }
    }

    private record IdempotentResult(String digest, List<AgentStreamEvent> events) {
    }

    private static final class ParseTimeoutException extends RuntimeException {
    }

    private static final class ValidationError {
        static final String NONE = "NONE";
        static final String DATE_OUT_OF_OPEN_WEEK = "DATE_OUT_OF_OPEN_WEEK";
        static final String BUILDING_UNKNOWN = "BUILDING_UNKNOWN";
        static final String ARRIVE_AT_IN_PAST = "ARRIVE_AT_IN_PAST";
        static final String PARSE_FAILED = "PARSE_FAILED";
        static final String UPSTREAM_UNAVAILABLE = "UPSTREAM_UNAVAILABLE";
    }
}
