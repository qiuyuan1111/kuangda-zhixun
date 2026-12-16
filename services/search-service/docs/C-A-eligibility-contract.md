# C-A 接口契约：模块 A 二态开放清单与关闭状态接入（TASK-71302929 / US-C-001）

- CodeArts Task：TASK-71302929
- 关联 Issue：#135
- 关联需求：FR-C-001、FR-C-004（SRS V4.3）；约束 SYS-BR-01、SYS-BR-02、SYS-BR-07
- 冻结基线：`contracts/openapi/module-a.yaml`（V0.2，IF-A-01 / IF-A-02）、`contracts/openapi/module-c.yaml`（V0.2，IF-C-01）、`contracts/asyncapi/asyncapi.yaml` + `contracts/asyncapi/schemas/room_eligibility_changed.json`
- 说明：本仓库不存放组内设计文档；本文档是本次任务的 C-A 接口契约交付物，仅做“契约到实现”的映射与判定口径落地，不改动 `contracts/` 与 `database/` 冻结基线。

## 1. 口径总览

1. 模块 A 对教室自习资格只输出**严格二态**：`AVAILABLE` / `UNAVAILABLE`，原因码为 6 类：`NO_NOTICE`、`EXPIRED`、`DISABLED`、`CLOSED`、`NOT_LISTED`、`SOURCE_UNAVAILABLE`（`AVAILABLE` 时 `reason` 固定 `null`）。
2. 模块 C 不解析公告、不推断上课状态、不自行判定资格；只读取 A 的资格结果（IF-A-01 清单 / IF-A-02 单间 / IF-A-05 事件回查）。
3. A 的 `temporarilyClosed=true` 一律按 `UNAVAILABLE` 处理（A 已给出对应 `reason=CLOSED`）；C 侧不引入第三态。
4. A 的 `unavailableScopes`（范围级来源失败）**原样透传**到 IF-C-01 响应的 `unavailableScopes`，C 不对该范围做“未确认/关闭”的推测。

## 2. 上游接口（模块 A，只读）

### 2.1 IF-A-01 开放资格清单查询

`GET /api/v1/resource/rooms?date=&slot=&building=&page=&pageSize=`

- 调用身份：服务身份（模块 C `SERVICE_C`，见 IF-A-01 `x-allowed-principals`：B/C/D/E 服务身份与资源管理员）。
- 请求参数：`date`（必填，`YYYY-MM-DD`）、`slot`（必填，单节 `S1~S12` 或双节段 `1-2~9-10`，单节自动映射所属双节段）、`building`（可选，`buildingId`，禁止按名称猜测）、`page`、`pageSize`（≥1，≤100）、`X-Trace-Id`（调用方生成，透传）。
- 响应 `data`：`items[]`（`RoomEligibilityItem`，含 `UNAVAILABLE` 条目）、`unavailableScopes[]`（`UnavailableScopeItem`）、`snapshotVersion`、`page`、`pageSize`、`total`。

`RoomEligibilityItem`（全字段 required，`additionalProperties: false`）：

| 字段 | 类型/约束 | 含义 | C 侧用途 |
| --- | --- | --- | --- |
| `roomId` | string ≤64，例 `B2-A302` | 教室唯一标识（A 主数据） | 直接作为 IF-C-01 `items[].roomId` |
| `buildingId` | string ≤16，例 `B2` | 教学楼编码 | 映射为 `items[].building`；也用于请求 `building` 参数校验 |
| `buildingName` | string ≤64，例 `博学楼2号楼` | 教学楼名称 | 不进入 IF-C-01 出参（仅日志/追踪可选） |
| `floor` | integer，例 3 | 楼层 | 直接映射 `items[].floor` |
| `roomNo` | string ≤32，例 `A302` | 房间号 | 映射为 `items[].roomNo`；C 契约上限 16，见 §6 待确认 |
| `venueCategory` | string ≤32，例 `公用多媒体` | 场地类别 | 不进入 IF-C-01 出参（C 当前响应无此字段） |
| `eligibility` | `AVAILABLE` \| `UNAVAILABLE` | 二态资格 | `UNAVAILABLE` 的条目在过滤阶段被剔除；`AVAILABLE` 保留 |
| `reason` | 6 类原因码 \| `null` | 不可用原因（可用时 null） | 仅用于内部审计/日志；**不透出**给 IF-C-01（学生端禁止第三态） |
| `temporarilyClosed` | boolean | 临时关闭标记 | `true` 即按不可用处理（与 A 结论一致），不透出 |
| `noticeVersion` | string ≤36 \| `null` | 公告版本 | 内部审计；不作为 C 响应字段 |
| `ruleVersion` | string ≤24 | 规则版本 | 内部审计，事件去重/版本比较使用 |
| `validFrom` / `validTo` | date-time \| `null` | 规则/公告有效期 | 可用于失效时间计算（与 T 无关） |

