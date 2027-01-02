# search-service（模块 C：智能查询与推荐）

- 技术栈：Java / Spring Boot
- 端口：8083
- 接口契约：`contracts/openapi/module-c.yaml`
- 数据库：`database/search/migration/`（`campus_search`）
- 公共契约：`contracts/common/`、`contracts/asyncapi/`

职责边界：投影、候选查询、四态可用性计数、潮汐、配额与推荐凭证、Agent/ASR 适配；严格按 `module-c.yaml` 与组内冻结潮汐/TTL 口径实现。详细设计文档由组长在组内另行分发，不在本仓库。

编码前先读根目录 `AGENTS.md`。AI 只可修改本目录和经确认的 `database/search/` 新迁移。

## 查询缓存（US-C-002 / IF-C-01）

- 热点查询缓存：以（日期、时段、教学楼）为键，缓存资格过滤与逐座评估后的候选基线；`minFree` / `sort` / `page` / `pageSize` 在基线上每次重新派生，筛选、排序、翻页联动刷新不重复访问 A/B/E。
- 分层有效期：查询日期为当日的近实时缓存 60 秒（`campus.search.cache.hot-near-ttl-seconds`），未来日期的同日远期缓存 900 秒（`campus.search.cache.hot-far-ttl-seconds`）；“当日”按校园时区 `Asia/Shanghai` 判定。
- 仅当候选基线非空、全部候选为 `FRESH` 且可推荐空座已知时才写入热点缓存；空结果、降级、未知、监测过期结果不缓存，空候选即使命中也不作为有效热点基线。
- 热点缓存不得放大 A/B/E 只读投影有效期：命中时校验基线中 A 资格快照、B 监测帧、E 限制快照的实际获取时间分别仍在 `eligibility-ttl-seconds`（默认 5s）、`monitor-ttl-seconds`（默认 2s）、`restriction-ttl-seconds`（默认 2s）内，并继续按监测有效时限（`monitor.fresh-threshold-seconds`）校验候选采集时间；任一超期即失效重算，A 资格/临时关闭/unavailableScopes 与 E 暂停推荐变更在对应投影 TTL 内生效。
- 缓存是进程内事件，不落库、不延长 A 资格、E 限制或 B 监测的有效期；多实例各自独立。

## 可推荐空座与监测时效（US-C-003 / IF-C-01）

- 可推荐空座数 `recommendableFree` 逐座统计：仅计入 B 有效（`valid=true`）且状态为 `AVAILABLE`、且 E 限制快照中未标记暂停推荐（`restricted=true`）的座位；`OCCUPIED`、`RESERVED_BY_ITEM`、`UNKNOWN`、无效座位、被 E 暂停的座位均不计入。
- 统一有效期 T 默认 90 秒（`campus.search.monitor.fresh-threshold-seconds`）：状态年龄 = 当前时间 − 最近有效 `captureTime`。`age < 0`（时钟回拨）或 `age > T` 即失效；`age == T` 仍视为有效（`FRESH`）。
- `stale` 三态与展示口径：
  - `FRESH`：`recommendableFree` 为非负整数，`latestCaptureTime` 为最近有效采集时刻；
  - `EXPIRED`：监测超龄、帧为空或全部座位无效，`recommendableFree=null`，保留原 `latestCaptureTime` 供展示“已过期”；
  - `UNKNOWN`：无监测快照、B 不可读、全部有效座位状态未知、E 不可读或 E 布局版本与 B 帧不一致，`recommendableFree=null`；有采集时刻时保留原值。
- 未知与过期不折算为 0；`minFree > 0` 时 `null` 按不满足筛选处理。读取旧快照不刷新采集时间，缓存不延长资格与监测有效期。

## 候选排序与排序依据标注（US-C-006 / IF-C-01）

