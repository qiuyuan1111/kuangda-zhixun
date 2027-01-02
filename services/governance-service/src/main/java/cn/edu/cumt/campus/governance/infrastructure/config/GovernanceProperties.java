package cn.edu.cumt.campus.governance.infrastructure.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * campus.governance 配置属性绑定（鉴权令牌、资格调用、健康阈值、报告与 OBS）。
 */
@ConfigurationProperties(prefix = "campus.governance")
public class GovernanceProperties {

    private String contextKey = "";
    private String serviceToken = "";
    private Duration relationWindow = Duration.ofHours(24);
    private final Auth auth = new Auth();
    private final Eligibility eligibility = new Eligibility();
    private final Health health = new Health();
    private final Report report = new Report();
    private final Agent agent = new Agent();

    /**
     * 读取反馈上下文解密密钥。
     *
     * @return 处理结果或查询结果
     */
    public String getContextKey() {
        return contextKey;
    }

    /**
     * 设置反馈上下文解密密钥。
     *
     * @param contextKey 入参 {@code contextKey}
     */
    public void setContextKey(String contextKey) {
        this.contextKey = contextKey;
    }

    /**
     * 读取调用 A 资格接口的服务令牌。
     *
     * @return 处理结果或查询结果
     */
    public String getServiceToken() {
        return serviceToken;
    }

    /**
     * 设置调用 A 资格接口的服务令牌。
     *
     * @param serviceToken 入参 {@code serviceToken}
     */
    public void setServiceToken(String serviceToken) {
        this.serviceToken = serviceToken;
    }

    /**
     * 读取同座位重复反馈关联时间窗。
     *
     * @return 处理结果或查询结果
     */
    public Duration getRelationWindow() {
        return relationWindow;
    }

    /**
     * 设置同座位重复反馈关联时间窗。
     *
     * @param relationWindow 入参 {@code relationWindow}
     */
    public void setRelationWindow(Duration relationWindow) {
        this.relationWindow = relationWindow == null ? Duration.ofHours(24) : relationWindow;
    }

    /**
     * 读取 Auth 配置项。
     *
     * @return 处理结果或查询结果
     */
    public Auth getAuth() {
        return auth;
    }

    /**
     * 读取 Eligibility 配置项。
     *
     * @return 处理结果或查询结果
     */
    public Eligibility getEligibility() {
        return eligibility;
    }

    /**
     * 读取 Health 配置项。
     *
     * @return 处理结果或查询结果
     */
    public Health getHealth() {
        return health;
    }

    /**
     * 查询报告状态，成功时返回短期下载链接。
     *
     * @return 处理结果或查询结果
     */
    public Report getReport() {
        return report;
    }

    /**
     * 读取治理效能 Agent 配置项。
     *
     * @return Agent 配置
     */
    public Agent getAgent() {
        return agent;
    }

    /**
     * 治理效能 Agent（GEA）配置。
     */
    public static class Agent {

        private boolean enabled = true;
        private Duration proposalTtl = Duration.ofMinutes(10);
        private boolean llmEnabled = false;
        private long llmTimeoutMs = 3000;
        private String llmBaseUrl = "";
        private String llmApiKey = "";
        private String llmModel = "deepseek-chat";

        /**
         * 读取 Agent 总开关。
         *
         * @return 是否启用
         */
        public boolean isEnabled() {
            return enabled;
        }

        /**
         * 设置 Agent 总开关。
         *
         * @param enabled 是否启用
         */
        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        /**
         * 读取动作提案有效期。
         *
         * @return 有效期
         */
        public Duration getProposalTtl() {
            return proposalTtl;
        }

        /**
         * 设置动作提案有效期。
         *
         * @param proposalTtl 有效期
         */
        public void setProposalTtl(Duration proposalTtl) {
            this.proposalTtl = proposalTtl == null ? Duration.ofMinutes(10) : proposalTtl;
        }

        /**
         * 读取 LLM 解析增强开关。
         *
         * @return 是否启用 LLM
         */
        public boolean isLlmEnabled() {
            return llmEnabled;
        }

        /**
         * 设置 LLM 解析增强开关。
         *
         * @param llmEnabled 是否启用
         */
        public void setLlmEnabled(boolean llmEnabled) {
            this.llmEnabled = llmEnabled;
        }

        /**
         * 读取 LLM 超时毫秒。
         *
         * @return 超时毫秒
         */
        public long getLlmTimeoutMs() {
            return llmTimeoutMs;
        }