### 2.2 IF-A-02 单间资格查询

`GET /api/v1/resource/rooms/{roomId}/eligibility?date=&slot=`

- 响应 `RoomEligibilityDetail`（全字段 required）：`roomId`、`date`、`slot`、`periodPair`、`eligibility`、`reason`、`noticeVersion`、`ruleVersion`、`validFrom`、`validTo`。
- 用于单间刷新（如推荐结果落地前、或 IF-A-05 事件回查中的 `scopeType=ROOM`）。

### 2.3 IF-A-05 变更事件（范围回查触发）

- Topic：`campus.room.eligibility.changed.v1`，生产者 A，消费者 B/C/D，分区键 `scopeKey`，C 消费组 `campus-c-room_eligibility_changed-v1`，DLT `campus.room.eligibility.changed.v1.dlt.C`。
- 载荷 `room_eligibility_changed.json`：`scopeKey`、`scopeType`（`BUILDING|ROOM|NOTICE|SOURCE|RULE`）、`version`、`effectiveAt`、`reason`；条件字段：`BUILDING→buildingId`、`ROOM→roomId`、`NOTICE/SOURCE→date,slot,scope`、`RULE→ruleVersion`。
- C 侧处理：不直接信任事件携带的资格结论，按范围回查 IF-A-01 / IF-A-02，刷新只读投影；消费写入 `consumed_event`（`event_type=room.eligibility.changed`、`source_service=A`，唯一键 `(event_type, source_service, business_key, business_version, occurred_at)` 去重）。过期/乱序版本不覆盖更新版本；冲突记录 `search_audit_log.event_type=EVENT_CONFLICT`，失败记录 `SYNC_FAILED`。

## 3. 候选查询契约（IF-C-01，下游输入）

`GET /api/v1/search/rooms`，允许主体：`STUDENT`，只读。

### 3.1 入参映射

| 查询参数 | 约束 | 内部处理 |
| --- | --- | --- |
| `date` | 必填，`format: date` | 校验为校园当地时区开放周内日期；否则 `40001` |
| `slot` | 必填，`^S([1-9]\|1[0-2])$` | 单节映射到所属双节段（与 A 相同口径）后读取该双节段的整段清单（BR-A-015），不得复用其他时段公告 |
| `building` | 可选，1..16 | 按 `buildingId` 精确过滤；不存在或停用 → `40401`；禁止按名称模糊匹配 |
| `minFree` | integer 0..200，默认 0 | `0` 不筛选；`≥1` 等价“有空座”；`recommendableFree=null`（未知）按不满足处理 |
| `sort` | `FREE_DESC`（默认）\| `LOCATION_ASC` | 见 §4.2 排序顺序 |
| `page` | ≥1，默认 1 | 在过滤+排序后的集合上分页 |
| `pageSize` | 1..100，默认 20 | 同上 |
| `X-Trace-Id` | uuid，可选 | 透传到上游 A/B/E 调用与审计 |

### 3.2 过滤顺序（判定码）

按以下顺序依次执行，任一步不通过即剔除/归类，不产生第三态：