- `sort` 取值与 `contracts/openapi/module-c.yaml` 一致：`FREE_DESC`（缺省）按 `recommendableFree` 降序，未知（`null`）置末，并列按 `building` 升序 → `roomNo` 升序 → `roomId` 升序；`LOCATION_ASC` 按 `building` 升序 → `floor` 数值升序 → `roomNo` 升序 → `roomId` 升序，空座数不参与排序。非枚举值返回 `40001`。
- 执行顺序：先按 `minFree` 过滤，再排序，最后分页；每页顺序与全量顺序一致，同一快照与条件结果可复现，筛选与排序互不混淆。
- 排序依据标注：响应数据级 `data.sortRule` 与每个列表项 `items[].sortRule` 均回显本次 `sort` 对应的规则文案（含并列与未知值处理说明），供前端在界面标注当前排序依据：
  - `FREE_DESC`：`可推荐空座数降序；并列按教学楼编码、房间号升序；未知置末`
  - `LOCATION_ASC`：`教学楼编码、楼层、房间号升序`
- 排序为纯计算（`CandidateSortPolicy`），不写回监测状态，不改变 `eligibility` / `stale` / `latestCaptureTime`；前端界面标注展示由前端读取 `sortRule` 实现（本仓库无前端代码，未执行）。

## 普通话语音转写（FR-C-010 / IF-C-03）

- 接口：`POST /api/v1/search/asr`（`multipart/form-data`，`audio` 分片，`Idempotency-Key` 必填，仅 `STUDENT`），按 `module-c.yaml` 返回 `{text, confidence, durationMs}`；**只做转写与回显，不自动发起寻座、不调用槽位解析**。学生确认/修改后的文本再以 `message` 调用 IF-C-02，与直接文字输入走同一链路。
- 音频边界：16 kHz、单声道、PCM WAV（8/16/24/32 bit），解码后时长 1~10000 ms；空文件、不可解码、非 WAV/PCM、采样率/声道不符、超过 10 s 统一返回 40001。上传硬上限 `campus.search.asr.max-audio-bytes`（默认 1 MiB，仅防护）。
- 适配器解耦（NFR-C-012）：业务层依赖 `domain.port.AsrPort`，默认 `HttpAsrAdapter`（`campus.search.asr.provider=http`）以 multipart `audio` 调用配置的 ASR 统一响应服务；替换引擎只需提供新的 `AsrPort` Bean 并切换配置，不改 Controller/Service/IF-C-02。地址为空、超时、非 2xx、响应非法均映射为 50301，前端回退文字输入/普通筛选；`api-key` 仅由环境变量注入，不写入主配置或日志。
- 讯飞适配器（`campus.search.asr.provider=iflytek`，`IflytekAsrAdapter`）：`base-url` 默认 `wss://iat-api.xfyun.cn/v2/iat`，`app-id/api-key/api-secret` 仅由环境变量注入；仅接受 16 kHz 单声道 16-bit PCM WAV（其余位深/声道/采样率按 40001 拒绝）。连接等待下限 1500 ms，转写整体 deadline 取 `max(2000, request-timeout-ms, min(20000, durationMs + 3000))` ms；每帧发送按剩余 deadline 等待，超时、连接失败、协议错误、非零错误码及提前关闭（未收到 `data.status=2`，即使已有部分文本）均映射为 50301，不返回部分文本。讯飞 IAT 结果不返回置信度，当前 `confidence` 使用保守默认值 `0.90`（与 `confidence-warning-threshold=0.60` 的关系待设计确认）。当前真实讯飞 TEST 环境联调未执行，仅通过本地 WebSocket 桩验证鉴权 URL/签名、请求帧与关闭/超时分支。
- 幂等与审计：键为 `operatorId|Idempotency-Key`，摘要为音频字节 SHA-256；同键同音频重放原结果不重复调用 ASR，同键不同音频返回 40901；结果缓存复用有界 TTL 缓存 `ProjectionCacheFactory/TtlCache`（`campus.search.asr.idempotency-ttl-seconds` 默认 600 s，`campus.search.asr.idempotency-max-entries` 默认 1024，超限时清理过期条目/整体淘汰保证内存有界；当前为进程内单实例缓存，持久化与多实例一致性方案待组长确认）。音频与转写文本不落库、不写日志原文，仅记录 traceId、时长、置信度与结果码。
- 语义解析熔断（IF-C-02 / C-13 / TASK-71319794）：连续 LLM 超时/不可用达到 `campus.search.agent.parse-circuit-failure-threshold`（默认 3）后打开熔断，在 `parse-circuit-open-ms`（默认 30000 ms）冷却窗口内直接快速回退原失败原因；冷却结束后仅放行一个半开探测，成功关闭熔断，失败（超时/不可用/普通解析异常/解析线程池拒绝提交）重新打开冷却窗口并保证归还探测槽位。普通解析异常不触发熔断；每次打开/关闭推进代次并随放行凭证校验，熔断前已在途的旧请求成功/失败回调不会提前关闭熔断或延长冷却窗口。
- OpenAI 兼容槽位解析（`campus.search.agent.provider=deepseek|hy4`，`OpenAiCompatibleIntentParser`）：OpenAI 兼容 `/chat/completions`，`base-url/api-key/model/reasoning-effort` 仅由环境变量注入；Hy4.1 flash 通过本机 WorkBuddy 反向代理接入时配置 `provider=hy4`、`model=hy4.1-flash`、`reasoning-effort=none`（关闭思考，避免思考内容占满 `max_tokens` 且超出 3 秒硬超时）。模型只输出 JSON 槽位，楼栋按上下文枚举校验；模型标记为歧义的槽位先清空再判定 `tide`，并与 deterministic 共用关键词（潮汐/就近/附近/离我近/离我最近/最近的教学楼/到达前）及有效潮汐槽位兜底；非 JSON 或上游异常统一抛 `IntentParserUnavailableException`（50301 来源，计入熔断失败）。