        /**
         * 设置 LLM 超时毫秒。
         *
         * @param llmTimeoutMs 超时毫秒
         */
        public void setLlmTimeoutMs(long llmTimeoutMs) {
            this.llmTimeoutMs = llmTimeoutMs;
        }

        /**
         * 读取 LLM 服务基地址。
         *
         * @return 基地址
         */
        public String getLlmBaseUrl() {
            return llmBaseUrl;
        }

        /**
         * 设置 LLM 服务基地址。
         *
         * @param llmBaseUrl 基地址
         */
        public void setLlmBaseUrl(String llmBaseUrl) {
            this.llmBaseUrl = llmBaseUrl == null ? "" : llmBaseUrl;
        }

        /**
         * 读取 LLM 密钥。
         *
         * @return 密钥
         */
        public String getLlmApiKey() {
            return llmApiKey;
        }

        /**
         * 设置 LLM 密钥。
         *
         * @param llmApiKey 密钥
         */
        public void setLlmApiKey(String llmApiKey) {
            this.llmApiKey = llmApiKey == null ? "" : llmApiKey;
        }

        /**
         * 读取 LLM 模型名。
         *
         * @return 模型名
         */
        public String getLlmModel() {
            return llmModel;
        }

        /**
         * 设置 LLM 模型名。
         *
         * @param llmModel 模型名
         */
        public void setLlmModel(String llmModel) {
            this.llmModel = llmModel == null ? "deepseek-chat" : llmModel;
        }
    }

    /**
     * 鉴权令牌表配置。
     */
    public static class Auth {

        private Map<String, Identity> tokens = new LinkedHashMap<>();

        /**
         * 读取 Tokens 配置项。
         *
         * @return 处理结果或查询结果
         */
        public Map<String, Identity> getTokens() {
            return tokens;
        }

        /**
         * 设置 Tokens 配置项。
         *
         * @param tokens 入参 {@code tokens}
         */
        public void setTokens(Map<String, Identity> tokens) {
            this.tokens = tokens == null ? new LinkedHashMap<>() : tokens;
        }
    }

    /**
     * 单个令牌对应的主体用户、角色与授权教室配置。
     */
    public static class Identity {

        private String userId = "";
        private String role = "";
        private List<String> allowedRooms = new ArrayList<>();

        /**
         * 读取 UserId 配置项。
         *
         * @return 处理结果或查询结果
         */
        public String getUserId() {
            return userId;
        }

        /**
         * 设置 UserId 配置项。
         *
         * @param userId 入参 {@code userId}
         */
        public void setUserId(String userId) {
            this.userId = userId;
        }

        /**
         * 读取 Role 配置项。
         *
         * @return 处理结果或查询结果
         */
        public String getRole() {
            return role;
        }

        /**
         * 设置 Role 配置项。
         *
         * @param role 入参 {@code role}
         */
        public void setRole(String role) {
            this.role = role;
        }

        /**
         * 读取 AllowedRooms 配置项。
         *
         * @return 处理结果或查询结果
         */
        public List<String> getAllowedRooms() {
            return allowedRooms;
        }

        /**
         * 设置 AllowedRooms 配置项。
         *
         * @param allowedRooms 入参 {@code allowedRooms}
         */
        public void setAllowedRooms(List<String> allowedRooms) {
            this.allowedRooms = allowedRooms == null ? new ArrayList<>() : allowedRooms;
        }
    }

    /**
     * A 模块资格核验调用的地址、超时与预算配置。
     */
    public static class Eligibility {

        private String baseUrl = "http://127.0.0.1:8081";
        private long connectTimeoutMs = 200;
        private long budgetMs = 1000;

        /**
         * 读取 BaseUrl 配置项。
         *
         * @return 处理结果或查询结果
         */
        public String getBaseUrl() {
            return baseUrl;
        }

        /**
         * 设置 BaseUrl 配置项。
         *
         * @param baseUrl 入参 {@code baseUrl}
         */
        public void setBaseUrl(String baseUrl) {
            this.baseUrl = baseUrl;
        }

        /**
         * 读取 ConnectTimeoutMs 配置项。
         *
         * @return 处理结果或查询结果
         */
        public long getConnectTimeoutMs() {
            return connectTimeoutMs;
        }

