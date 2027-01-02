package cn.edu.cumt.campus.search.infrastructure.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * C 模块外部化配置（campus.search.*）。主配置严禁内置静态凭据。
 */
@ConfigurationProperties(prefix = "campus.search")
public class SearchProperties {

    private Auth auth = new Auth();
    private Upstream upstream = new Upstream();
    private Monitor monitor = new Monitor();
    private RateLimit rateLimit = new RateLimit();
    private OpenWeek openWeek = new OpenWeek();
    private Query query = new Query();
    private Cache cache = new Cache();
    private Agent agent = new Agent();
    private Asr asr = new Asr();
    private Geo geo = new Geo();
    private Nearby nearby = new Nearby();
    private Tide tide = new Tide();
    private Sort sort = new Sort();

    public Auth getAuth() {
        return auth;
    }

    public void setAuth(Auth auth) {
        this.auth = auth;
    }

    public Upstream getUpstream() {
        return upstream;
    }

    public void setUpstream(Upstream upstream) {
        this.upstream = upstream;
    }

    public Monitor getMonitor() {
        return monitor;
    }

    public void setMonitor(Monitor monitor) {
        this.monitor = monitor;
    }

    public RateLimit getRateLimit() {
        return rateLimit;
    }

    public void setRateLimit(RateLimit rateLimit) {
        this.rateLimit = rateLimit;
    }

    public OpenWeek getOpenWeek() {
        return openWeek;
    }

    public void setOpenWeek(OpenWeek openWeek) {
        this.openWeek = openWeek;
    }

    public Query getQuery() {
        return query;
    }

    public void setQuery(Query query) {
        this.query = query;
    }

    public Cache getCache() {
        return cache;
    }

    public void setCache(Cache cache) {
        this.cache = cache;
    }

    public Agent getAgent() {
        return agent;
    }

    public void setAgent(Agent agent) {
        this.agent = agent;
    }

    public Asr getAsr() {
        return asr;
    }

    public void setAsr(Asr asr) {
        this.asr = asr;
    }

    public Geo getGeo() {
        return geo;
    }

    public void setGeo(Geo geo) {
        this.geo = geo;
    }

    public Nearby getNearby() {
        return nearby;
    }

    public void setNearby(Nearby nearby) {
        this.nearby = nearby;
    }

    public Tide getTide() {
        return tide;
    }

    public void setTide(Tide tide) {
        this.tide = tide;
    }

    public Sort getSort() {
        return sort;
    }

    public void setSort(Sort sort) {
        this.sort = sort;
    }

    public static class Auth {
        private Map<String, TokenPrincipal> tokens = new LinkedHashMap<>();

        public Map<String, TokenPrincipal> getTokens() {
            return tokens;
        }

        public void setTokens(Map<String, TokenPrincipal> tokens) {
            this.tokens = tokens;
        }
    }

    public static class TokenPrincipal {
        private String operatorId;
        private String role;

        public String getOperatorId() {
            return operatorId;
        }

        public void setOperatorId(String operatorId) {
            this.operatorId = operatorId;
        }

        public String getRole() {
            return role;
        }

        public void setRole(String role) {
            this.role = role;
        }
    }

    public static class Upstream {
        private String resourceBaseUrl = "http://127.0.0.1:8081";
        private String monitorBaseUrl = "http://127.0.0.1:8082";
        private String governanceBaseUrl = "http://127.0.0.1:8085";
        private String serviceToken = "";
        private int connectTimeoutMs = 200;
        private int readTimeoutMs = 3000;

        public String getResourceBaseUrl() {
            return resourceBaseUrl;
        }

        public void setResourceBaseUrl(String resourceBaseUrl) {
            this.resourceBaseUrl = resourceBaseUrl;
        }

        public String getMonitorBaseUrl() {
            return monitorBaseUrl;
        }

        public void setMonitorBaseUrl(String monitorBaseUrl) {
            this.monitorBaseUrl = monitorBaseUrl;
        }

        public String getGovernanceBaseUrl() {
            return governanceBaseUrl;
        }

        public void setGovernanceBaseUrl(String governanceBaseUrl) {
            this.governanceBaseUrl = governanceBaseUrl;
        }

        public String getServiceToken() {
            return serviceToken;
        }