## 统一业务 Agent 只读工具（C-13 扩展）

- 意图范围：`AgentIntent` 区分普通寻座 `SEARCH` 与四类只读信息查询：`OPEN_RULE`（开放规则/作息时间）、`ROOM_INFO`（教学楼/楼栋与教室清单）、`ROOM_STATUS`（单间教室实时状态），普通寻座语义保持不变；非 `SEARCH` 意图不会进入潮汐分支，也不会触发缺槽追问。
- 只读工具白名单：`AgentReadOnlyToolRegistry` 仅注册 `room_search`、`nearby_tide`、`building_dir`、`opening_rule`、`room_eligible`、`room_status`、`restriction` 七项只读工具；工具名由服务端按解析意图选择，模型只解析槽位，不能指定工具名、参数类型不符或未注册工具统一 40301 拒绝且零上游调用。
- 安全与回复：`AgentSafetyPolicy` 在解析前拦截写意图、提示注入、越权/管理员指令、SQL/命令执行及报告/工单/公告/名单等导出写入类请求；`AgentReplyTemplates` 只把只读工具返回值渲染为自然语言，空数据/过期/限制快照不可用时不折算为 0、不编造数值；上游不可用时以既有 `fallback` 事件降级并写审计，不改变冻结 SSE 事件类型。
- 解析器：`DeterministicIntentParser` 与 `OpenAiCompatibleIntentParser` 同步支持四类意图及房间号抽取；OpenAI 兼容提示词约束非 `SEARCH` 时 `tide=false`，模型缺失/非法意图回落 `SEARCH`。

## 楼栋地理配置与离线耗时矩阵（C-08 / FR-C-011）

- 楼栋清单：经 `ResourceQueryPort.listBuildings` 调用 A `GET /api/v1/resource/buildings`（IF-A-12，默认仅启用楼栋 `buildingId/buildingName/buildingType`）；C 不自建楼栋、楼层或教室数据。
- 坐标取得：C 按 A 给出的 `buildingName` 调用高德地理编码（GCJ-02）；`campus.search.geo.manual-coordinates`（`buildingId -> "lng,lat"`）用于解析不到或明显偏移时的人工校正，优先级高于地理编码。地理编码失败/超时/配额耗尽时坐标记为缺失（`GeoSource.MISSING`），不以默认值补齐；若上一版矩阵已有该楼有效坐标，则保留上一版坐标，避免高德短暂失败导致整图退化。可选 `geocode-city`/`geocode-city-limit`/`geocode-address-prefix` 限定城市与地址前缀，降低通用楼名命中校外坐标风险；`AmapGeoAdapter` 复用按超时配置缓存的 `RestClient`。
- 离线耗时矩阵：`TravelTimeMatrixPrecomputer` 每日夜间（默认 `0 30 3 * * *`，`Asia/Shanghai`）重算，按坐标齐全的楼栋两两计算 `WALK`/`RIDE` 路径耗时（秒）；路径未覆盖、配额耗尽或超时时回退直线距离估算（`GeoDistancePolicy`，速度可配 `walk/ride-speed-meters-per-minute`）并标记 `TravelTimeSource.STRAIGHT_LINE`。预计算完成后原子替换内存快照（`TravelTimeMatrixStore`）；上游楼栋失败/空清单/地理禁用保留上一版，若上一版存在有效 `ROUTE` 跨楼耗时而本轮所有跨楼路径均降级为 `STRAIGHT_LINE`，保留上一版矩阵不覆盖。
- 配置：`campus.search.geo.*`（环境变量 `AMAP_WEB_KEY` 仅外部注入，不写主配置/日志；`AMAP_API_BASE_URL` 可指向测试桩；`GEO_PRECOMPUTE_ON_STARTUP=false` 默认仅定时重算）。高德密钥仅服务端持有，日志不输出密钥、完整请求 URL 或坐标敏感信息。
- 当前运行时矩阵为进程内快照（未引入数据库/Redis 依赖）；`database/search/migration/V20261215_001__init_search.sql` 中 `building_geo_config` 供后续持久化使用，本轮不直接访问数据库。