1. **参数校验**：`date`/`slot`/`minFree`/`sort`/`page`/`pageSize` 非法 → `40001`；随后 `building` 归属校验 → 不在 A 楼栋清单 → `40401`。
2. **A 资格读取**：取 IF-A-01 中该 `date`+`slot`（双节段）的清单；`eligibility != AVAILABLE` 的条目一律剔除（包括 `reason=NO_NOTICE/EXPIRED/DISABLED/CLOSED/NOT_LISTED`，以及 `temporarilyClosed=true`）；`SOURCE_UNAVAILABLE` 范围不生成条目，而是进入 `unavailableScopes` 原样透传。
3. **范围级不可用**：命中 A `unavailableScopes` 的范围，不猜测其下教室，只返回 `unavailableScopes`；其余范围正常展示。
4. **B 监测与推荐空座**：仅对通过的 `AVAILABLE` 条目计算 `recommendableFree`；可推荐空座 = B 四态中“可用”且 ≤T 未过期、且未被 E 暂停推荐的座位数；无有效监测 / 超 T / 布局版本不一致 → `recommendableFree=null`（禁止以 0 代替，BR-C-003），同时条目保留并携带 `stale` 标注（`FRESH|EXPIRED|UNKNOWN`）。
5. **`minFree` 筛选**：`minFree≥1` 时，`recommendableFree=null` 的条目视为不满足（剔除）；`minFree=0` 保留全部。
6. **排序**（§4.2）→ **分页** → 组装 `RoomListData`。

上游单侧失败降级：A/B/E 投影任一侧不可读但其余可读时返回 `200` 并在 `unavailableScopes` 或 `stale` 中标注；A/B/E 投影均不可读且无缓存 → `50301`。

## 4. 出参字段映射（IF-C-01 `RoomItem`，全字段 required）

| IF-C-01 字段 | 类型/约束 | 来源/计算 |
| --- | --- | --- |
| `roomId` | string 1..64 | A `RoomEligibilityItem.roomId` |
| `building` | string 1..64 | A `buildingId`（评审项 R-01：命名差异以 C 契约为准） |
| `floor` | integer ≥1 | A `floor` |
| `roomNo` | string 1..16 | A `roomNo`（截断/校验口径见 §6） |
| `eligibility` | `AVAILABLE` | 仅 `AVAILABLE` 条目进入 `items`；`UNAVAILABLE` 已在过滤阶段剔除 |
| `noticeSlot` | string 1..32 | 由 A 公告适用时段映射（双节段口径，`periodPair` 形式如 `S3-S4` 或 `3-4`，见 §6 R-02） |
| `recommendableFree` | integer ≥0 \| `null` | §3.2 第 4 步；未知为 `null` |
| `latestCaptureTime` | date-time \| `null` | B 有效座位状态的最新采集时间（与 D 同源 BR-D-003）；无有效记录为 `null` |
| `stale` | `FRESH` \| `EXPIRED` \| `UNKNOWN` | 快照年龄 ≤T 且无失效信号 → `FRESH`；过期或有失效信号 → `EXPIRED`；无有效监测 → `UNKNOWN` |
| `sortRule` | string 1..200 | 本次查询统一排序规则说明，与请求 `sort` 一致 |

顶层 `RoomListData`：`items[]`、`page`、`pageSize`、`total`、`sortRule`、`unavailableScopes[]`（与 A `UnavailableScopeItem` 字段完全一致：`campus`≤32、`buildingId`≤16、`venueCategory`≤32、`date`、`periodPair`≤16、`reason=SOURCE_UNAVAILABLE`）。

无候选时：`items=[]`、`total=0`，HTTP `200`。

### 4.1 判定码对照

| 场景 | C 侧表现 | 判定依据 |
| --- | --- | --- |
| A 可用 + B 有效未超 T + E 未暂停 | 进入 `items`，`eligibility=AVAILABLE`，`stale=FRESH`，`recommendableFree`=整数 | FR-C-001/003 |
| A 可用 + B 无有效监测 / 超 T / 布局版本不一致 | 进入 `items`，`recommendableFree=null`，`stale=EXPIRED|UNKNOWN`，参与筛选时按不满足处理 | FR-C-004、BR-C-003 |
| A 不可用（`NO_NOTICE/EXPIRED/DISABLED/CLOSED/NOT_LISTED`）或 `temporarilyClosed=true` | 剔除，不出现且不显示“未确认/有课” | FR-C-001/004 |
| A 范围级 `SOURCE_UNAVAILABLE` | 条目不入 `items`；`unavailableScopes` 原样透传 | IF-C-01 描述 |
| A 与 B 冲突 | 以 A 为准 | FR-C-004 |