        /**
         * 设置 ConnectTimeoutMs 配置项。
         *
         * @param connectTimeoutMs 入参 {@code connectTimeoutMs}
         */
        public void setConnectTimeoutMs(long connectTimeoutMs) {
            this.connectTimeoutMs = connectTimeoutMs;
        }

        /**
         * 读取 BudgetMs 配置项。
         *
         * @return 处理结果或查询结果
         */
        public long getBudgetMs() {
            return budgetMs;
        }

        /**
         * 设置 BudgetMs 配置项。
         *
         * @param budgetMs 入参 {@code budgetMs}
         */
        public void setBudgetMs(long budgetMs) {
            this.budgetMs = budgetMs;
        }
    }

    /**
     * 健康诊断超时阈值与按类型/来源覆盖配置。
     */
    public static class Health {

        private long staleThresholdSeconds = 90;
        private Map<String, Long> staleThresholds = new LinkedHashMap<>();
        private boolean patrolEnabled = false;
        private long patrolIntervalMs = 5000;
        private boolean patrolAEnabled = false;
        private boolean patrolBEnabled = false;
        private String patrolBBaseUrl = "http://127.0.0.1:8082";

        /**
         * 读取 StaleThresholdSeconds 配置项。
         *
         * @return 处理结果或查询结果
         */
        public long getStaleThresholdSeconds() {
            return staleThresholdSeconds;
        }

        /**
         * 设置 StaleThresholdSeconds 配置项。
         *
         * @param staleThresholdSeconds 默认超时停更阈值（秒）
         */
        public void setStaleThresholdSeconds(long staleThresholdSeconds) {
            this.staleThresholdSeconds = staleThresholdSeconds;
        }

        /**
         * 读取 StaleThresholds 配置项。
         *
         * @return 处理结果或查询结果
         */
        public Map<String, Long> getStaleThresholds() {
            return staleThresholds;
        }

        /**
         * 设置 StaleThresholds 配置项。
         *
         * @param staleThresholds 入参 {@code staleThresholds}
         */
        public void setStaleThresholds(Map<String, Long> staleThresholds) {
            this.staleThresholds = staleThresholds == null ? new LinkedHashMap<>() : staleThresholds;
        }

        /**
         * 读取 PatrolEnabled 配置项（FR-E-009 定时巡检开关）。
         *
         * @return 是否启用定时巡检
         */
        public boolean isPatrolEnabled() {
            return patrolEnabled;
        }

        /**
         * 设置 PatrolEnabled 配置项。
         *
         * @param patrolEnabled 是否启用定时巡检
         */
        public void setPatrolEnabled(boolean patrolEnabled) {
            this.patrolEnabled = patrolEnabled;
        }

        /**
         * 读取 PatrolIntervalMs 配置项（巡检间隔毫秒）。
         *
         * @return 巡检间隔毫秒
         */
        public long getPatrolIntervalMs() {
            return patrolIntervalMs;
        }

        /**
         * 设置 PatrolIntervalMs 配置项。
         *
         * @param patrolIntervalMs 巡检间隔毫秒
         */
        public void setPatrolIntervalMs(long patrolIntervalMs) {
            this.patrolIntervalMs = patrolIntervalMs;
        }

        /**
         * 读取 PatrolAEnabled 配置项（A 模块健康巡检探针开关）。
         *
         * @return 是否启用 A 探针
         */
        public boolean isPatrolAEnabled() {
            return patrolAEnabled;
        }

        /**
         * 设置 PatrolAEnabled 配置项。
         *
         * @param patrolAEnabled 是否启用 A 探针
         */
        public void setPatrolAEnabled(boolean patrolAEnabled) {
            this.patrolAEnabled = patrolAEnabled;
        }

        /**
         * 读取 PatrolBEnabled 配置项（B 模块健康巡检探针开关）。
         *
         * @return 是否启用 B 探针
         */
        public boolean isPatrolBEnabled() {
            return patrolBEnabled;
        }

        /**
         * 设置 PatrolBEnabled 配置项。
         *
         * @param patrolBEnabled 是否启用 B 探针
         */
        public void setPatrolBEnabled(boolean patrolBEnabled) {
            this.patrolBEnabled = patrolBEnabled;
        }

        /**
         * 读取 PatrolBBaseUrl 配置项（B 服务基地址）。
         *
         * @return B 服务基地址
         */
        public String getPatrolBBaseUrl() {
            return patrolBBaseUrl;
        }