## 两级就近检索（C-08 / IF-C-04）

- 接口：`GET /api/v1/search/nearby`，仅 `STUDENT`；参数 `fromBuilding`、`arriveAt`（可选，ISO 8601 带时区，早于当前时刻返回 40001）、`travelMode`（可选 `WALK`/`RIDE`）、`sameBuildingOnly`（默认 `false`）、`anonymousSessionId`。`fromBuilding` 经 A IF-A-12 楼栋清单校验，不存在返回 40401。
- 楼级定楼（S1）：起点须在 A 楼栋清单；目标仅比较 A 类型为 `TEACHING` 的启用楼栋。可达代价优先读本地耗时矩阵（矩阵须在 `campus.search.nearby.matrix-max-age-hours` 默认 24h 内），未超时标记 `pathSource=MATRIX`；矩阵缺失/超龄按直线距离×1.25（`detour-factor`）估算并标记 `FALLBACK`，缺坐标时 `degradeReason` 含 `NO_COORD`。`travelMode` 缺省取步行/骑行较短耗时参与比较并同时返回两项；指定单一方式时只按该方式排序。在线查询只读快照，绝不调用高德。
- 两级与顺延：默认只尝试最近 1 栋；该楼经 A IF-A-01 与到达时刻 A IF-A-02 双重复核均无 `AVAILABLE` 教室时，按可达代价顺延，最多尝试 `campus.search.nearby.max-target-buildings`（默认 2）栋；第二栋仍无候选返回 `items=[]`、`targetBuildings` 为已尝试楼栋。`sameBuildingOnly=true` 时跳过楼级比较，`targetBuildings` 仅含起点楼。A IF-A-01 的 `unavailableScopes` 按 `(buildingId, venueCategory, date, periodPair)` 精确匹配：仅剔除该 `venueCategory` 失败范围的教室（`EligibilityPolicy`）；只有目标楼栋在快照中的全部 `venueCategory` 均落入失败范围（或该楼无任何教室记录）时，才整楼判定“当前不可用”、不再尝试后续楼栋并原样透传 `unavailableScopes`；仅部分 `venueCategory` 失败时其余可用教室照常进入候选。
- 到达时刻与楼内排序（S2）：`arriveAt` 缺省为当前时刻（未明确到达时刻时不以步行/骑行耗时自动推进预测时刻）；按 A IF-A-11a `doubleSlots` 起止时刻匹配到达时刻所属双节段（取该双节段首个小节作为 IF-A-02 `slot`），逐间调用 IF-A-02 复核到达时刻资格，仅 `AVAILABLE` 且未临时关闭的教室进入候选；单间 IF-A-02 读取失败时保守剔除该教室，若全部候选均因 IF-A-02 上游不可读而无法复核则返回 50301（不伪装成 200 空候选）。楼内按楼层代价升序 → 可推荐空座数降序（未知置末）→ 到座概率档降序（`HIGH > MEDIUM > LOW > INSUFFICIENT > 未知/null`）→ `roomNo`/`roomId` 升序排序，最多返回 5 间（`max-candidates`），绝不跨楼混排。
- 预测期与降级：`horizon` 按到达时刻与当前时刻差标注 `REALTIME`（≤30 min）/`SAME_DAY`（同日 30 min~4 h）/`OUT_OF_RANGE`（>4 h 或跨日）；`basis` 在近实时且 B 有效实测时标 `MEASURED`，否则历史样本/预测（C-10）按规则标 `FORECAST` 或 `HISTORICAL`。历史样本由 C 消费 B IF-B-01 聚合后写入 C 自有库 `room_tide_daily`，有效日 <10、未知占比 >30% 或可判定座位为 0 时 `seatProbability=INSUFFICIENT`、`freeSeatLow/High=null`、`degradeReason` 含 `NO_SAMPLE`，不以默认值补空；无有效实时监测时 `freeSeatNow=null` 并标注 `NO_LIVE_STATE`。`recommendId` 为本次推荐临时标识，`expiresAt` 近实时 60 s、其他 900 s。
- 配置：`campus.search.nearby.*`（`max-candidates`、`max-target-buildings`、`matrix-max-age-hours`、`tide-rule-version` 默认 `tide-1.0`、`floor-cost-version` 默认 `floor-1.0`、`detour-factor`、`realtime-expires-seconds`、`fresh-day-expires-seconds`）。