### 4.2 排序顺序

- `FREE_DESC`：`recommendableFree` 降序；`null`（未知）置末；并列按教学楼编码升序、房间号升序。
- `LOCATION_ASC`：教学楼编码、楼层、房间号升序。

## 5. 异常码清单（IF-C-01）

| HTTP | code | 触发条件 |
| --- | --- | --- |
| 200 | 0 | 查询成功（含空结果、单侧降级标注） |
| 400 | 40001 | `date` 非法或不在开放周、`slot` 不匹配 `^S([1-9]\|1[0-2])$`、`minFree` 越界、`sort` 非枚举、`page<1`、`pageSize>100` |
| 401 | 40101 | 未登录或令牌无效 |
| 403 | 40301 | 非 `STUDENT` 角色越权 |
| 404 | 40401 | `building` 不在 A 楼栋清单或已停用 |
| 409 | 40901 | 保留（IF-C-01 不主动返回） |
| 429 | 42901 | 单用户默认 20 次/秒限流 |
| 500 | 50001 | 内部错误 |
| 503 | 50301 | A/B/E 投影均不可读且无缓存可用（单侧失败应 200 并标注） |

错误响应体遵循 `contracts/common/response.schema.json`，统一错误码表见 `contracts/common/errors.csv`。

## 6. 待组长确认的问题

1. **`roomNo` 长度口径冲突**：A `RoomEligibilityItem.roomNo` 上限 32，C `RoomItem.roomNo` 上限 16。当前实现约定：超出 16 视为 A 主数据异常并记录审计、该条目不进入 `items`（不截断，避免展示错误房号）；需确认是否改用截断或调整契约（契约冻结中，C 不得自行修改）。
2. **R-01 命名差异**：A 的 `buildingId` 在 C 出参命名为 `building`；C 入参 `building` 按 `buildingId` 解释（已按冻结契约执行）。
3. **R-02 `noticeSlot` 来源**：C `RoomItem.noticeSlot` 为 V0.2 补充字段（SRS IF-C-01 未列），需确认其取值格式（`S3-S4` 还是 `3-4`）以及与 A 公告适用时段的映射规则。
4. **临时关闭与 `reason=CLOSED` 的一致性**：A 契约同时存在 `temporarilyClosed` 布尔与 `reason=CLOSED`；当前约定二者任一成立即按不可用剔除，需确认 A 侧是否保证二者同时为真。
5. **A 调用身份**：IF-A-01 允许 B/C/D/E 服务身份与资源管理员；C 需确认服务间鉴权方式（SERVICE_C 令牌/内部网关口径）。
6. **有效监测阈值 T**：C 侧“超 T”沿用 FR-C-003 默认 90 秒（Q-C-06 待评审），本任务不定义新阈值。

## 7. 验证记录

- 本次为契约/设计交付，未新增或修改 Java 代码，未新增数据库迁移；`mvn test` 未执行（`services/search-service/` 尚无 `pom.xml`）。
- 已完成静态核对：`contracts/openapi/module-a.yaml`（IF-A-01/02、RoomEligibilityItem、UnavailableScopeItem、EligibilityEnum、IneligibleReasonEnum）、`contracts/openapi/module-c.yaml`（IF-C-01、RoomItem、UnavailableScope、RoomListData、错误码）、`contracts/common/errors.csv`、`contracts/asyncapi/asyncapi.yaml`、`contracts/asyncapi/schemas/room_eligibility_changed.json`、`contracts/asyncapi/topics.csv`、`database/search/migration/V20261215_001__init_search.sql`、`V20261215_002__event_and_audit.sql`。
- 标注“未执行”：所有运行时测试（API-C-T008、API-C-T009 等）尚未执行。
