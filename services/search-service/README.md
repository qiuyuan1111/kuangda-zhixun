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