## 结果复用、并发一致性与限流降级（C-09 / FR-C-014）

- 结果缓存键：`v2|nearby|from=...|arr=...|mode=...|same=...|tide=...|floor=...|matrix=...|bld=...|elig=...`，显式 `arriveAt` 按 UTC 瞬时值、缺省按 60 s 桶；潮汐规则版本、楼层代价版本、矩阵版本、楼栋快照摘要任一变化都会换键。`elig` 汇总本次前 `max-target-buildings` 栋目标楼各自到达时刻（可能跨入不同 `date/slot`）的 A 资格快照摘要（`snapshotVersion`、教室版本、`unavailableScopes` 全部纳入，按 `date|slot` 排序后整体取 SHA-256），任一目标楼所用资格投影变化都会换键，旧条目不再命中。
- 分层 TTL：近实时结果缓存 60 s（`hot-near-ttl-seconds`）、同日远期 15 min（`hot-far-ttl-seconds`）；另保留同键最近结果与同会话响应快照用于过载回退（`stale-ttl-seconds` 默认 1800 s）。缓存只保存检索结果元数据，Redis key/日志不保存原始匿名会话标识或个人轨迹。
- 并发合并与幂等：同一结果键使用进程内 single-flight，50 并发只重算一次；同匿名会话 + 同请求摘要 + 当前版本向量命中会话快照时，自首次生成起 30 min 滑动窗口内且 `expiresAt`、实时态监测有效时限（采集时刻 + `fresh-threshold-seconds`）均未过期则直接重放原 `recommendId`/`generatedAt`/`expiresAt`，不重复计算（不再按固定 30 min 分桶，避免跨分桶边界重算换发新 `recommendId`）；不同匿名会话共享基础计算结果但各自签发 `recommendId`。单飞 follower 只复用共享的基础结果/过载信号，绝不返回 leader 自己的会话结果，过载时按各自会话快照或同键基础结果独立回退，防止跨匿名会话泄漏。
- 过载回退：全局令牌桶默认 1000 QPS、突发容量 5000（`global-qps`、`global-burst-capacity`）；任一配置 ≤ 0 表示禁用全局限流。令牌耗尽时优先返回当前调用方同会话最近一次同键结果，否则返回同键最近基础结果（基础快照保存首次生成时的 `recommendId` 并在回退时原样保留，不重新签发），外层 `code=0`、`message=当前高峰，已为你展示最近一次结果`，`recommendId/generatedAt/expiresAt` 原样保留且不重新计算；无任何同键缓存时返回 50301 友好提示。单用户 20 次/秒 42901 限流保持不变。
- 当前运行时缓存、single-flight、令牌桶为进程内实现；C-10 潮汐日聚合统计已落 C 自有库 `campus_search.room_tide_daily`（不跨库访问 A/B/E），检索缓存多实例共享与配额台账仍待后续 C-09/C-12 任务；测试已覆盖缓存命中、同会话跨分桶边界幂等、实时态有效时限、目标楼跨时段资格版本失效、同/跨会话 50 并发单飞、过载回退（含不同会话并发不泄漏）与令牌桶 `burst<=0` 禁用。

## 历史潮汐统计（C-10 / IF-B-01）