        /**
         * 设置 PatrolBBaseUrl 配置项。
         *
         * @param patrolBBaseUrl B 服务基地址
         */
        public void setPatrolBBaseUrl(String patrolBBaseUrl) {
            this.patrolBBaseUrl = patrolBBaseUrl;
        }
    }

    /**
     * 运营报告异步、模板、私有存储、下载签名与 OBS 配置。
     */
    public static class Report {

        private String storageType = "local";
        private String storageDir = "target/reports";
        private String template = "classpath:report-templates/default-v1.txt";
        private String templateVersion = "V1";
        private boolean asyncEnabled = true;
        private long recoveryIntervalMs = 5000;
        private long recoveryBatchSize = 20;
        private Duration runningStale = Duration.ofMinutes(10);
        private Duration downloadTtl = Duration.ofMinutes(5);
        private String downloadSecret = "";
        private String downloadBaseUrl = "";
        private String obsEndpoint = "";
        private String obsBucket = "";
        private String obsAccessKey = "";
        private String obsSecretKey = "";
        private long obsConnectionTimeoutMs = 3000;
        private long obsSocketTimeoutMs = 10000;

        /**
         * 读取 StorageType 配置项。
         *
         * @return 处理结果或查询结果
         */
        public String getStorageType() {
            return storageType;
        }

        /**
         * 设置 StorageType 配置项。
         *
         * @param storageType 入参 {@code storageType}
         */
        public void setStorageType(String storageType) {
            this.storageType = storageType;
        }

        /**
         * 读取 StorageDir 配置项。
         *
         * @return 处理结果或查询结果
         */
        public String getStorageDir() {
            return storageDir;
        }

        /**
         * 设置 StorageDir 配置项。
         *
         * @param storageDir 入参 {@code storageDir}
         */
        public void setStorageDir(String storageDir) {
            this.storageDir = storageDir;
        }

        /**
         * 读取 Template 配置项。
         *
         * @return 处理结果或查询结果
         */
        public String getTemplate() {
            return template;
        }

        /**
         * 设置 Template 配置项。
         *
         * @param template 入参 {@code template}
         */
        public void setTemplate(String template) {
            this.template = template;
        }

        /**
         * 读取 TemplateVersion 配置项。
         *
         * @return 处理结果或查询结果
         */
        public String getTemplateVersion() {
            return templateVersion;
        }

        /**
         * 设置 TemplateVersion 配置项。
         *
         * @param templateVersion 入参 {@code templateVersion}
         */
        public void setTemplateVersion(String templateVersion) {
            this.templateVersion = templateVersion;
        }

        /**
         * 判断报告生成是否启用异步任务模式。
         *
         * @return true 表示异步生成，false 表示同步生成兼容模式
         */
        public boolean isAsyncEnabled() {
            return asyncEnabled;
        }

        /**
         * 设置 AsyncEnabled 配置项。
         *
         * @param asyncEnabled 入参 {@code asyncEnabled}
         */
        public void setAsyncEnabled(boolean asyncEnabled) {
            this.asyncEnabled = asyncEnabled;
        }

        /**
         * 读取 RecoveryIntervalMs 配置项。
         *
         * @return 处理结果或查询结果
         */
        public long getRecoveryIntervalMs() {
            return recoveryIntervalMs;
        }

        /**
         * 设置 RecoveryIntervalMs 配置项。
         *
         * @param recoveryIntervalMs 入参 {@code recoveryIntervalMs}
         */
        public void setRecoveryIntervalMs(long recoveryIntervalMs) {
            this.recoveryIntervalMs = recoveryIntervalMs;
        }

        /**
         * 读取 RecoveryBatchSize 配置项。
         *
         * @return 处理结果或查询结果
         */
        public long getRecoveryBatchSize() {
            return recoveryBatchSize;
        }

        /**
         * 设置 RecoveryBatchSize 配置项。
         *
         * @param recoveryBatchSize 入参 {@code recoveryBatchSize}
         */
        public void setRecoveryBatchSize(long recoveryBatchSize) {
            this.recoveryBatchSize = recoveryBatchSize;
        }

        /**
         * 读取 RunningStale 配置项。
         *
         * @return 处理结果或查询结果
         */
        public Duration getRunningStale() {
            return runningStale;
        }

        /**
         * 设置 RunningStale 配置项。
         *
         * @param runningStale 入参 {@code runningStale}
         */
        public void setRunningStale(Duration runningStale) {
            this.runningStale = runningStale == null ? Duration.ofMinutes(10) : runningStale;
        }