        public void setServiceToken(String serviceToken) {
            this.serviceToken = serviceToken;
        }

        public int getConnectTimeoutMs() {
            return connectTimeoutMs;
        }

        public void setConnectTimeoutMs(int connectTimeoutMs) {
            this.connectTimeoutMs = connectTimeoutMs;
        }

        public int getReadTimeoutMs() {
            return readTimeoutMs;
        }

        public void setReadTimeoutMs(int readTimeoutMs) {
            this.readTimeoutMs = readTimeoutMs;
        }
    }

    public static class Monitor {
        private int freshThresholdSeconds = 90;

        public int getFreshThresholdSeconds() {
            return freshThresholdSeconds;
        }

        public void setFreshThresholdSeconds(int freshThresholdSeconds) {
            this.freshThresholdSeconds = freshThresholdSeconds;
        }
    }

    public static class RateLimit {
        private int perSecond = 20;

        public int getPerSecond() {
            return perSecond;
        }

        public void setPerSecond(int perSecond) {
            this.perSecond = perSecond;
        }
    }

    public static class OpenWeek {
        private boolean enabled = true;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }
    }

    /**
     * 候选查询的并发与总耗时预算（PR #210 评审主要问题 1）。
     */
    public static class Query {
        private int upstreamParallelism = 16;
        private int totalBudgetMs = 3000;

        public int getUpstreamParallelism() {
            return upstreamParallelism;
        }

        public void setUpstreamParallelism(int upstreamParallelism) {
            this.upstreamParallelism = upstreamParallelism;
        }

        public int getTotalBudgetMs() {
            return totalBudgetMs;
        }

        public void setTotalBudgetMs(int totalBudgetMs) {
            this.totalBudgetMs = totalBudgetMs;
        }
    }

    /**
     * 进程内只读投影短 TTL 缓存（仅缓存成功读取结果，单位秒；0 表示禁用）。
     */
    public static class Cache {
        private int eligibilityTtlSeconds = 5;
        private int metadataTtlSeconds = 300;
        private int monitorTtlSeconds = 2;
        private int restrictionTtlSeconds = 2;
        /** US-C-002 热点查询缓存：当日查询（近实时）TTL，秒。 */
        private int hotNearTtlSeconds = 60;
        /** US-C-002 热点查询缓存：未来日期（同日远期口径）TTL，秒。 */
        private int hotFarTtlSeconds = 900;
        private int maxEntries = 4096;

        public int getEligibilityTtlSeconds() {
            return eligibilityTtlSeconds;
        }

        public void setEligibilityTtlSeconds(int eligibilityTtlSeconds) {
            this.eligibilityTtlSeconds = eligibilityTtlSeconds;
        }

        public int getMetadataTtlSeconds() {
            return metadataTtlSeconds;
        }

        public void setMetadataTtlSeconds(int metadataTtlSeconds) {
            this.metadataTtlSeconds = metadataTtlSeconds;
        }

        public int getMonitorTtlSeconds() {
            return monitorTtlSeconds;
        }

        public void setMonitorTtlSeconds(int monitorTtlSeconds) {
            this.monitorTtlSeconds = monitorTtlSeconds;
        }

        public int getRestrictionTtlSeconds() {
            return restrictionTtlSeconds;
        }

        public void setRestrictionTtlSeconds(int restrictionTtlSeconds) {
            this.restrictionTtlSeconds = restrictionTtlSeconds;
        }

        public int getHotNearTtlSeconds() {
            return hotNearTtlSeconds;
        }

        public void setHotNearTtlSeconds(int hotNearTtlSeconds) {
            this.hotNearTtlSeconds = hotNearTtlSeconds;
        }

        public int getHotFarTtlSeconds() {
            return hotFarTtlSeconds;
        }

        public void setHotFarTtlSeconds(int hotFarTtlSeconds) {
            this.hotFarTtlSeconds = hotFarTtlSeconds;
        }

        public int getMaxEntries() {
            return maxEntries;
        }

        public void setMaxEntries(int maxEntries) {
            this.maxEntries = maxEntries;
        }
    }

    /**
     * IF-C-02 智能寻座（FR-C-008 / FR-C-009 / FR-C-016）配置：
     * 槽位解析硬超时 3 秒、同句 10 分钟缓存、澄清最多 2 轮、幂等结果 10 分钟、解析档限流 50 QPS。
     */
    /**
     * IF-C-03 语音转写（FR-C-010 / NFR-C-012）配置：可替换适配器、音频边界与幂等 TTL。
     */
    public static class Asr {
        private String provider = "http";
        private String baseUrl = "";
        private String transcribePath = "/v1/asr/transcribe";
        private String apiKey = "";
        /** 讯飞开放平台语音听写（ASR）需要的 APPID / APISecret；provider=http 时不使用。 */
        private String appId = "";
        private String apiSecret = "";
        private String language = "zh-CN";
        private int maxDurationMs = 10_000;
        private int maxAudioBytes = 1_048_576;
        /** 讯飞 IAT 为公网 WebSocket（DNS/TCP/TLS/握手），默认 3 秒避免网络抖动误判不可用。 */
        private int connectTimeoutMs = 3_000;
        private int requestTimeoutMs = 1_500;
        private int idempotencyTtlSeconds = 600;
        private int idempotencyMaxEntries = 1024;
        private double confidenceWarningThreshold = 0.60;

        public String getProvider() {
            return provider;
        }

        public void setProvider(String provider) {
            this.provider = provider;
        }

        public String getBaseUrl() {
            return baseUrl;
        }

        public void setBaseUrl(String baseUrl) {
            this.baseUrl = baseUrl;
        }

        public String getTranscribePath() {
            return transcribePath;
        }

        public void setTranscribePath(String transcribePath) {
            this.transcribePath = transcribePath;
        }

        public String getApiKey() {
            return apiKey;
        }

        public void setApiKey(String apiKey) {
            this.apiKey = apiKey;
        }

        public String getAppId() {
            return appId;
        }

        public void setAppId(String appId) {
            this.appId = appId;
        }

        public String getApiSecret() {
            return apiSecret;
        }

        public void setApiSecret(String apiSecret) {
            this.apiSecret = apiSecret;
        }

        public String getLanguage() {
            return language;
        }

        public void setLanguage(String language) {
            this.language = language;
        }

        public int getMaxDurationMs() {
            return maxDurationMs;
        }

        public void setMaxDurationMs(int maxDurationMs) {
            this.maxDurationMs = maxDurationMs;
        }

        public int getMaxAudioBytes() {
            return maxAudioBytes;
        }

        public void setMaxAudioBytes(int maxAudioBytes) {
            this.maxAudioBytes = maxAudioBytes;
        }

        public int getConnectTimeoutMs() {
            return connectTimeoutMs;
        }

        public void setConnectTimeoutMs(int connectTimeoutMs) {
            this.connectTimeoutMs = connectTimeoutMs;
        }

        public int getRequestTimeoutMs() {
            return requestTimeoutMs;
        }

        public void setRequestTimeoutMs(int requestTimeoutMs) {
            this.requestTimeoutMs = requestTimeoutMs;
        }

        public int getIdempotencyTtlSeconds() {
            return idempotencyTtlSeconds;
        }

        public void setIdempotencyTtlSeconds(int idempotencyTtlSeconds) {
            this.idempotencyTtlSeconds = idempotencyTtlSeconds;
        }

        public int getIdempotencyMaxEntries() {
            return idempotencyMaxEntries;
        }

        public void setIdempotencyMaxEntries(int idempotencyMaxEntries) {
            this.idempotencyMaxEntries = idempotencyMaxEntries;
        }

        public double getConfidenceWarningThreshold() {
            return confidenceWarningThreshold;
        }

        public void setConfidenceWarningThreshold(double confidenceWarningThreshold) {
            this.confidenceWarningThreshold = confidenceWarningThreshold;
        }
    }

    public static class Agent {
        /** NFR-C-012 可替换意图解析器提供者：deterministic（默认）| deepseek | hy4（后两者走 OpenAI 兼容 Chat Completions）。 */
        private String provider = "deterministic";
        private String model = "";
        private String modelVersion = "";
        /** 可选思考强度（如 Hy4.1 flash 传 none 关闭思考以适配 3 秒硬超时）；空表示不发送。 */
        private String reasoningEffort = "";
        private String baseUrl = "";
        private String apiKey = "";
        private int parseTimeoutMs = 3000;
        private int parseCacheTtlSeconds = 600;
        private int maxClarifyRounds = 2;
        private int sessionTtlSeconds = 600;
        private int idempotencyTtlSeconds = 600;
        private int parseQps = 50;
        private String serviceVersion = "1.0.0";
        /** 语义解析熔断：连续超时/不可用达到阈值后快速失败，冷却后放行单个半开探测。 */
        private int parseCircuitFailureThreshold = 3;
        private int parseCircuitOpenMs = 30_000;

        public String getProvider() {
            return provider;
        }

        public void setProvider(String provider) {
            this.provider = provider;
        }

        public String getModel() {
            return model;
        }

        public void setModel(String model) {
            this.model = model;
        }

        public String getModelVersion() {
            return modelVersion;
        }

        public void setModelVersion(String modelVersion) {
            this.modelVersion = modelVersion;
        }

        public String getReasoningEffort() {
            return reasoningEffort;
        }

        public void setReasoningEffort(String reasoningEffort) {
            this.reasoningEffort = reasoningEffort;
        }

        public String getBaseUrl() {
            return baseUrl;
        }

        public void setBaseUrl(String baseUrl) {
            this.baseUrl = baseUrl;
        }

        public String getApiKey() {
            return apiKey;
        }

        public void setApiKey(String apiKey) {
            this.apiKey = apiKey;
        }

        public int getParseTimeoutMs() {
            return parseTimeoutMs;
        }

        public void setParseTimeoutMs(int parseTimeoutMs) {
            this.parseTimeoutMs = parseTimeoutMs;
        }

        public int getParseCacheTtlSeconds() {
            return parseCacheTtlSeconds;
        }

        public void setParseCacheTtlSeconds(int parseCacheTtlSeconds) {
            this.parseCacheTtlSeconds = parseCacheTtlSeconds;
        }

        public int getMaxClarifyRounds() {
            return maxClarifyRounds;
        }

        public void setMaxClarifyRounds(int maxClarifyRounds) {
            this.maxClarifyRounds = maxClarifyRounds;
        }

        public int getSessionTtlSeconds() {
            return sessionTtlSeconds;
        }

        public void setSessionTtlSeconds(int sessionTtlSeconds) {
            this.sessionTtlSeconds = sessionTtlSeconds;
        }

        public int getIdempotencyTtlSeconds() {
            return idempotencyTtlSeconds;
        }

        public void setIdempotencyTtlSeconds(int idempotencyTtlSeconds) {
            this.idempotencyTtlSeconds = idempotencyTtlSeconds;
        }

        public int getParseQps() {
            return parseQps;
        }

        public void setParseQps(int parseQps) {
            this.parseQps = parseQps;
        }

        public int getParseCircuitFailureThreshold() {
            return parseCircuitFailureThreshold;
        }

        public void setParseCircuitFailureThreshold(int parseCircuitFailureThreshold) {
            this.parseCircuitFailureThreshold = parseCircuitFailureThreshold;
        }

        public int getParseCircuitOpenMs() {
            return parseCircuitOpenMs;
        }

        public void setParseCircuitOpenMs(int parseCircuitOpenMs) {
            this.parseCircuitOpenMs = parseCircuitOpenMs;
        }

        public String getServiceVersion() {
            return serviceVersion;
        }

        public void setServiceVersion(String serviceVersion) {
            this.serviceVersion = serviceVersion;
        }
    }

    /**
     * C-08 就近检索地理配置：C 按 A IF-A-12 楼栋名称调用高德地理编码取得坐标（GCJ-02），
     * 步行/骑行路径耗时离线预计算为楼栋耗时矩阵并每日夜间重算，在线查询不调用高德；
     * 密钥仅由环境变量注入，不写入主配置与日志。
     */
    public static class Geo {
        private boolean enabled = true;
        private String apiBaseUrl = "https://restapi.amap.com";
        private String apiKey = "";
        private String geocodePath = "/v3/geocode/geo";
        /** 可选：限定地理编码城市（如“徐州”）与地址前缀，减少通用楼名命中校外坐标。 */
        private String geocodeCity = "";
        private boolean geocodeCityLimit = true;
        private String geocodeAddressPrefix = "";
        private String walkingPath = "/v3/direction/walking";
        private String bicyclingPath = "/v3/direction/bicycling";
        private int connectTimeoutMs = 2000;
        private int readTimeoutMs = 3000;
        private String matrixRefreshCron = "0 30 3 * * *";
        private boolean precomputeOnStartup = false;
        private int walkSpeedMetersPerMinute = 80;
        private int rideSpeedMetersPerMinute = 250;
        /** buildingId -> "lng,lat"（GCJ-02），用于地理编码解析不到或明显偏移时的人工校正。 */
        private Map<String, String> manualCoordinates = new LinkedHashMap<>();

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public String getApiBaseUrl() {
            return apiBaseUrl;
        }

        public void setApiBaseUrl(String apiBaseUrl) {
            this.apiBaseUrl = apiBaseUrl;
        }

        public String getApiKey() {
            return apiKey;
        }

        public void setApiKey(String apiKey) {
            this.apiKey = apiKey;
        }

        public String getGeocodePath() {
            return geocodePath;
        }

        public void setGeocodePath(String geocodePath) {
            this.geocodePath = geocodePath;
        }

        public String getGeocodeCity() {
            return geocodeCity;
        }

        public void setGeocodeCity(String geocodeCity) {
            this.geocodeCity = geocodeCity;
        }

        public boolean isGeocodeCityLimit() {
            return geocodeCityLimit;
        }

        public void setGeocodeCityLimit(boolean geocodeCityLimit) {
            this.geocodeCityLimit = geocodeCityLimit;
        }

        public String getGeocodeAddressPrefix() {
            return geocodeAddressPrefix;
        }

        public void setGeocodeAddressPrefix(String geocodeAddressPrefix) {
            this.geocodeAddressPrefix = geocodeAddressPrefix;
        }

        public String getWalkingPath() {
            return walkingPath;
        }

        public void setWalkingPath(String walkingPath) {
            this.walkingPath = walkingPath;
        }

        public String getBicyclingPath() {
            return bicyclingPath;
        }

        public void setBicyclingPath(String bicyclingPath) {
            this.bicyclingPath = bicyclingPath;
        }

        public int getConnectTimeoutMs() {
            return connectTimeoutMs;
        }

        public void setConnectTimeoutMs(int connectTimeoutMs) {
            this.connectTimeoutMs = connectTimeoutMs;
        }

        public int getReadTimeoutMs() {
            return readTimeoutMs;
        }

        public void setReadTimeoutMs(int readTimeoutMs) {
            this.readTimeoutMs = readTimeoutMs;
        }

        public String getMatrixRefreshCron() {
            return matrixRefreshCron;
        }

        public void setMatrixRefreshCron(String matrixRefreshCron) {
            this.matrixRefreshCron = matrixRefreshCron;
        }

        public boolean isPrecomputeOnStartup() {
            return precomputeOnStartup;
        }

        public void setPrecomputeOnStartup(boolean precomputeOnStartup) {
            this.precomputeOnStartup = precomputeOnStartup;
        }

        public int getWalkSpeedMetersPerMinute() {
            return walkSpeedMetersPerMinute;
        }

        public void setWalkSpeedMetersPerMinute(int walkSpeedMetersPerMinute) {
            this.walkSpeedMetersPerMinute = walkSpeedMetersPerMinute;
        }

        public int getRideSpeedMetersPerMinute() {
            return rideSpeedMetersPerMinute;
        }

        public void setRideSpeedMetersPerMinute(int rideSpeedMetersPerMinute) {
            this.rideSpeedMetersPerMinute = rideSpeedMetersPerMinute;
        }

        public Map<String, String> getManualCoordinates() {
            return manualCoordinates;
        }

        public void setManualCoordinates(Map<String, String> manualCoordinates) {
            this.manualCoordinates = manualCoordinates;
        }
    }

    /**
     * IF-C-04 两级就近检索配置（FR-C-011 / C-08）：楼级顺延上限、楼内候选上限、矩阵 24h 有效口径与版本标识。
     */
    public static class Nearby {
        private int maxCandidates = 5;
        private int maxTargetBuildings = 2;
        private int matrixMaxAgeHours = 24;
        private String tideRuleVersion = "tide-1.0";
        private String floorCostVersion = "floor-1.0";
        private double detourFactor = 1.25;
        private int realtimeExpiresSeconds = 60;
        private int freshDayExpiresSeconds = 900;
        /** C-09 全局令牌桶：默认 1000 QPS、5 倍突发容量；超载优先回退缓存并返回固定文案。 */
        private int globalQps = 1000;
        private int globalBurstCapacity = 5000;
        /** C-09 过载回退与同会话响应快照保留时长（秒），仅缓存检索结果元数据，不存个人轨迹。 */
        private int staleTtlSeconds = 1800;

        public int getMaxCandidates() {
            return maxCandidates;
        }

        public void setMaxCandidates(int maxCandidates) {
            this.maxCandidates = maxCandidates;
        }

        public int getMaxTargetBuildings() {
            return maxTargetBuildings;
        }

        public void setMaxTargetBuildings(int maxTargetBuildings) {
            this.maxTargetBuildings = maxTargetBuildings;
        }

        public int getMatrixMaxAgeHours() {
            return matrixMaxAgeHours;
        }

        public void setMatrixMaxAgeHours(int matrixMaxAgeHours) {
            this.matrixMaxAgeHours = matrixMaxAgeHours;
        }

        public String getTideRuleVersion() {
            return tideRuleVersion;
        }

        public void setTideRuleVersion(String tideRuleVersion) {
            this.tideRuleVersion = tideRuleVersion;
        }

        public String getFloorCostVersion() {
            return floorCostVersion;
        }

        public void setFloorCostVersion(String floorCostVersion) {
            this.floorCostVersion = floorCostVersion;
        }

        public double getDetourFactor() {
            return detourFactor;
        }

        public void setDetourFactor(double detourFactor) {
            this.detourFactor = detourFactor;
        }

        public int getRealtimeExpiresSeconds() {
            return realtimeExpiresSeconds;
        }

        public void setRealtimeExpiresSeconds(int realtimeExpiresSeconds) {
            this.realtimeExpiresSeconds = realtimeExpiresSeconds;
        }

        public int getFreshDayExpiresSeconds() {
            return freshDayExpiresSeconds;
        }

        public void setFreshDayExpiresSeconds(int freshDayExpiresSeconds) {
            this.freshDayExpiresSeconds = freshDayExpiresSeconds;
        }

        public int getGlobalQps() {
            return globalQps;
        }

        public void setGlobalQps(int globalQps) {
            this.globalQps = globalQps;
        }

        public int getGlobalBurstCapacity() {
            return globalBurstCapacity;
        }

        public void setGlobalBurstCapacity(int globalBurstCapacity) {
            this.globalBurstCapacity = globalBurstCapacity;
        }

        public int getStaleTtlSeconds() {
            return staleTtlSeconds;
        }

        public void setStaleTtlSeconds(int staleTtlSeconds) {
            this.staleTtlSeconds = staleTtlSeconds;
        }
    }

    /**
     * C-10 历史潮汐统计配置：真实环境默认消费 B IF-B-01 聚合；simulated 仅用于测试环境 10 天样本展示。
     */
    public static class Tide {
        private History history = new History();

        public History getHistory() {
            return history;
        }

        public void setHistory(History history) {
            this.history = history;
        }

        public static class History {
            private String mode = "kafka";
            private int lookbackDays = 30;
            private int simulatedDays = 10;

            public String getMode() {
                return mode;
            }

            public void setMode(String mode) {
                this.mode = mode;
            }

            public int getLookbackDays() {
                return lookbackDays;
            }

            public void setLookbackDays(int lookbackDays) {
                this.lookbackDays = lookbackDays;
            }

            public int getSimulatedDays() {
                return simulatedDays;
            }

            public void setSimulatedDays(int simulatedDays) {
                this.simulatedDays = simulatedDays;
            }
        }
    }

    /**
     * NFR-C-012 透明排序规则可替换配置：provider 选择 CandidateSortPort 实现，
     * 契约冻结的 sort 枚举与 sortRule 文案不随 provider 变化。
     */
    public static class Sort {
        private String provider = "default";

        public String getProvider() {
            return provider;
        }

        public void setProvider(String provider) {
            this.provider = provider;
        }
    }
}