- 数据来源：按 SRS V4.5 §4.2.6，C 消费 B 的 IF-B-01 事件 `campus.seat.state.published.v1`（消费组 `campus-c-seat_state_published-v1`），不调用 B 的 IF-B-03 历史接口；每个事件经 `SeatStatePublishedParser` 逐字段校验（schemaVersion=1、sourceModule=B、aggregateKey 非空且 ≤256、seats 状态/valid 约束等），非法事件告警丢弃。
- 聚合规则：`captureTime` 按 `Asia/Shanghai` 映射自然日，经 A IF-A-11a 的 `doubleSlots` 窗口匹配教学时段（窗口外丢弃）；逐帧调用 A IF-A-02 确认教室 `AVAILABLE` 且未临时关闭；统计有效帧的 `decidableSeats`、`unknownSeats` 和可推荐 `AVAILABLE` 座位数，按 `room_id + slot + stat_date` 在 `room_tide_daily` 累加（平均后供 `ArrivalSeatPredictor` 读取）；`consumed_event` 按 `eventId` 幂等去重，`room_tide_daily` 与去重写入同一事务。
- 存储：`database/search/migration/V20261227_004__room_tide_daily.sql` 新增 `room_tide_daily` 表（仅保存日聚合计数，不保存座位级明细或个人信息）；`JdbcTideHistoryRepository` 负责读写，部署连接 C 自有 `campus_search`（应用账号沿用 `SEARCH_DB_NAME` / `SEARCH_DB_USER` / `SEARCH_DB_PASSWORD`，数据库端口为 `MYSQL_PORT`；已有库需先执行该迁移脚本）。
- 样本不足降级：真实模式 `campus.search.tide.history.mode=kafka`（默认）。同日同时段有效日 <10、未知占比 >30% 或可判定座位为 0 时保持 `INSUFFICIENT` + `NO_SAMPLE`，不补默认值。
- 测试环境模拟：仅当配置 `campus.search.tide.history.mode=simulated`（环境变量 `TIDE_HISTORY_MODE=simulated`）时启用 `SimulatedTideSamplePort`，按房间/时段确定性生成 10 天模拟样本；对话文案明确追加“当前使用测试环境模拟历史样本，仅用于展示预测，非真实统计”，不写数据库。真实环境不得开启该模式。

## 学生账号、服务端会话与对话记录（C 模块扩展）

- C 模块自有接口（持久化在 `campus_search` 自有库，不跨库访问、不修改共享契约与 `auth/`）：
  - `POST /api/v1/search/student/register`、`POST /api/v1/search/student/login`：校验学号/姓名/密码/头像后创建或登录学生账号，返回 `{token, expiresAt, student}`；
  - `POST /api/v1/search/student/logout`、`GET /api/v1/search/student/me`、`PATCH /api/v1/search/student/profile`：退出、恢复登录态、修改姓名与头像；
  - `GET/PUT /api/v1/search/student/chat-history`、`POST /api/v1/search/student/chat-history/clear`：读取、保存、清空该学生最近最多 80 条对话记录。
- 鉴权方式：网关 Bearer 令牌沿用现有角色校验（仅 `STUDENT`）；学生登录态通过请求头 `X-Student-Session` 传递随机 256 位令牌。服务端只保存令牌 SHA-256 摘要（`student_session` 表），有效期默认 30 天（`campus.search.student.session-ttl-days`），退出登录立即吊销当前会话。
- 安全与存储：密码使用 BCrypt（成本 12，随机盐）哈希后存 `student_account`，不保存明文；同一学号 15 分钟内连续登录失败 5 次后锁定 15 分钟；学生端令牌仅保存在页面内存中，不写入 `localStorage`；头像支持 8 个预设标识或 ≤1MB 的 PNG/JPG/WEBP/GIF `data:image` 图片；对话记录按账号保存一条快照在 `student_chat_history`，接口不返回密码哈希，日志不输出密码、令牌或头像。
- 幂等：学生账号注册、登录、退出、修改资料以及对话记录保存/清空等写接口均要求 `Idempotency-Key` 请求头；字段统一使用 `DATETIME(3)`。
- 迁移：`database/search/migration/V20261227_005__student_account_and_chat_history.sql` 新增 `student_account`、`student_session`、`student_chat_history` 三张表（已有库需先执行该脚本）。