        /**
         * 读取 DownloadTtl 配置项。
         *
         * @return 处理结果或查询结果
         */
        public Duration getDownloadTtl() {
            return downloadTtl;
        }

        /**
         * 设置 DownloadTtl 配置项。
         *
         * @param downloadTtl 入参 {@code downloadTtl}
         */
        public void setDownloadTtl(Duration downloadTtl) {
            this.downloadTtl = downloadTtl == null ? Duration.ofMinutes(5) : downloadTtl;
        }

        /**
         * 读取 DownloadSecret 配置项。
         *
         * @return 处理结果或查询结果
         */
        public String getDownloadSecret() {
            return downloadSecret;
        }

        /**
         * 设置 DownloadSecret 配置项。
         *
         * @param downloadSecret 入参 {@code downloadSecret}
         */
        public void setDownloadSecret(String downloadSecret) {
            this.downloadSecret = downloadSecret;
        }

        /**
         * 读取 DownloadBaseUrl 配置项。
         *
         * @return 处理结果或查询结果
         */
        public String getDownloadBaseUrl() {
            return downloadBaseUrl;
        }

        /**
         * 设置 DownloadBaseUrl 配置项。
         *
         * @param downloadBaseUrl 入参 {@code downloadBaseUrl}
         */
        public void setDownloadBaseUrl(String downloadBaseUrl) {
            this.downloadBaseUrl = downloadBaseUrl;
        }

        /**
         * 读取 ObsEndpoint 配置项。
         *
         * @return 处理结果或查询结果
         */
        public String getObsEndpoint() {
            return obsEndpoint;
        }

        /**
         * 设置 ObsEndpoint 配置项。
         *
         * @param obsEndpoint 入参 {@code obsEndpoint}
         */
        public void setObsEndpoint(String obsEndpoint) {
            this.obsEndpoint = obsEndpoint;
        }

        /**
         * 读取 ObsBucket 配置项。
         *
         * @return 处理结果或查询结果
         */
        public String getObsBucket() {
            return obsBucket;
        }

        /**
         * 设置 ObsBucket 配置项。
         *
         * @param obsBucket 入参 {@code obsBucket}
         */
        public void setObsBucket(String obsBucket) {
            this.obsBucket = obsBucket;
        }

        /**
         * 读取 ObsAccessKey 配置项。
         *
         * @return 处理结果或查询结果
         */
        public String getObsAccessKey() {
            return obsAccessKey;
        }

        /**
         * 设置 ObsAccessKey 配置项。
         *
         * @param obsAccessKey 入参 {@code obsAccessKey}
         */
        public void setObsAccessKey(String obsAccessKey) {
            this.obsAccessKey = obsAccessKey;
        }

        /**
         * 读取 ObsSecretKey 配置项。
         *
         * @return 处理结果或查询结果
         */
        public String getObsSecretKey() {
            return obsSecretKey;
        }

        /**
         * 设置 ObsSecretKey 配置项。
         *
         * @param obsSecretKey 入参 {@code obsSecretKey}
         */
        public void setObsSecretKey(String obsSecretKey) {
            this.obsSecretKey = obsSecretKey;
        }

        /**
         * 读取 ObsConnectionTimeoutMs 配置项。
         *
         * @return 处理结果或查询结果
         */
        public long getObsConnectionTimeoutMs() {
            return obsConnectionTimeoutMs;
        }

        /**
         * 设置 ObsConnectionTimeoutMs 配置项。
         *
         * @param obsConnectionTimeoutMs 入参 {@code obsConnectionTimeoutMs}
         */
        public void setObsConnectionTimeoutMs(long obsConnectionTimeoutMs) {
            this.obsConnectionTimeoutMs = obsConnectionTimeoutMs;
        }

        /**
         * 读取 ObsSocketTimeoutMs 配置项。
         *
         * @return 处理结果或查询结果
         */
        public long getObsSocketTimeoutMs() {
            return obsSocketTimeoutMs;
        }

        /**
         * 设置 ObsSocketTimeoutMs 配置项。
         *
         * @param obsSocketTimeoutMs 入参 {@code obsSocketTimeoutMs}
         */
        public void setObsSocketTimeoutMs(long obsSocketTimeoutMs) {
            this.obsSocketTimeoutMs = obsSocketTimeoutMs;
        }
    }
}
