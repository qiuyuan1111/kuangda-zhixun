# seatmap-service（模块 D：座位分布与数字孪生）

- 技术栈：Java 21 / Spring Boot，前端采用 Vue 3 / TypeScript / Vite
- 端口：8084
- 接口契约：`contracts/openapi/module-d.yaml`
- 数据库：`database/seatmap/migration/`（`campus_seatmap`）
- 公共契约：`contracts/common/`、`contracts/asyncapi/`

职责边界：布局投影、四态归约与 SSE、座位图查询、反馈上下文令牌 AEAD、历史回放；SSE 使用 Fetch+Bearer、断线重取快照。详细设计文档由组长在组内另行分发，不在本仓库。

编码前先读根目录 `AGENTS.md` 和 [前端说明](../../frontend/README.md)。D 的页面位于 [frontend/src/modules/d/](../../frontend/src/modules/d/)，后端位于本目录。公共外壳、网关与冻结契约由项目统一维护。

## D 前端与 M2 验收（2026-12-27）

| 入口 | 角色 | 使用方式 |
| --- | --- | --- |
| [博学楼导览](../../frontend/src/modules/d/views/BoxueView.vue) `/boxue` | 学生 | 在南湖校区俯视示意图点选博一至博五。按日期、节次调用 C 的 IF-C-01，展示公告开放教室，可按楼层和“仅看有空座”筛选。默认博二。 |
| [UI-21](../../frontend/src/modules/d/views/SeatMapView.vue) `/rooms/:roomId` | 学生 | IF-D-01 返回教室位置、公告时段 `noticeSlot`、来源与采集时间。位置缺项逐项显示“未提供”。空快照提示暂无座位数据，停止发起订阅。正常加载后由 IF-D-02 更新，断线重取快照，换版清除选择，闭室清图。 |
| [UI-22](../../frontend/src/modules/d/views/ReplayView.vue) `/admin/seatmap/replay` | 监测、治理管理员 | IF-D-03 按教室、带时区的时点读取，只读显示“历史回放（非当前状态）”及布局版本。普通部署支持输入时点，本地回放启动器支持按索引切帧。回放不订阅实时流，不提供反馈入口。 |

- [楼栋示意图](../../frontend/src/modules/d/views/BoxueMap.vue) 按南湖校区参考图绘制，B1 至 B5 与台账编号对应。图形仅示相对位置，不提供测距或导航。楼层取自查询结果。已开放与有可推荐空座分开判断，过期或未知不记作零。切楼会取消旧请求，教室列表每 30 秒在前台刷新。
- [教室卡片](../../frontend/src/modules/d/views/BoxueRoomCard.vue) 沿用 C 的“可自习 / 已过期 / 待确认”。空座比例为可推荐空座数除以总座位数。只有新鲜且计数有效的卡片可以进入座位图。零空座显示 0，未知或过期显示“—”。更新时间取 C 返回的采集时间，按北京时间显示，缺失时显示“暂无更新时间”。
- 总座位数优先取本地启动器台账。IF-C-01 未提供容量，普通部署在卡片进入视口时通过学生有权读取的 IF-D-01 快照取座位总数，仅保留数量。切换条件移除卡片时取消请求，不建立实时订阅。容量缺失或小于可推荐空座数时，卡片显示“总座位数未知”。分子或分母未知时仅显示斜纹底条。
- [座位图](../../frontend/src/modules/d/views/SeatMapSvg.vue) 沿用项目绿色主题。实时座位图、图例和回放共用[对勾、人形、书包、问号](../../frontend/src/modules/d/views/SeatIcon.vue)及四态名称。实时图的锁表示 E 暂停推荐，“!”表示限制待核。两者都保留 B 的四态统计，均不计入可推荐空座。状态无法确认时可用数显示“—”。
- 学生点击可推荐空座，再点“手动反馈此座位”，D-API-05 签发上下文，经 IF-D-04 进入 E 反馈页。换版、闭室、选择变更或资格失效时放弃已失效的跳转。C-API-06 跨会话绑定仍待 C 确认，当前按普通详情展示。点图例仅在本页突出同类座位。
- 触控区域最小 44×44 CSS px，座位支持键盘激活。按 25% 逐级缩放（100% 至 200%），以滑动和小图定位查看大教室。窄屏选位后在底部显示操作栏。选择座位不会预留座位。
- 在 `frontend/` 按公共说明安装依赖后执行 `npm run build`、`npm run test -- --run`。移动端调整后构建成功，17 个测试文件共 102 项通过，其中 D 19 项。开发入口为 `npm run dev`，接口需要可用的服务与认证代理。D 服务在本目录执行 `mvn -B -ntp clean verify`，359 项通过（含新增 Agent 只读工具 43 项）。单独运行 `mvn -B -ntp compile com.github.spotbugs:spotbugs-maven-plugin:4.10.5.0:check` 未通过，现有认证实现有 4 条中级可变引用告警，涉及 `SeatMapAuthProperties`、`SeatMapBearerAuthFilter`、`SeatMapPrincipal`。
- M2 原版开发的 [PR #394](https://github.com/qiuyuan1111/kuangda-zhixun/pull/394) 已合入 `develop`，合入提交 `f7d36fd4`。CodeArts 的 Task 71382619、71382620 及 Story 71382617 已按该次合入核实并关闭。新增导览及本次修正需单独评审，未计入上述合入记录。

### 本机补测结果

工作区 `04-测试/` 下分别保存移动端复测（`20261227-d-mobile/移动端预览复测.md`）、卡片与图标（`20261227-d-room-cards/验收记录.md`）及初版导览（`20261227-d-m2/验收记录.md`）的记录。各轮使用的样本和环境见下表，原始证据留在工作区。

| 场景 | 本机结果 | 范围 |
| --- | --- | --- |
| 导览与 UI-21 | 5 栋可点，楼栋热区无重叠。10 间开放教室中 6 间有新鲜观测，逐座核对 728 个 SVG 节点与详情数据的坐标、四态和限制。另 4 间空座数未知。 | 真实服务，B 使用构造观测。第 1 节无开放教室的提示已验证。 |
| 教室卡片 | B204 对应 47 个可推荐空座、共 110 座，进度条占 42.73%。6 间有新鲜观测的教室逐间比对空座数、采集时间和容量。 | 离线演示在博二第 3 节同时显示三态，使用单独的模拟数据。 |
| 移动端与辨识 | Chrome、Edge 共 7 组桌面及模拟视口，宽 320 至 1440 px。四态图标对比度最低 5.52∶1，保存正常、绿色盲模拟和灰度截图。 | 未使用实体手机。 |
| 手机导览复测 | 宽度不超过 680px 时可收起地图，直接切换博一至博五。390×844 首屏可看完整张卡片，收起后可看完博二的三间教室。详情返回保留楼层、空座筛选和地图状态。 | 使用历史缓存的本机预览。6 种浏览器视口均无页面横向溢出，320×740 下实测 137 个座位的最小热区为 44×44 CSS px。 |
| 越权与回放 | 11 次前端路由拒绝，7 次接口返回 HTTP 403 且无页面键、业务数据。两类授权管理员均只读回放 110 座、布局 v1。 | 本机测试认证代理及 B 历史样本。 |
| 反馈与限制 | 进入 E 反馈页 2 次点击。默认类型并填写说明后，第 3 次按钮点击提交成功。核实与修复时可推荐空座 47 → 46 → 47，四态保持 47 / 31 / 16 / 16。 | D、E 服务与 MySQL、Redis、Kafka 在本机隔离联调，未连接生产环境。 |
| 边界与推送 | 100 座固定样例核对坐标、四态、叠锁和待核，验证位置缺失、空数据、失效、恢复、重连、换版、反馈签发期间闭室。 | 浏览器与可控 HTTP/SSE 样例。 |

待组长协调共享 TEST、压测资源、洁净部署与回滚、生产网关认证、Android / iOS Safari 真机及验收签审。上述结果未覆盖云端性能、真实摄像头采样、人工辨识或正式 TestPlan。

## 学生端“智选同行”选座与现场报修 Agent（US-D-011 / AG-01～06）

在 D 学生端 UI-21 页面内接入个人课设的“智选同行”Agent，代码全部位于 `frontend/src/modules/d/`，复用冻结契约，不修改 `contracts/`、数据库迁移、其他模块或公共前端文件。

- **模块位置**：
  - `frontend/src/modules/d/agent/`：`SeatPlanAgent` 有限状态机、三类坐法局部扫描与 6 选 3 穷举对照、偏好区域/反馈记忆、模板化解释、B204 几何模板与离线实验逻辑；
  - `frontend/src/modules/d/repair/`：AG-04 离线规则解析与可替换只读模型适配器（脱敏、结构/枚举校验、3 秒硬超时与失败/非法输出回退）、AG-06 报修会话状态机（D 签发 → 发送前复核 → E 建单 → 已受理/结果待核实/明确失败、同身份同键同内容重试、本人记录核对与多任务隔离）、`assistantEntry.ts` 共用入口分流、`RepairSheet.vue` 抽屉内的报修面板与 `RepairMiniMap.vue` 原座小图；
  - `frontend/src/modules/d/views/SeatMapView.vue`：接入 Agent 面板、任务级避开集合、只换座/只上报、长描述与失败重试；`SeatMapSvg.vue` 支持组合外框、原座高亮与独立“避”徽标（平台锁图标保持独立）；`planOverlay.ts` 为组合外框类型。
- **接口与边界**：
  - 读：复用现有 `IF-D-01` 快照与 `IF-D-02` SSE（`state/invalid/restriction/closed/layout`）、`D-API-05` 签发上下文；
  - 写：学生在 `RepairSheet` 核对草稿后点击“确认并上报”，才调用 `POST /api/v1/governance/feedbacks`（严格 `{ctx,type,description}`，独立建单幂等键）；进度读取 `GET /api/v1/governance/feedbacks/mine`；
  - “手动反馈此座位”保留原有 IF-D-04 跳转 E 反馈页行为；新报修流程的 `ctx` 仅保存在应用私有请求内存中，不进入 URL、`localStorage/sessionStorage`、日志或页面 DOM；
  - 选座和整理草稿仅读取页面快照与本地偏好，不签发上下文、不建单、不锁座；学生确认后才保存偏好。C 学生会话有效且浏览器支持安全存储分区时，使用内部账号 ID 的摘要区分本机记录，仅保存区域、邻座、靠电与方案优先级等白名单偏好。记录不会跨设备同步，摘要不等于加密。访客或存储不可用时仅限当前页面。退出、换号或到期后撤下助手，可在退出前使用“清除记忆”删除本账号偏好。
- **行为要点**：
  - `AG-01/02/03`：基于 B204 v1/v2 几何模板校验整图坐标后规划；未知版本/坐标不符安全停用自动选座，保留普通座位图与反馈；90 秒看门狗、断线/换版/闭室撤回与重挂起；
  - `AG-04`：覆盖损坏/设施/图上与现场不符、否定、含糊仅追问一次、多故障/矛盾、仅换座/不上报、同行保留诉求；草稿仅取已表达事实并脱敏手机号/学号，1～500 字，手动修改优先且迟到识别结果不得覆盖；
  - `AG-05`：本次可选集合 = 平台可用集合 − 个人避开集合，`validatePlan` 与 `computeDecision` 同源使用；避开递增修订号并重算当前/待确认/备选/接受，保留未受影响有效方案；撤销只移除本地标记，不撤单、不解锁；换版/闭室/结束/退出清理；
  - `AG-06`：发送中禁用重复操作；超时/中断保留原请求与幂等键，先核实本人记录，必要时同键同内容重试；明确失败清除待重试请求；已发出请求的迟到响应只更新原任务。
- **本地验证（2026-12-28，基于本人 Feature 同步最新 `develop` 后的 `feat/d-seat-agent`）**：
  - `cd frontend && npm run typecheck`：**0 errors**；
  - `cd frontend && npm run test -- --run`：**26 个测试文件、241 项测试全部通过**，其中 D 模块 154 项（新增 `agent` 85 项 + `repair` 50 项 + 原有 D 19 项）；
  - `cd frontend && npm run build`：生产构建成功（仅 Element Plus 入口 chunk 体积提示）；
  - 浏览器冒烟：将团队 `frontend/dist` 配合本地契约模拟 D/E 服务启动后，B204 S0 110 座页面 Agent 正常规划，点座后通过“智能报修与换座”在当前页面打开报修面板，规则整理为“椅背断裂，请检修”，避开/只换座后仍可确认上报并收到 `POST /api/v1/governance/feedbacks` 的待处理回执，控制台无错误；
  - 个人课设完整证据（R1 场景、104 情景穷举对照、桌面/移动真实浏览器 35 步与覆盖率）保存在独立目录 `D个人课设_智选同行/`，不提交本仓库。
- **未执行项**：未在本机联调团队真实 Java D/E 服务（MySQL/Redis/Kafka）全链路；未执行实体手机、真实外部模型在线调用、图片识图/附件上传与生产网关压测；均未标记为通过。

### 在同一个助手里处理座位问题

- 点一把空椅子，选择“智能报修与换座”，核对小图上的原座。输入“椅背断了”，点“识别并整理”，核对分类和可编辑的报修草稿。也可以直接在“选座推荐”输入问题，尚未点座时按提示去地图选座。
- 只想换座时点“避开此座并换座”，返回“报修与换座”可继续编辑。修改推荐不改变报修位置。仅在点“确认并上报”后才向 D 申请凭证并向 E 建单。断线、换版或资格失效时需要重新核对。
- 需要直接填 E 表单时，点座后选择“手动反馈此座位”。这个入口会立即申请凭证并跳转，提交由 E 页面处理。

### V3 可展开选座助手与复核修复（US-D-012 / PR #556、#563）

UI-21 座位分布标题旁保留“智选同行 / 选座助手”按钮。学生首次点击时创建 [GuideAgentDrawer.vue](../../frontend/src/modules/d/views/GuideAgentDrawer.vue) 并读取最新快照。收起后保留同页任务，撤下地图推荐和插座图层。刷新或切换教室、时段后默认收起。

- **V3 选座与协商（`frontend/src/modules/d/agent/v3/`）**：默认 1 人、支持 `1..N` 人与到场缺口补位（`k = g - s`）、DP `O(nk)` 分段求解、单人区域/邻座取舍 A/B 对比、B204 完整坐标核对及其余 9 间普通坐标地图降级（不按像素距离猜邻座，重复键/坐标或非法坐标仍拒绝）、`SEATED` 落座态持续跟踪快照与换座 90 秒时效校验、修改硬性偏好撤回不合规旧方案、等待指纹防重复追问，以及默认关闭的本地偏好记忆。
- **可选大模型增强前端（`modelApi.ts`、`modelPreference.ts`）**：支持 `/api/local/model/{status,test,parse}` 状态检测、测试连接、会话内开关、选座偏好待核对预览（含 `groupSize/seatedCount/gap/reseatCount`）与报修草稿整理；超时、结构异常或迟到结果自动回退本地规则。团队 Java 后端（`seatmap-service`）暂未提供 `/api/local/model/*` 接口，会话内检测到 404/403/405 后自动缓存为“本地规则”并避免重复探测，不阻塞选座与报修。
- **移动端适配与本地检查**：手机视口（390×844、375×812）点击“定位”时收起为底部精简条并按可见区滚动定位，展开恢复完整面板，关闭即清除地图叠加。基于最新 `develop` 与 `frontend/` 源码运行 `npm run typecheck`、`npm run test -- --run` 与 `npm run build` 验证通过；真实 Java D/E 全链路、真实外部大模型在线调用、实体手机与压测仍未执行。

### V4.1 学生端选座、试算与现场反馈

B2-B204 的学生助手优先使用团队展示布局 L08（v1，9×16，共 110 席），第 8、9 排的侧区座位在第 1–4 列。旧演示布局同为 v1，侧区在第 13–16 列。助手按全图归一化坐标唯一匹配，混合布局、歧义或陌生坐标仅作普通地图。重连后换图会清除旧图的避开项、换座和报修提案。管理员回放和原实验模板保持独立。

更新展示模板时，依据 `deploy/local/layouts.json` 中的行、列、x、y 重新生成 D 端几何数据，不携带内部位置编号。运行 `npm test -- --run b204-showcase`，核对 B 的 `services/monitor-service/remote/bindings.json` L08、乱序快照、两种布局与坐标反例。A 仍提供实际布局和资格，B 的绑定表不表示现场插座状态。

1. 打开助手，输入选座需求或点击快捷需求。“调整条件”提供人数、进度、区域、邻座、插座和分排选项。有可靠布局时，点方案卡可以在地图上定位。未校准布局只按区域引导。
2. 当四人希望靠右、右侧只能分两排而另一侧可以同排坐下时，助手在同一份快照上比较两个方案。点“先看”或“试算 2 人”保留原任务。选择跨区方案要单独确认。采用后不锁座，数据失效时撤回引导。
3. B2-B204 v1 的两个后墙插座仅为常见位置，需到场核实。图层可见与靠近插座的选座条件分别控制。设备被占用、无电或线不够长等纠正只影响本轮，可以撤销。
4. 换座和设施报修分别确认。报修草稿保留原座与设施方向，换座不改绑。确认上报前不签发反馈上下文、不创建工单。“这次为什么这样选”可核对当前条件、试算、选择与反馈结果。

前端复测可在 `frontend/` 运行 `npm run typecheck`、`npm test -- --run`、`npm run build`。本次沿用已有 D/E 接口，不增加后端路由或数据库迁移。

### 可选的文本解析适配器

如需模型增强，可在已授权的学生网关同机运行 [tools/model-gateway](tools/model-gateway/README.md)。该工具只监听回环地址，复用现有前端的三条本地模型路径，不增加 Java 业务路由或数据库表。未配置时可直接运行本地规则。执行 `node tools/model-gateway/scripts/check-model.mjs` 可离线检验协议。真实模型调用须手动启用。

## 服务启动与运行配置

- 启动主类：`cn.edu.cumt.seatmap.SeatMapServiceApplication`（`@SpringBootApplication`），默认端口 `8084`；`application.yml` 与 `SeatMapRuntimeConfiguration` 负责装配 `Clock`、`ResourceEligibilityClient`、`MonitorStateClient`、`MonitorHistoryClient`、`RestrictionSnapshotsClient`、服务端身份解析器与 Bearer 令牌过滤器。
- 启动与健康检查（本地已验证）：
  ```bash
  export SEATMAP_FEEDBACK_CONTEXT_KEY="$(openssl rand -base64 32)"
  mvn -f services/seatmap-service/pom.xml package
  java -jar services/seatmap-service/target/seatmap-service-0.1.0-SNAPSHOT.jar
  curl -fsS http://127.0.0.1:8084/actuator/health
  ```
  `/actuator/health` 返回 `{"status":"UP"}`。`SEATMAP_FEEDBACK_CONTEXT_KEY` 为 32 字节 Base64，必填且须与 E 模块一致，缺失/畸形启动失败。本地无 Kafka 时默认消费者会持续输出连接告警但不阻断启动；可用 `SEATMAP_KAFKA_LISTENER_AUTO_STARTUP=false` 或 `--spring.kafka.listener.auto-startup=false` 关闭本地监听。
- 环境配置（`application.yml` 仅提供本地占位默认值，真实凭据由环境变量或部署平台注入）：
  - 数据库：`MYSQL_HOST`/`MYSQL_PORT`、`SEATMAP_DB_NAME`（默认 `campus_seatmap`）、`SEATMAP_DB_USER`、`SEATMAP_DB_PASSWORD`；`spring.datasource.url` 使用 UTC 连接参数。Redis：`REDIS_HOST`、`REDIS_PORT`、`REDIS_PASSWORD`。
  - Kafka：`KAFKA_BOOTSTRAP_SERVERS`、`SEATMAP_KAFKA_LISTENER_AUTO_STARTUP`；topic/group 默认值与 `@KafkaListener` 一致。
  - 上游服务：`RESOURCE_BASE_URL`（默认 `http://127.0.0.1:8081`）、`MONITOR_BASE_URL`（`http://127.0.0.1:8082`）、`GOVERNANCE_BASE_URL`（`http://127.0.0.1:8085`）、`SEATMAP_UPSTREAM_BUDGET`（默认 `PT1S`）；服务间调用令牌 `SEATMAP_SERVICE_TOKEN`（`SERVICE_D`，未配置时上游调用按依赖不可用失败，不影响进程启动）。
  - Agent 工具开关：`SEATMAP_AGENT_TOOLS_ENABLED`（默认 `false`，对应 `seatmap.agent-tools.enabled`；仅置为 `true` 时暴露 D-API-06~D-API-08，且调用身份必须是 `seatmap.auth.tokens` 中配置为 `SERVICE_C` 且 `allowedRooms` 命中该教室的服务令牌）。
- 其它：`SEATMAP_PAGE_TTL`（`PT10M`）、`SEATMAP_LAYOUT_RECHECK`（`PT2S`）、`SEATMAP_FEEDBACK_IDEMPOTENCY_TTL`（`PT24H`）、`SEATMAP_SERVICE_VERSION`（`dev`）、`SEATMAP_STREAM_TICK`（`PT0.2S`）、`SEATMAP_STREAM_QUEUE_CAPACITY`（`64`）、`SEATMAP_STREAM_POLL_TIMEOUT`（`PT5S`）、`SEATMAP_STREAM_RECHECK`（`PT2S`）、`SEATMAP_KAFKA_ERROR_HANDLER_ENABLED`（`true`）、`SEATMAP_KAFKA_DLT_MODULE`（`d`）、`FLYWAY_ENABLED`（默认 `false`，生产 Flyway 不在运行时依赖中）。
- 服务端身份与令牌：不提供默认放行身份。`seatmap.auth.tokens`（默认 `{}`）可按服务器配置映射 `token -> {operatorId, role, sessionId, allowedRooms}`，由 `SeatMapBearerAuthFilter` 解析 `Authorization: Bearer` 并写入 `SeatMapPrincipal`，`SeatMapDetailIdentityResolver`/`SeatMapReplayIdentityResolver` 生成 `Caller`（`roomAllowed` 必须命中 `allowedRooms` 或通配 `*`；学生角色还需非空 `sessionId`）。未配置或令牌不匹配时请求保持未认证（业务接口返回 40101），健康端点不依赖身份。真实认证层可提供自定义 `DetailController.IdentityResolver`/`ReplayController.IdentityResolver` Bean 替换默认装配。
- 健康检查默认仅探测进程存活：`SEATMAP_HEALTH_DB_ENABLED`/`SEATMAP_HEALTH_REDIS_ENABLED` 默认 `false`，避免在隔离 TEST 基础设施未就绪时进程启动失败；具备真实 MySQL/Redis 后置为 `true` 启用数据库/Redis 健康指标。
- 启动验证记录（2026-12-21）：`mvn -o -B -ntp clean test` -> **Tests run: 316, Failures: 0, Errors: 0, Skipped: 0**；`mvn -B -ntp -DskipTests package` -> BUILD SUCCESS；设置本地测试用 `SEATMAP_FEEDBACK_CONTEXT_KEY` 后 `java -jar target/seatmap-service-0.1.0-SNAPSHOT.jar` 启动日志 `Tomcat started on port 8084 (http)` / `Started SeatMapServiceApplication in 2.614 seconds`，`curl http://127.0.0.1:8084/actuator/health` -> HTTP 200 `{"status":"UP"}`。未执行：真实 MySQL/Redis/Kafka 连接与迁移、A/B/C/E 实例联调、洁净环境部署复现、前端联调；Kafka 监听在无本地 broker 时仅记录连接告警。

## Agent 只读业务工具接口（D-API-06~D-API-08，提案）

按组长方案 A（C 为统一业务 Agent，A/B/D/E 提供只读业务工具）及 C 的字段反馈，D 提供单间教室的可用性、无编号座位图和查询依据只读工具；不新开聊天入口，不做跨教室搜索或排序，不改变既有 IF-D-01/IF-D-02/IF-D-03、D-API-05 的权限。

- 契约提案（独立契约 PR，见 `contracts/openapi/module-d.yaml` 与 `campus-openapi.yaml`）：
  - `D-API-06` `GET /api/v1/seatmap/agent-tools/rooms/{roomId}/availability?date=YYYY-MM-DD&slot=S3[&minFree=N][&expectedLayoutVersion=V]`：返回统一上下文、`totalSeats`、四态 `counts`、`restrictedCount`、`restrictionUnknownCount`、`recommendableFree`、回显 `minFree` 与 `minFreeResult`（`MET/NOT_MET/UNKNOWN`）。`minFreeResult` 仅比较 `recommendableFree`（已确认空闲且 `restricted=false`），不是四态 `FREE` 总数；`null` 仅表示无法确认，不能当成 0；仅全部座位可判定且不足时为 `NOT_MET`。四态统计与限制计数相互独立，不重复扣减。
  - `D-API-07` `GET /api/v1/seatmap/agent-tools/rooms/{roomId}/seat-map?date=...&slot=...[&expectedLayoutVersion=V]`：返回与 availability 同口径 `summary`、`gridRows`、`gridCols`、`sortOrder=ROW_MAJOR` 及无编号座位点（`row/col` 从 1 开始、`x/y` 为 A 原值、四态、独立 `restricted` 标记）；不含 `posId`、`seatKey`、页面键或可操作凭据。
  - `D-API-08` `GET /api/v1/seatmap/agent-tools/rooms/{roomId}/context?date=...&slot=...[&expectedLayoutVersion=V]`：返回统一上下文：`roomId/date/slot/noticeSlot/noticeVersion/ruleVersion/buildingId/buildingName/floor/roomNo/layoutVersion/source/observedAt/dataStatus/reasonCode`；`dataStatus` 为 `OK/PARTIAL/STALE/MISSING`，`reasonCode` 为 `OK/PARTIAL/NO_OBSERVATION/MONITOR_EXPIRED/MONITOR_INVALID/STATE_UNKNOWN/RESTRICTION_UNKNOWN`。
- 版本与错误语义：三个接口均支持可选 `expectedLayoutVersion`（首版非强制）；正常响应始终返回实际 `layoutVersion`。版本不一致返回 HTTP 409 / code `40901`，响应头 `X-Reason-Code=LAYOUT_VERSION_MISMATCH`、`X-Current-Layout-Version=<当前版本>`；投影缺失或版本落后返回 40901 且 `X-Reason-Code=PROJECTION_NOT_READY`；`layout_head` 版本/容量/发布时间或坐标行列位置不一致返回 40901 且 `X-Reason-Code=LAYOUT_CONFLICT`。为保持公共错误信封 `data=null`，所有失败响应通过 `X-Reason-Code`（以及 409 的 `X-Current-Layout-Version`）返回机器可读信息：`INVALID_PARAMETER`、`UNAUTHENTICATED`、`FORBIDDEN`、`ROOM_CLOSED`、`ELIGIBILITY_UNKNOWN`、`LAYOUT_MISSING`、`LAYOUT_VERSION_MISMATCH`、`PROJECTION_NOT_READY`、`LAYOUT_CONFLICT`、`RATE_LIMITED`、`INTERNAL_ERROR`、`DEPENDENCY_UNAVAILABLE`。
- 权限与只读约束：首版仅允许 `SERVICE_C` 调用并逐间校验授权范围；复用 A 的开放资格与已发布布局（`buildingId/buildingName` 取自 A IF-A-01 台账）、D 已同步的 B 四态与 E 限制；使用 `JdbcLayoutProjection.readExisting` 只读现有投影，不补写布局，不创建 Redis 页面映射，不签发反馈上下文，不写工单，不订阅 SSE。资格无法确认或教室关闭返回 40302 且不读布局/人数；无观测/超龄/限制待核不记 0 空座。
- 开关与令牌：默认关闭，需设置 `SEATMAP_AGENT_TOOLS_ENABLED=true`，并在 `seatmap.auth.tokens` 为 `SERVICE_C` 角色配置 `allowedRooms`（或 `*`）。未配置或未授权返回 40101/40301。真实部署可提供自定义 `AgentToolController.IdentityResolver` Bean 替换默认装配。
- 验证：`mvn -B -ntp clean verify` → 359 项通过（新增 `AgentToolIntegrationTest` 40 项、`AgentToolWiringTest` 3 项；覆盖统一上下文、人数三态、旧版期望冲突、投影未就绪、失败头 reasonCode、只读零写入、角色/范围越权及只读数据库账户权限断言）；本机演示和响应样例保留在工作区 `D模块Agent只读工具/`，未提交仓库。
- 待确认：最终接口编号/命名、合并顺序及 CodeArts/GitHub 工作项关联按组长口径；当前实现默认关闭。

## D-01 学生详情准入与座位快照

`GET /api/v1/seatmap/rooms/{roomId}?date=2026-12-16&slot=S1` 对应 IF-D-01。引入 `SeatMapConfiguration` 可装配 Spring MVC 控制器、准入用例、布局投影和页面映射。宿主提供 D 库的 `DataSource`、`StringRedisTemplate`、`Clock`、`ResourceEligibilityClient` 和服务端的 `DetailController.IdentityResolver`。本模块没有独立登录逻辑或放行用的默认身份。

1. `DetailController.IdentityResolver` 从服务端已验证的身份上下文取得有效角色、脱敏主体引用、会话引用和当前教室的对象授权结果。未认证返回空身份。禁止信任客户端身份头。
2. `SeatMapQuery` 先检查学生权限，再通过 `ResourceEligibilityClient` 以 SERVICE_D 身份调用 IF-A-02。调用方注入 A 的基地址、超时预算、服务凭证提供器及用例时钟。推荐参数不能改变准入结果。
3. 仅同一教室、教学日和时段的有效 `AVAILABLE` 结果可以调用 `SnapshotReader`。已公布的未来时段允许查询。当前按北京时间解释教学日，以 `validTo` 为失效边界。缺公告版本、缺有效起止时间或资格无法确认时，保守返回 HTTP 403 和业务码 40302。
4. 拒绝响应与契约声明的 `40001/40101/40301/40302/40401/40901/42901/50001/50301` 统一由 `DetailErrorAdvice` 输出 `data=null` 信封，并回传单一规范 UUID 的 `X-Trace-Id`；拒绝时不读取布局或签发页面键。`SnapshotReader` 的布局缺失、版本冲突和依赖不可用分别映射为 `40401/40901/50301`，清除失败链路不泄露异常原文。
5. `JdbcAccessAudit` 使用 D 库的 `display_audit_log` 追加脱敏记录。准入拒绝写 `ACCESS_DENIED` / `SECURITY_DENIED`，快照同步失败写 `SYNC_FAILED`。写入失败时保留拒绝结果并输出脱敏告警。

### 从已发布布局到页面

- 通过准入后，按 IF-A-01 的日期和时段分页匹配教室台账。无地点信息时对应字段为 null。IF-A-03 默认查询最新发布版，指定版本使用 `version`。首次加载并发读取台账与布局。Caffeine 合并同键加载，`seatmap.layout-recheck` 默认 `PT2S`，配置为 `PT0S` 可逐次回查。每次请求单独复核 IF-A-02。
- 写入前验证容量、行列边界、坐标精度及位置唯一性。D 库在同一事务中写入 `layout_projection`、`layout_position`，初始化该版本的 `seat_display_state`，最后前移 `layout_head`。按教室、布局版本和位置读取同一份状态。版本回退、同版几何冲突或布局不完整返回 40901，明确无布局返回 40401，关键依赖不可用返回 50301。错误不带 `X-Page-Id`。
- 快照只读 D 已有的 B 观测与 E 限制。采集时刻按 UTC 读取，年龄超过 90 秒后失效。缺失、非本时段、失效或恢复后未收到新帧的座位均为 `UNCONFIRMED`。限制未知时省略 `restricted`。事件刷新和 B、E 回查见下节。C 的跨会话绑定待确认，当前按普通详情展示。
- 每次成功请求生成独立的 `X-Page-Id` 和随机 `seatKey`。Redis 原子保存整页映射，`seatmap.page-ttl` 默认 `PT10M`，不超过时段剩余时间。解析前须重新确认身份、资格及当前布局版本。旧版键不能在新版解析，旧映射由 TTL 清理。两个缓存默认时长均为本模块可调参数，待联调确认。

### 事件消费与投影刷新

- `EligibilityEventConsumer` 消费 IF-A-05 的 `campus.room.eligibility.changed.v1`，组为 `campus-d-room_eligibility_changed-v1`。逐项核对五类范围及分区键。通知使匹配的 IF-A-01 台账缓存失效，后续详情或助手按需回查。资格始终由 IF-A-02 判定。活跃 SSE 在下一轮轮询提前复核，丢消息、未来生效和未消费到事件的其他实例继续依靠周期复核。楼栋未知时扩大复核范围，A 发送节次对而非单节代码时按教学日复核。
- 生产部署如需接入共享集群，在正式切换前单独选择 Spring Profile `shared-kafka`。注入经核对的 `KAFKA_BOOTSTRAP_SERVERS`、只读挂载的 `KAFKA_SSL_TRUSTSTORE_LOCATION`（PEM）和由密钥服务提供的 `KAFKA_SASL_JAAS_CONFIG`。消费与 DLT 生产均使用 SASL_SSL、SCRAM-SHA-256 和主机名验证。该 Profile 默认停止监听。核对五个 Topic、D 各消费组、DLT 权限、证书名称与上游回查后，才在指定的联调进程显式设置 `SEATMAP_KAFKA_LISTENER_AUTO_STARTUP=true`。不能把隔离测试实例加入共享消费组。

- `SeatMapEventConsumer` 订阅 `campus.seat.state.published.v1`、`campus.monitor.invalid.v1`、`campus.layout.changed.v1`、`campus.restriction.changed.v1`，使用 D 消费组。`EventJsonParser` 按 `contracts/asyncapi/` 严格校验信封与载荷，拒绝未知字段、错版、越界和非法时间（如 `publishTime < captureTime`、`recoveredAt < signal.occurredAt`、`lastValidCaptureTime > signal.occurredAt`），不记录原始载荷。所有标识字符串拒绝空白字符：schema 仅约束 `minLength=1`，这里对齐冻结迁移 `TRIM(...) > 0` 的数据库约束，避免空白标识进入事务后触发 MySQL CHECK（待组长确认收紧口径）。
- 消费结果分三类：已应用/重复/乱序/旧版帧/旧版 `layout.changed`/旧版 `restriction.changed` 正常确认；依赖不可用、布局缺失及 `layout.changed`/`restriction.changed` 回查范围不符或水位落后等版本未就绪抛可重试异常；解析失败、`REPLAY` 实时帧（按其来源规则属预期拒收）、冲突与业务拒绝不重试。`SeatMapKafkaConfiguration` 配置 `DefaultErrorHandler`（500ms 间隔、最多 2 次重试），调用 `DeadLetterPublishingRecoverer` 把仍失败或不可重试事件投递到 `topics.csv` 约定的 `<topic>.dlt.<module>`（`seatmap.kafka.dlt-module` 默认 `d`，仅接受小写字母/数字/连字符）。消费端日志只输出事件元数据。
- `JdbcProjectionEventStore` 先校验 `layout_head` 再写 `inbox_event`：布局缺失或版本不匹配时直接返回失败结果且不写 inbox，修复投递后可重新处理；`layout.changed` 同版本仅校验已安装布局而不重复安装，旧版本事件（`layout_head` 已高于事件版本）返回 `STALE` 且不写 inbox，由消费者正常确认。同 `eventId` 同内容按重复忽略；同 `eventId` 或同业务键异文抛冲突并回滚；未知位置、帧未覆盖当前布局全部位置或数据库失败同样整体回滚。
- 帧只在 `layout_head` 当前版本内应用，按 `posId` 排序更新，且必须覆盖当前布局全部位置（数量与 `capacity` 一致）。采集时间早于或等于已有值的乱序帧、故旧失效信号不覆盖新值；`valid=false` 只能映射 `UNCONFIRMED`，`AVAILABLE/OCCUPIED/RESERVED_BY_ITEM/UNKNOWN` 分别映射四态，并保留原 `last_valid_capture_time`。
- 实时投影只接受 `SIMULATED/LIVE`。按组长裁定，`REPLAY` 仅用于 IF-D-03 历史回放与历史观测，B 不再实时发布 `REPLAY` 帧；D 保持现有实时投影白名单与 `REPLAY` 拒收行为不变。若实时链路仍收到 `REPLAY` 帧，消费端按不可重试拒绝进入 DLT（不写实时表/inbox、不触碰布局与缓存），直接写库也会被冻结迁移 `ck_display_frame` 拒绝，属于预期行为，无需新增迁移；启动/漏收对账 `reconcileLatest` 遇到 `REPLAY` 快照同样返回 `UNSUPPORTED_SOURCE`。
- `REPLAY` 实时帧预期拒绝的显式回归：`SeatMapEventConsumerTest.replayFrameIsRejectedBeforeRealtimeStoreAndCaches` 验证真实同步链在落库前拒绝且不触碰 store/布局/缓存；`SeatMapKafkaConfigurationTest.rejectedReplayFrameIsNotRetriedAndRecoveredToDlt` 验证该异常不重试并由 `DeadLetterPublishingRecoverer` 投递到 `<topic>.dlt.d`；`JdbcProjectionEventStoreTest.replayFrameIsRejectedByFrozenSourceConstraintAndRollsBackInbox` 验证冻结 CHECK 约束拒绝 `REPLAY` 写入并整体回滚 inbox。真实 Kafka/DLT 端到端投递仍未在本地默认测试中执行。
- `monitor.invalid` 按机位更新 `invalid_type/signal_at`；无可映射机位时保守降级当前版本全部座位。携带 `recoveredAt` 的恢复信号仅清除匹配类型的失效标记并推进 `signal_at`（同毫秒失效/恢复按 `<=` 允许清除，但不清除更新或其他类型的故障）；恢复信号先到时也记录 `signal_at` 水位，阻止同次旧失效随后覆盖，并使旧状态经 `signal_at` 判定保持 `UNCONFIRMED`，之后仍需采集时间晚于信号的新有效帧才能恢复显示。超龄仍由读取路径按 T=90 秒判断。`lastValidCaptureTime` 已做时间线校验，但冻结迁移的 `ck_display_frame` 只允许带帧行保存 `last_valid_capture_time`，无帧行暂不落库，待组长确认存储方案。
- `layout.changed` 先由存储层按 `layout_head` 判断是否旧版：`head > layoutVersion` 直接返回 `STALE` 并正常确认，不回查 IF-A-03、不写 `inbox_event`、不使缓存失效；否则在事务外通过 IF-A-03 回查指定版本并校验容量、行列、坐标，再在事务内写 `inbox_event`、安装新版本和前移指针、初始化座位为 `UNCONFIRMED`；回查失败不改指针并清缓存以便重试，事务回滚或提交后再使台账与布局短缓存失效，避免提交前并发读回填旧布局。
- `MonitorStateClient` 通过 IF-B-02 读取最近状态，校验服务身份、响应信封与唯一 `X-Trace-Id`；宿主将其注册为 `ProjectionSyncService.LatestStateSource` bean 后，可经 `ProjectionSyncService.reconcileLatest` 在启动/漏收时对账。回查帧不写 `inbox_event`，无快照或依赖不可用保守返回，`REPLAY` 不进入实时投影。
- `restriction.changed`（IF-E-04）先由 `JdbcProjectionEventStore.isLayoutStale` 判断旧版：`layout_head` 已高于事件版本直接返回 `STALE` 正常确认，不回查 IF-E-03、不写 `inbox_event`。否则在事务外通过 `RestrictionSnapshotsClient` 以 SERVICE_D 身份调用 IF-E-03 `GET /api/v1/governance/restrictions?roomId=&layoutVersion=`：仅接受 200、JSON 信封 `code=0` 与单一匹配 `X-Trace-Id`、字段白名单、`data` 范围与请求一致、`snapshotVersion >= 事件 snapshotVersion`；`items=[]` 视为 E 已确认无限制，403/404/503、字段缺失/多余、重复 `posId` 等一律失败。回查失败返回 `DEPENDENCY_UNAVAILABLE` 重试，范围、水位落后或同水位状态与事件不一致返回 `VERSION_MISMATCH` 重试。
- `JdbcProjectionEventStore.applyRestrictionChanged` 在同一事务内写 `inbox_event` 并更新投影：先校验 `layout_head`（缺失/版本不符/旧版分别返回且不写 inbox），再按当前布局位置校验事件 `posId` 与快照全部 `posId` 属于本版本（否则抛业务拒绝并整体回滚），随后 `SELECT restriction_at ... FOR UPDATE` 锁定该教室与布局的全部座位行并读取已应用水位（`restriction_at` 按 UTC epoch 毫秒解码 `snapshotVersion`）；若已应用水位 `>=` 快照 `snapshotVersion` 则返回 `LATE`，不回写任何限制列。通过水位校验后按 `posId` 顺序用完整快照覆盖当前版本全部座位的 `restricted/restriction_at`（快照未列出的座位写 `restricted=false`），`restriction_at` 写入 UTC epoch 毫秒编码的 `snapshotVersion` 水位；仅动限制两列，不触碰 B 四态、采集/有效位、`invalid_type` 与 `signal_at`。单座 `reason/version/updatedAt` 只做严格校验，不落库；`ProjectionSyncService` 需宿主注册 `RestrictionSource` bean（未注册时保守返回 `DEPENDENCY_UNAVAILABLE`）。
- 已知边界：D 冻结迁移无独立 `snapshotVersion` 水位列，复用既有 `restriction_at`（列注释允许“快照水位”；冻结迁移 `ck_display_restriction` 允许未限制行 `restriction_at IS NULL`，应用限制快照后该列非空并保存水位）以 UTC epoch 毫秒持久化已应用版本，并在同一事务按教室与布局锁定校验单调性；事件水位缺口检测、重启/缓存丢失后全量回查 IF-E-03 仍待组长裁定，若需独立语义列须先批准新增迁移。`restricted` 仅进入详情/SSE 座位字段，前端如何叠加受损安全提示、暂停标识与阻断预约不在本仓库范围；真实 E 联调、MySQL `ck_display_restriction` 与 Kafka/DLT 端到端未执行。

## D-API-05 反馈上下文签发

`POST /api/v1/seatmap/rooms/{roomId}/feedback-contexts` 对应 D-API-05（FR-D-005/FR-E-001），仅允许已认证且具备当前教室对象授权的学生；宿主继续提供服务端 `DetailController.IdentityResolver`。控制器只接受单个 `X-Page-Id`、`Idempotency-Key`（各 1..128）与严格 JSON `{seatKey,layoutVersion}`，未知字段、重复字段、错误类型、非法 JSON、尾部多余内容或非法 `X-Trace-Id` 返回 40001，且不读取页面、不调用 A、不写库。

1. `RedisPageMappings.bind` 复用详情页整页映射，要求操作者、会话、教室、布局版本与 `seatKey` 全部匹配；`FeedbackContextService` 先校验学生身份与教室授权，再以页面绑定的教学日/时段经 IF-A-02 复核 A 当前资格，并核对 `noticeVersion/ruleVersion`；随后 `JdbcFeedbackContextStore.readSeat` 要求 `layout_head` 等于请求版本且位置存在。签发记录写入 `JdbcFeedbackContextStore.recordIssue` 在短事务内 `FOR UPDATE` 锁定 `layout_head` 并复核当前版本与位置仍存在，校验实际写入行数为 1；若版本切换返回 40901、布局缺失返回 40401，均不返回已签名上下文。校验失败返回 40302/40401/40901，均不签发上下文并写审计；依赖不可用返回 50301。
2. 观测只取当前有效实时投影：`SeatObservation.visibleState` 非 `UNCONFIRMED`、来源为 `SIMULATED/LIVE` 且 `lastValid` 不晚于当前时刻时，令牌与审计记录 `observedAt/source`；无有效观测、已超龄或失效时仍允许反馈，但两者为 null，禁止捏造时间。`feedback_context_issue` 仅保存 jti、用户、教室、布局、posId、pageId、观测、签发与到期时间等最小信息，不保存 ctx 明文。
3. 上下文格式为 `v1.<base64url无填充12字节nonce>.<base64url无填充AES-256-GCM密文+16字节tag>`，AAD 为 `campus-feedback-ctx/v1`，有效期 10 分钟。载荷含 `jti,userId,roomId,posId,layoutVersion,observedAt,source,date,slot,aud="E",iat,exp`（`iat/exp` 为 UTC 秒；无观测时仍显式写出 null）。`date/slot` 用于 E 首次创建时复核 A 资格，与 E 解码器当前实现对齐；契约描述未列出这两个字段，需与 E 联合评审并在联调前确认。密钥由 `seatmap.feedback-context-key`（环境变量 `SEATMAP_FEEDBACK_CONTEXT_KEY`）提供 32 字节 Base64，必须与 E 的上下文密钥一致；缺失、畸形或长度不符时启动失败，错误文案不输出密钥。
4. 幂等由 `RedisFeedbackIdempotency` 实现：按用户、操作与幂等键的摘要生成 Redis 键，先以 30 秒 TTL 预留令牌，完成后原子替换为结果并设置 `seatmap.feedback-idempotency-ttl`（默认 `PT24H`，待联调确认）。同摘要重试返回原 ctx/expiresAt 并记 `IDEMPOTENT_REPLAY` 审计，不重复调用 A 或写签发记录；摘要变化返回 40901，处理失败释放预留，Redis 键不保存原始幂等键。
5. 审计写 `display_audit_log`：成功记 `FEEDBACK_HANDOFF`/INFO/0（原因 `ISSUED` 或 `IDEMPOTENT_REPLAY`）；拒绝按 `SECURITY_DENIED`（40101/40301）、`ACCESS_DENIED`（40302/40901）与 `SYNC_FAILED`（40401/40901/50301）记录。审计写入失败时保留原结果并输出脱敏告警。

## IF-D-03 管理员历史回放

`GET /api/v1/seatmap/rooms/{roomId}/replay?at=...` 仅允许授权范围内的 `MONITOR_ADMIN`、`GOVERNANCE_ADMIN`。`MonitorHistoryClient` 以 `SERVICE_D` 身份按 IF-B-03 精确时刻查帧（入口将 `at` 截断到毫秒并始终输出完整秒与偏移），无帧返回 40401 且不取邻近帧。`ReplayLayouts` 优先读取 D 库历史版本坐标，缺失时只读回查 IF-A-03 对应版本，不安装版本、不移动 `layout_head`、不写 `seat_display_state` 或 Redis 页面映射。回放帧位置集合必须与历史布局完全一致（缺失、越界或重复位置均拒绝），响应固定 `source=REPLAY`、`replayBanner=历史回放（非当前状态）`，每个座位使用本次回放独立的 `r_` 随机键。未认证、越权、回放结果与依赖失败均追加脱敏审计 `display_audit_log`（`SECURITY_DENIED` / `REPLAY_ACCESS` / `SYNC_FAILED`）。

## D-04-T1 座位状态 SSE 推送与失效计时（IF-D-02 后端）

`GET /api/v1/seatmap/rooms/{roomId}/stream` 对应 IF-D-02，使用 Fetch+Bearer，必填单一非空 `X-Page-Id`，可选规范 UUID 的 `X-Trace-Id`。`StreamController` 在建立异步流之前完成参数、身份、页面映射、A 资格、公告/规则版本绑定及 D 当前布局版本与位置覆盖校验；任一失败均返回统一 JSON 错误信封（`data=null`，不启动异步、不返回 `text/event-stream`），业务码覆盖 `40001/40101/40301/40302/40401/40901/50001/50301`，异常原文不外泄。成功返回 `200 text/event-stream;charset=UTF-8` 与 `X-Trace-Id`，连接建立时先发送一条 SSE 注释以立即提交响应头（空闲教室无业务事件时客户端也能确认建连），之后只按冻结白名单推送 `state/invalid/restriction/closed/layout` 五类事件。

- 页面映射在 IF-D-01 保存时同时写入整页匿名快照（来源、采集时间、失效信息及各 `seatKey` 的展示状态/限制）。`RedisPageMappings` 的旧格式映射（无快照）按缺失处理并返回 `40901`，需重新请求 IF-D-01；映射仍受页面 TTL 与时段剩余时间限制，解析时保持关键名不泄露内部位置编号。
- `SeatStreamService` 以页面快照为基线做差量输出：`state` 仅含展示状态变化项，仅采集时间更新时 `seats` 为空数组；乱序旧帧不回退、重复帧不延寿；`invalid` 携带受影响 `seatKey` 与原因/起始时刻（`PAUSED/STREAM_LOST/INFERENCE_FAILED`，或超龄 `STALE` 且 `since=expiresAt`），只影响相关座位且仅恢复信号不恢复显示，需等待新有效帧；`restriction` 仅推送变化项，未知值省略 `restricted` 字段且保留 B 观测的 `displayState`；单次轮询内事件顺序为 `invalid -> state -> restriction`。
- 失效计时沿用 B 采集时间与统一有效期 T=90 秒：`now == lastValidCaptureTime + T` 仍有效，严格大于后在下一次轮询（默认 200ms）内转为 `UNCONFIRMED` 并推送 `invalid`，满足 1 秒内失效提示。默认每 2 秒复核 Redis 页面绑定与 A 资格及公告/规则版本：映射被撤销/换绑返回 `closed` 并审计 `PAGE_REVOKED`，教室不可用返回 `closed(40302,"教室当前不可用")` 并审计 `ROOM_UNAVAILABLE`，公告/规则变更审计 `PAGE_STALE`，时段结束审计 `SLOT_ENDED`；布局换版推送 `layout` 后结束本连接，客户端应重新调用 IF-D-01 获取新映射与新 `seatKey`。依赖异常结束会话时不向客户端透传内部细节。
- `SseStreamTransport` 为每个连接提供独立有界队列和虚拟线程写循环；调度线程只做非阻塞触发，每次轮询派发到独立虚拟线程执行器，每连接至多一个在途轮询，超过 `seatmap.stream.poll-timeout`（默认 `PT5S`）仍未完成即中断轮询并断流，因此慢 JDBC 或 A 服务响应不会占满调度线程，也不会拖滞其他连接或失效计时；队列按轮询批次占位，单次 poll 产生的批量事件（如 100 座同时限制变化）作为一个批次完整按序写入，不会仅因单批事件数超过容量被误判断流；仅当连续多轮轮询批次积压导致队列满时才视为慢客户端，立即断流、取消定时任务并停止会话；写失败、超时或连接完成同样释放会话与调度句柄，并继续维持建连时完成的状态机与审计。
- 建连拒绝与 `ROOM_CLOSED` 审计写入 `display_audit_log`（`SECURITY_DENIED`/`ACCESS_DENIED`/`SYNC_FAILED`/`ROOM_CLOSED`，`WARN`），角色或主体引用为空白或越界时脱敏为 `ANONYMOUS`，写入失败只记录脱敏日志不改变响应。
- 可调参数：`seatmap.stream.tick`（默认 `PT0.2S`，1ms–5s）、`seatmap.stream.queue-capacity`（默认 `64`，1–10000，按轮询批次计数）、`seatmap.stream.poll-timeout`（默认 `PT5S`，1ms–30s）、`seatmap.stream.recheck`（默认 `PT2S`，需大于 0）、`seatmap.service-version`（默认 `dev`，审计版本，最长 32 字符）。

D-04-T1 的单元测试覆盖 `StreamEvent` 冻结载荷白名单、`SeatStreamService` 预检拒绝/差量事件/90 秒边界/信号与限制变化/复核关闭、`RedisPageMappings` 整页快照与归属校验、`JdbcStreamProjection` 与 `JdbcStreamAudit`（内存 H2）、`SseStreamTransport` 队列满、调度/写入失败、慢依赖不阻塞调度与其他连接、在途轮询跳帧与超时断流、`SeatMapConfiguration` 流式 Bean 装配，以及 `StreamController` 的 MockMvc 错误信封、异步 SSE 派发与单次 poll 返回超过队列容量的 100 条 restriction 事件仍完整按序送达。`mvn clean verify` 共 193 个单元测试通过，SpotBugs 0 告警。真实 MySQL/Redis/Kafka 与 A/B/C/E 联调、真实反向代理/Fetch 客户端、前端订阅交互（TC-D-005/TC-D-006/TC-D-010）、端到端用例及性能指标（TC-D-032/TC-D-035）未在原 D-04-T1 任务执行；两个隔离环境 IT（`DetailSnapshotIT`、`JdbcAccessAuditIT`）未在原 D-04-T1 任务执行。

## 本地验证

在本目录使用 JDK 21 和 Maven 3.9 执行 `mvn clean verify`。默认测试通过 MockMvc 对照冻结样例，并在本机回环地址模拟 A、B、E 的 HTTP 响应；事件同步单测使用内存 H2 验证事务提交/回滚、去重、乱序、换版、失效、恢复与限制快照投影，并覆盖消费端重试/DLT 分类及 DLT 目标主题。真实 Kafka 与 DLT 端到端投递未在本地默认测试中执行，需联调环境验证。静态检查可执行 `mvn compile com.github.spotbugs:spotbugs-maven-plugin:4.10.5.0:check`。

单独执行 `mvn -Dtest=JdbcAccessAuditIT test` 需要本机隔离 MySQL 8.0.30+ 和空库 `campus_seatmap`。通过环境变量 `SEATMAP_TEST_MYSQL_PORT`、`SEATMAP_TEST_MYSQL_USER`、`SEATMAP_TEST_MYSQL_PASSWORD` 注入连接信息。测试只连接 127.0.0.1，会先检查空库，再执行并校验仓库内 D 的冻结迁移，复跑迁移并写入测试审计。禁止指向共享库或正式环境。

单独执行 `mvn -Dtest=DetailSnapshotIT test` 使用另一份隔离空库，沿用上述变量，另以 `SEATMAP_TEST_REDIS_PORT` 指向本机隔离 Redis。测试通过 MockMvc、测试身份和 HTTP 模拟的 A 服务驱动真实 D 查询链路，逐点比较两套布局，检查跨页、跨会话和换版隔离。此测试禁用布局短缓存以确定性地切换测试版本。

## D-01 验收用例（本地可执行部分）

`DetailAcceptanceCasesTest`（包 `cn.edu.cumt.seatmap.acceptance`）使用内存 H2 与本机回环模拟 A，经 `MockMvc → DetailController/DetailErrorAdvice → SeatMapQuery → DetailSnapshotReader → ProjectionSyncService/JdbcProjectionEventStore → JdbcAccessAudit` 真实 HTTP 控制器链路验收。H2 表按冻结迁移补充了 `CHECK`、唯一键与外键约束，但 `ON DUPLICATE KEY UPDATE`、`FOR UPDATE` 与并发隔离仍只是近似，不等于 MySQL 实测：

| 用例 | 本地步骤与数据 | 断言证据 |
|---|---|---|
| TC-D-001 | 发布两套行列/容量不同的布局（V1 2×2/4 座、V2 3×2/6 座），通过 IF-D-01 HTTP 请求 | 200 四字段信封、`X-Trace-Id`、`X-Page-Id`；每座 `x/y` 与 IF-A-03 坐标逐点一致，座位数等于容量；页键/响应体不含 `internal-`；`highlightFlag=false`、限制未知省略 `restricted`、时间戳带时区 |
| TC-D-004 | B 发布四态帧（AVAILABLE/OCCUPIED/RESERVED_BY_ITEM/UNKNOWN+valid=false）及连续更新帧，经 IF-D-01 HTTP 读取 | 映射为 FREE/OCCUPIED/RESERVED_BY_ITEM/UNCONFIRMED，`latestCaptureTime` 取 B 采集时间且为带偏移 ISO 时间；90 秒边界仍有效、超龄 1ms 转 UNCONFIRMED 与 `invalid.type=STALE` |
| TC-D-007 | 资格返回 UNAVAILABLE（CLOSED/DISABLED/NO_NOTICE/EXPIRED/NOT_LISTED/SOURCE_UNAVAILABLE）、台账临时关闭，以及 A 超时/503/畸形响应/缺 `X-Trace-Id` 导致资格无法确认 | HTTP 403/40302、四字段信封、`data=null`、无 `X-Page-Id`；不请求布局、不签发页键；`display_audit_log` 记录 ACCESS_DENIED 且 `reason_code` 属于固定白名单（`SeatMapQuery.Denial` 枚举名，≤48 字符；冻结契约/迁移本身仅校验非空） |
| TC-D-012 | V1 有观测后发布 V2 `layout.changed`，随后注入旧版帧与新版帧 | 新版 6 座初始化 UNCONFIRMED，同名位置不继承旧值，旧页键/座位键不复用，旧版帧返回 `STALE`、不写入 `inbox_event` 且不改新版；新版全量帧正常刷新 |
| 约束校验 | 尝试写入 REPLAY 来源帧、非法 displayState、空白审计原因 | H2 上的冻结 CHECK 约束拒绝，事务/语句失败 |

默认 `mvn clean verify` 覆盖上述后端用例。UI-21 交互、隔离 MySQL/Redis 集成测试和共享环境验收分别记录，不能由默认单测推断。

当前 POM 未声明 `integration-tests` 配置。按上节命令为两个 IT 各准备隔离空库并分别运行。

## D-05-T3 动态孪生验收用例（本地部分）

`DynamicTwinAcceptanceTest` 使用内存 H2 与固定时钟驱动真实投影读写链路：TC-D-008 逐轮发布 `SIMULATED` 四态帧（首次有人、连续有人、无人有物），核对 D 直接采用 B 业务结论、来源标注 `SIMULATED` 与采集时间；TC-D-012 在布局换版后核对同名位置 `internal-a` 不继承旧 `OCCUPIED`、被移除位置不出现在新页、页键/座位键不复用、旧版帧返回 `STALE`、更早新版帧返回 `LATE`。本次后端测试未覆盖真实 B 模拟视频/模型采样、UI 渲染、共享环境与 CodeArts TestPlan 录入。

## D-03-T3 无编号展示验收用例（本地部分）

`NoInternalIdAcceptanceTest` 验证 TC-D-003 后端可测部分：同一教室连续两次详情请求生成不同 `X-Page-Id` 与完全不相交的 `seatKey` 集合，每页 `seatKey` 与服务端 Redis 语义映射的 `internal-*` 位置一一对应且可反查坐标；成功与 40302 拒绝响应体、响应头均不含 `internal-*`、`posId`、`cameraId`、`sessionId`，拒绝时无 `X-Page-Id` 且不生成页面映射。UI-21 后续补测检查了 DOM、可访问名称、提示和 SSE 状态变化，见开头的本机补测结果。

### D-07-T3 位置准确性验收（TC-D-011）

`LocationGuidanceAcceptanceTest` 以本机回环 HTTP 模拟 A 的 IF-A-01/IF-A-02/IF-A-03，经真实 `ResourceEligibilityClient`、`ResourceCatalog`、`SeatMapQuery`、`DetailSnapshotReader`、`DetailController` 与 H2 投影执行 6 项本地验收，固定时钟为 `2026-12-16T02:30:00Z`（北京时间 10:30）：

- 开放教室返回的 `building/floor/roomNo` 与 IF-A-01 台账逐项一致，IF-A-01 请求携带教学日、时段与分页参数，响应不含内部位置编号。
- IF-A-01 目标教室位于第二页时按 `page=1,2` 分页精确匹配，不误用首页其他教室的地点。
- 台账字段缺失、空值或类型非法（`floor` 非整数）时对应字段为 `null`；仅 `floor` 非法时保留楼名与房间号。
- 台账查询失败（模拟 503）时详情仍返回 200，地点字段为 `null` 且不泄露上游错误。
- 浏览中教室 `temporarilyClosed=true` 时重新回查台账后返回 HTTP 403 / `40302`、`data=null`、无 `X-Page-Id`、不泄露地点且不再读取布局；`UNAVAILABLE` 资格在读取台账前直接拒绝。

执行命令：`mvn -B -ntp -Dtest=LocationGuidanceAcceptanceTest test`。2026-12-16 本地执行记录：该用例 `Tests run: 6, Failures: 0, Errors: 0, Skipped: 0`，模块全量 `mvn -B -ntp clean verify` 为 `Tests run: 158, Failures: 0, Errors: 0, Skipped: 0`，SpotBugs `BugInstance size is 0`。位置缺项在 UI-21 的“未提供”显示见 2026-12-27 空数据样例。

### D-02-T3 四态图例一致性验收（TC-D-002）

`LegendConsistencyAcceptanceTest` 通过 H2 投影、`JdbcLayoutProjection`、`JdbcProjectionEventStore`、`ProjectionSyncService`、`DetailSnapshotReader`、`SeatMapQuery` 与 `DetailController`（MockMvc + `DetailErrorAdvice`）执行 4 项本地自动化验收，固定时钟 `2026-12-16T02:30:00Z`（北京时间 10:30），教室 `B2-A302`，日期 `2026-12-16`，时段 `S1`，资格时段 `S1-S2`（北京时间 10:00–12:00），4 座布局（内部位置 `pos-a-internal`…`pos-d-internal`，响应仅返回随机 `seatKey`）。测试数据由测试内事件构造与内存 H2 提供，不依赖外部 A/B/E 服务。

测试步骤、测试数据与预期结果：

| 步骤 | 测试数据 | 预期结果 | 本地执行 |
| --- | --- | --- | --- |
| 1. 无 B 帧时请求详情 | 新装 4 座布局，无帧、无 E 快照 | HTTP 200；四座均为 `UNCONFIRMED`；`restricted` 省略（限制未知）；`source/latestCaptureTime/invalid` 为 `null`；四态枚举恰为契约 4 值 | 通过 |
| 2. 输入 B 四态帧 | `SIMULATED` 帧，采集时间 `02:29:40Z`：`AVAILABLE/OCCUPIED/RESERVED_BY_ITEM/UNKNOWN(valid=false)` | `displayState` 依次 `FREE/OCCUPIED/RESERVED_BY_ITEM/UNCONFIRMED`；`source=SIMULATED`、`latestCaptureTime=02:29:40Z`、`invalid=null`；座位字段仅 `seatKey/x/y/displayState`（无内部编号、无 `posId`） | 通过 |
| 3. 观测超龄边界 | `SIMULATED` 帧采集 `02:29:50Z`；时钟推进到采集后 90 秒及 90 秒零 1 毫秒 | 恰为 90 秒仍 `FREE` 且 `invalid=null`；超过 1 毫秒四座全部 `UNCONFIRMED`，`invalid.type=STALE`、`invalid.since=02:31:20Z`，`latestCaptureTime/source` 保留，响应不含 `FREE` | 通过 |
| 4. 失效与恢复信号 | `LIVE` 帧采集 `02:29:35Z`，随后 `STREAM_LOST` 信号 `02:29:40Z`、恢复信号 `02:29:43Z`（均无新帧），再发 `SIMULATED` 新帧采集 `02:29:45Z` | 初始四座 `FREE`；失效后全部 `UNCONFIRMED`、`invalid=STREAM_LOST`；恢复后无新帧仍全部 `UNCONFIRMED`、`invalid=null`；新帧后恢复为 `FREE/OCCUPIED/RESERVED_BY_ITEM/UNCONFIRMED` 且 `latestCaptureTime=02:29:45Z` | 通过 |
| 5. E 限制叠加与修复 | B 帧后 E 完整快照 v3（`pos-b-internal` 受限），再以空快照 v4 修复 | v3 后仅 `pos-b-internal` 为 `restricted=true`，其余为 `false`；v4 后全部 `restricted=false`；两次操作前后 `displayState` 与数据库 B 列（`display_state/valid/source/capture_time/publish_time/last_valid_capture_time/invalid_type/signal_at`）均不变 | 通过 |

执行命令：`mvn -B -ntp -Dtest=LegendConsistencyAcceptanceTest test`。2026-12-16 本地执行记录：该用例 `Tests run: 4, Failures: 0, Errors: 0, Skipped: 0`，模块全量 `mvn -B -ntp clean verify` 为 `Tests run: 180, Failures: 0, Errors: 0, Skipped: 0`，SpotBugs `BugInstance size is 0` / `Error size is 0`。

原后端单测未覆盖图例和截图。2026-12-27 已补测四态与限制叠加，留存三种显示截图。TC-D-002 的人工签审、共享环境联调和 TestPlan 录入仍待执行。

### D-NFR-05-T1 四态切换、乱序帧与换版一致性验收

`StateConsistencyAcceptanceTest` 使用内存 H2、真实 `JdbcProjectionEventStore`/`JdbcLayoutProjection`、`ProjectionSyncService`、`DetailSnapshotReader` 与 MockMvc（IF-D-01）对固定数据执行 TN-D-005 后端验收。角色 `STUDENT`，教室 `B2-B305`，教学日 `2026-12-16`，时段 `S2`（公告 `3-4`，`10:00-12:00+08:00`），时钟固定为 `2026-12-16T02:30:00Z`。

| 场景 | 测试步骤 | 预期结果 |
| --- | --- | --- |
| 四态切换与重复/乱序 | V1 布局 4 座连续发送 5 帧四态轮换（`AVAILABLE/OCCUPIED/RESERVED_BY_ITEM/UNKNOWN(valid=false)`），每帧经详情接口逐座断言 | 20/20 个座位映射为 `FREE/OCCUPIED/RESERVED_BY_ITEM/UNCONFIRMED`，正确率 100%，`latestCaptureTime`/`source` 与当前帧一致 |
| 重复与乱序零覆盖 | 先应用较新帧，再发送完全相同事件、更早采集帧、同采集时刻帧；每次重新读取详情 | 返回 `DUPLICATE`/`LATE`/`LATE`，四态与 `latestCaptureTime` 保持不变，被覆盖座位数 0 |
| 布局换版隔离 | V1 应用一帧后发送 `layout.changed`（v2，6 座），再发送旧版帧与 v2 帧 | 换版后 6 座均为 `UNCONFIRMED` 且无旧观测；旧版帧返回 `STALE` 不写入；v2 帧按新位置四态映射，坐标匹配新布局 |

执行记录（2026-12-16，本地 `services/seatmap-service`）：定向 `mvn -B -ntp -Dtest=StateConsistencyAcceptanceTest test` 通过（`Tests run: 3, Failures: 0, Errors: 0, Skipped: 0`）；全量 `mvn -B -ntp clean verify` 通过（`Tests run: 155, Failures: 0, Errors: 0, Skipped: 0`）；`mvn -B -ntp compile com.github.spotbugs:spotbugs-maven-plugin:4.10.5.0:check` 通过（`BugInstance size is 0`、`Error size is 0`）。

原用例在 H2 内存库和模拟时钟下执行。共享环境、长时间性能测试和 TestPlan 录入待完成。

### D-NFR-06-T1 失效/中断信号模拟验收

`InvalidSignalAcceptanceTest` 使用内存 H2、真实事件投影链路与 MockMvc（IF-D-01），在固定时钟 `2026-12-16T02:30:00Z`、教室 `B2-C201`、时段 `S2`（`3-4`，`10:00-12:00+08:00`）下模拟模块 B 的 `monitor.invalid` 信号。

| 场景 | 测试步骤 | 预期结果 |
| --- | --- | --- |
| 四类失效信号 | 先应用有效帧（`FREE/OCCUPIED/RESERVED_BY_ITEM/UNCONFIRMED`），再分别推送 `PAUSED/STREAM_LOST/INFERENCE_FAILED/STALE` 机位信号 | 信号 `APPLIED`；详情 `invalid={type,since}` 匹配信号；全部座位降级 `UNCONFIRMED`，`FREE` 数量 0 |
| 未映射机位降级 | 推送未映射机位 `CAM-404` 的 `STREAM_LOST` 信号 | 返回 `DEGRADED` 并保守降级当前布局全部座位，详情展示失效提示且无可用座位 |
| 恢复信号边界 | 推送带 `recoveredAt` 的恢复信号后先读取详情，再推送采集时间晚于恢复信号的新有效帧 | 恢复后立即清除 `invalid` 但座位仍为 `UNCONFIRMED`；收到新帧后才恢复四态并更新 `latestCaptureTime/source` |

执行记录（2026-12-16，本地 `services/seatmap-service`）：定向 `mvn -B -ntp -Dtest=InvalidSignalAcceptanceTest test` 通过（`Tests run: 6, Failures: 0, Errors: 0, Skipped: 0`，含四类信号参数化 4 组）；全量 `mvn -B -ntp clean verify` 通过（`Tests run: 158, Failures: 0, Errors: 0, Skipped: 0`）；`mvn -B -ntp compile com.github.spotbugs:spotbugs-maven-plugin:4.10.5.0:check` 通过（`BugInstance size is 0`、`Error size is 0`）。

原用例仅验证后端快照链路与信号归约。后续已补测浏览器失效与恢复。正式 1 秒时延验收及 TestPlan 录入待执行。

### D-NFR-06-T2 失效提示时延与 90 秒边界验收

`InvalidPromptTimingAcceptanceTest` 使用内存 H2、真实事件投影链路、可控 `TestClock` 与 MockMvc（IF-D-01），在教室 `B2-C203`、时段 `S2`（`3-4`，`10:00-12:00+08:00`）下核验失效提示生效时延及年龄边界。

| 场景 | 测试步骤 | 预期结果 |
| --- | --- | --- |
| 年龄边界 T=90s | 采集时刻固定为当前时间减 90 秒，先在边界读取，再将测试时钟推进 1ms 后读取 | 边界读取无 `invalid` 且保留四态；超过边界后 `invalid.type=STALE`、`since=过期时刻`，全部座位变为 `UNCONFIRMED`，`FREE` 数 0 |
| 失效提示时延 | 帧有效后将测试时钟前移场景内信号时间，发送 `STREAM_LOST` 信号并计时完成信号应用与详情响应；随后连续 5 次读取 | 首次失效提示与详情响应耗时 < 1000ms；每次读取均展示 `invalid.type=STREAM_LOST` 且 `since` 匹配信号时间，`FREE` 数始终为 0，全部座位 `UNCONFIRMED` |

执行记录（2026-12-16，本地 `services/seatmap-service`）：定向 `mvn -B -ntp -Dtest=InvalidPromptTimingAcceptanceTest test` 通过（`Tests run: 2, Failures: 0, Errors: 0, Skipped: 0`）；全量 `mvn -B -ntp clean verify` 通过（`Tests run: 154, Failures: 0, Errors: 0, Skipped: 0`）；`mvn -B -ntp compile com.github.spotbugs:spotbugs-maven-plugin:4.10.5.0:check` 通过（`BugInstance size is 0`、`Error size is 0`）。

单教室 H2 测量仅覆盖后端链路。真实采样到页面的 1 秒时延、十间教室并发压测和 TestPlan 录入仍待执行。

### D-NFR-09-T1 两类布局与模拟数据源配置验收

`LayoutExtensibilityAcceptanceTest` 使用内存 H2、真实事件投影与详情链路、固定时钟 `2026-12-16T02:30:00Z` 以及模拟数据源，配置教室 `B3-D101`（1×6 网格、6 座）与 `B3-D102`（4×5 网格、20 座）两类不同行列/容量布局，同一详情接口无需代码修改即可读取。

| 场景 | 测试步骤 | 预期结果 |
| --- | --- | --- |
| 两类布局接入 | 分别安装两类模拟布局并应用各自完整帧，调用 `GET /api/v1/seatmap/rooms/{roomId}` | 分别返回 6/20 个座位，`layoutVersion/noticeSlot/source/latestCaptureTime` 正确；每个座位坐标与配置位置逐项一致、坐标互不重复；四态按帧正确映射 |
| 无编号与字段白名单 | 检查两类布局响应原文及座位 JSON 字段 | 响应原文不包含任何内部位置编号；座位字段仅为 `seatKey/x/y/displayState`，页面映射覆盖全部位置 |
| 非法布局配置 | 构造容量与位置数不符、同一行列重复、行列越界三类配置 | 均被领域校验拒绝并抛出 `IllegalArgumentException` |

执行记录（2026-12-16，本地 `services/seatmap-service`）：定向 `mvn -B -ntp -Dtest=LayoutExtensibilityAcceptanceTest test` 通过（`Tests run: 2, Failures: 0, Errors: 0, Skipped: 0`）；全量 `mvn -B -ntp clean verify` 通过（`Tests run: 154, Failures: 0, Errors: 0, Skipped: 0`）；`mvn -B -ntp compile com.github.spotbugs:spotbugs-maven-plugin:4.10.5.0:check` 通过（`BugInstance size is 0`、`Error size is 0`）。

本轮浏览器已渲染 70、110、137 座布局。新增教室配置到显示 ≤10 分钟、双副本吞吐及 CodeArts 测试计划仍待验证。

### D-NFR-04-T2 内部位置映射准确率验收

对应任务 TASK-71279225、验收用例 D-NFR-04-T2：在 100 座布局下核验内部位置（`posId`）与可见座位键（`seatKey`）映射准确率 100%。

| 步骤 | 输入与操作 | 预期 |
| --- | --- | --- |
| 1 | 安装 10×10、容量 100 的已发布布局，位置 ID 为 `internal-pos-001` 至 `internal-pos-100`，坐标 `x=col-0.5`、`y=row-1` | 布局与 100 个位置初始化成功 |
| 2 | 应用一帧覆盖全部 100 座、`SIMULATED` 来源的有效帧，四态按 `AVAILABLE/OCCUPIED/RESERVED_BY_ITEM/UNKNOWN` 轮换 | 投影处理返回 `APPLIED` |
| 3 | 连续两次请求 IF-D-01 座位详情 | 两次返回不同 `X-Page-Id`，各含 100 个随机 `seatKey` 且两页键集合互不重叠 |
| 4 | 依据每页保存的 `seatKey→posId` 映射逐座核对响应中的 `x`、`y`、`displayState` | 每页 100 个键与 100 个内部位置 1:1 对应；两页共 200 个映射点全部准确（100%） |
| 5 | 检查响应字段与原文 | `seats` 元素仅含 `seatKey/x/y/displayState`；响应原文不出现任何内部 `posId` |

执行记录（2026-12-16）：定向 `mvn -B -ntp -Dtest=MappingAccuracyAcceptanceTest test` 通过（`Tests run: 1, Failures: 0, Errors: 0, Skipped: 0`）；全量 `mvn -B -ntp clean verify` 通过（`Tests run: 153, Failures: 0, Errors: 0, Skipped: 0`）；SpotBugs `0` 告警。

2026-12-27 补测完成 100 座固定样例及本机 6 间教室 728 个节点与接口坐标、状态的比对。共享环境中与物理座位逐点核准仍待执行。

### D-NFR-05-T2 四态正确率与乱序覆盖核验

对应任务 TASK-71279228、验收用例 D-NFR-05-T2：核验四态正确率 100% 且乱序帧覆盖为 0。

| 步骤 | 输入与操作 | 预期 |
| --- | --- | --- |
| 1 | 安装 3×4、容量 12 的已发布布局，以 `SIMULATED` 来源连续应用 4 帧四态轮换数据（每帧覆盖全部 12 座并包含 `FREE/OCCUPIED/RESERVED_BY_ITEM/UNCONFIRMED` 四态，采集时刻递增 10 秒） | 每帧返回 `APPLIED`；每次详情逐座核对 12 座四态与坐标，4 帧共 48/48 正确（100%） |
| 2 | 在最新帧（采集时刻 `NOW-30s`）之后依次投递：更早采集时刻帧（聚合版本更高）、同采集时刻但聚合版本更高的帧、相同 `eventId` 重复帧、布局版本高于当前 `layout_head` 的帧 | 分别返回 `LATE`、`LATE`、`DUPLICATE`、`LAYOUT_NOT_READY`，均不写入投影 |
| 3 | 每次乱序投递后读取详情，逐座对比最新帧状态并核对 `latestCaptureTime`、`source` 与 `invalid` | 4 次共 48/48 座位保持最新帧状态，乱序覆盖数 0；`latestCaptureTime` 仍等于最新帧采集时刻，`source=SIMULATED`，`invalid=null` |
| 4 | 汇总全部 96 条逐座核验记录并检查响应字段白名单与原文 | 一致 96/96（100%）；`seats` 仅含 `seatKey/x/y/displayState`，原文不泄露内部 `posId` |

执行记录（2026-12-16）：定向 `mvn -B -ntp -Dtest=StateAccuracyAcceptanceTest test` 通过（`Tests run: 1, Failures: 0, Errors: 0, Skipped: 0`）；全量 `mvn -B -ntp clean verify` 通过（`Tests run: 153, Failures: 0, Errors: 0, Skipped: 0`）；SpotBugs `0` 告警。

原用例覆盖后端时序。2026-12-27 补测已核对 C 与 D 可用数，正式全链路观测时间对齐仍待执行。

### D-NFR-08-T2 越权请求拒绝核验

对应任务 TASK-71279239、验收用例 D-NFR-08-T2：核验越权请求 100% 被拒绝且不访问布局、不签发页面。

| 步骤 | 输入与操作 | 预期 |
| --- | --- | --- |
| 1 | 依次发起 7 类越权详情请求：未认证（无 Principal，同时伪造 `X-User-Id`/`X-Role`/`X-Operator-Ref`/`X-Room-Allowed` 头）、非学生角色（TEACHER）、学生缺对象授权、无资格结果、资格状态 `CLOSED`、请求时段 `S2` 与资格时段 `S1` 不匹配、资格已过 `validTo` | 7/7 全部拒绝（100%）：未认证返回 HTTP 401/业务码 40101，其余返回 HTTP 403/40301 或 40302 |
| 2 | 检查每个拒绝响应 | 响应体仅含 `code/message/traceId/data` 且 `data=null`，回传 `X-Trace-Id`，无 `X-Page-Id`，不包含 `seatKey` 或内部 `posId` |
| 3 | 检查链路副作用 | 布局台账 `Catalog` 查询次数为 0、页面映射为空，7 条拒绝均写入脱敏审计且业务码与房间匹配，未认证记录 `caller=null` |
| 4 | 发起已授权学生请求作为正向对照 | 返回 HTTP 200、业务码 0，签发 `X-Page-Id` 与 2 个 `seatKey`，布局台账查询 1 次，审计条数不增加 |

执行记录（2026-12-16）：定向 `mvn -B -ntp -Dtest=UnauthorizedAccessAcceptanceTest test` 通过（`Tests run: 1, Failures: 0, Errors: 0, Skipped: 0`）；全量 `mvn -B -ntp clean verify` 通过（`Tests run: 153, Failures: 0, Errors: 0, Skipped: 0`）；SpotBugs `0` 告警。

2026-12-27 补测已覆盖本机前端路由和 D 接口拒绝。生产认证和 MySQL 审计表逐条核验待执行。

### D-NFR-05-T4 观测时间、可用数与来源标识场景核验

对应任务 TASK-71279230、验收用例 D-NFR-05-T4：在模块 D 侧按联调场景比对 `latestCaptureTime`、可用座位数与 `source`。

| 场景 | 输入与操作 | 预期（观测时间 / 来源 / 可用数 / 四态） |
| --- | --- | --- |
| 1 无观测 | 布局刚初始化、尚未收到有效帧 | `null` / `null` / `0` / 全部 `UNCONFIRMED` |
| 2 模拟观测 | 应用 `SIMULATED` 帧（CAM1，采集时刻 `NOW-50s`，2 `AVAILABLE`、1 `OCCUPIED`、1 `RESERVED_BY_ITEM`） | `NOW-50s` / `SIMULATED` / `2` / `FREE×2`、`OCCUPIED`、`RESERVED_BY_ITEM` |
| 3 实时观测 | 应用更晚的 `LIVE` 帧（CAM2，采集时刻 `NOW-40s`，3 `AVAILABLE`、1 `OCCUPIED`） | `NOW-40s` / `LIVE` / `3` / `FREE×3`、`OCCUPIED` |
| 4 实时帧含无效座位 | 应用更晚的 `LIVE` 帧（CAM2，采集时刻 `NOW-30s`，1 `AVAILABLE`、1 `OCCUPIED`、1 `RESERVED_BY_ITEM`、1 `UNKNOWN(valid=false)`） | `NOW-30s` / `LIVE` / `1` / `FREE`、`OCCUPIED`、`RESERVED_BY_ITEM`、`UNCONFIRMED` |
| 5 回到模拟来源 | 应用更新的 `SIMULATED` 帧（CAM1，采集时刻 `NOW-20s`，1 `OCCUPIED`、3 `AVAILABLE`） | `NOW-20s` / `SIMULATED` / `3` / `OCCUPIED`、`FREE×3` |

执行记录（2026-12-16）：定向 `mvn -B -ntp -Dtest=ObservationSourceAcceptanceTest test` 通过（`Tests run: 1, Failures: 0, Errors: 0, Skipped: 0`），5 个场景的来源标识、观测时间、可用数、四态均 5/5 匹配；全量 `mvn -B -ntp clean verify` 通过（`Tests run: 153, Failures: 0, Errors: 0, Skipped: 0`）；SpotBugs `0` 告警。

本用例用 D 侧预设场景验证。后续本机联调补充了模拟来源、时段、采集时间显示和 C/D 空座数核对。

### D-NFR-09-T2 布局切换端侧兼容性验收

`FrontendLayoutCompatibilityAcceptanceTest` 在 H2 投影、MockMvc 详情接口与真实 `ProjectionSyncService` 上模拟同一教室从 2×3（6 座）切换为 3×4（12 座），验证端侧无需改页面代码的接口契约稳定性：

| 步骤 | 输入 | 预期 |
| --- | --- | --- |
| 1 | `B2-E405` 初始布局 v1（2×3，6 座）与应用完整的 `SIMULATED` 帧 | 详情 200，`layoutVersion=1`、6 座坐标与四态准确、`source=SIMULATED`、`latestCaptureTime` 与帧一致 |
| 2 | 投递 `layout.changed` 到 v2（3×4，12 座） | 同步返回 `APPLIED`；同一接口请求 `layoutVersion=2`、12 座全部 `UNCONFIRMED`、`source/latestCaptureTime/invalid=null` |
| 3 | 应用 v2 完整 `LIVE` 帧 | 详情 `source=LIVE`、`latestCaptureTime` 更新、12 座四态与坐标匹配新布局 |
| 4 | 对比三次响应的协议结构与映射 | 详情固定 8 字段、座位固定 4 字段，跨版本字段集合完全一致；每页映射覆盖当前版本全部位置，响应不含任何内部 `posId` |

执行记录（2026-12-17，本地 Windows）：定向 `mvn -B -ntp -Dtest=FrontendLayoutCompatibilityAcceptanceTest test` 通过（`Tests run: 1, Failures: 0, Errors: 0, Skipped: 0`）；全量 `mvn -B -ntp clean verify` 通过（`Tests run: 153, Failures: 0, Errors: 0, Skipped: 0`）；SpotBugs 检查 `BugInstance size is 0`、`Error size is 0`；`git diff --check` 通过。

2026-12-27 补测用可控 SSE 触发换版，确认清除原有选中态并重载新布局。共享环境的真实换版演练仍待执行。

### D-NFR-11-T2 源码、配置与接口文档清单核对

`DeliveryChecklistAcceptanceTest` 对交付前清单做静态可复核核对：

| 核对项 | 检查内容 | 结果 |
| --- | --- | --- |
| 源码与分层 | `src/main/java/cn/edu/cumt/seatmap` 文件均位于 `api/application/domain/infrastructure` 或 `SeatMapConfiguration`，关键类齐全 | 通过 |
| 构建与配置 | `pom.xml` Java 21、`-Xlint:all -Werror`；`seatmap.page-ttl` 默认 `PT10M`、`seatmap.layout-recheck` 默认 `PT2S`、`seatmap.service-version` 默认 `dev`、`seatmap.kafka.error-handler-enabled` 默认 `true`、`seatmap.kafka.dlt-module` 默认 `d`、500ms 间隔最多 2 次重试、模块名正则 `[a-z0-9-]{1,16}` | 与 README 一致 |
| 接口文档 | `contracts/openapi/module-d.yaml` 冻结 4 个操作 `IF_D_01`、`IF_D_02`、`IF_D_03`、`D_API_05`，详情/回放响应结构、座位字段与四态枚举齐全 | 文档条目齐全 |
| 公共契约 | `contracts/common/` 5 份公共契约存在；`contracts/asyncapi/topics.csv` 含 D 消费组与 `.dlt.<module>` 的 3 个订阅主题 | 与 README 一致 |
| 数据库迁移 | 仓库内 D 的 3 份冻结迁移及 7 张表建表语句齐全 | 未修改迁移 |

当前 IF-D-01、IF-D-02、D-API-05、IF-D-03 分别由 `DetailController`、`StreamController`、`FeedbackContextController`、`ReplayController` 提供。TN-D-011 的洁净部署与回滚仍需授权环境。

执行记录（2026-12-17，本地 Windows）：定向 `mvn -B -ntp -Dtest=DeliveryChecklistAcceptanceTest test` 通过（`Tests run: 1, Failures: 0, Errors: 0, Skipped: 0`）；全量 `mvn -B -ntp clean verify` 通过（`Tests run: 153, Failures: 0, Errors: 0, Skipped: 0`）；SpotBugs 检查 `BugInstance size is 0`、`Error size is 0`；`git diff --check` 通过。

已补充本机前端构建和隔离服务验证。洁净环境独立部署、外部归档签审与 TestPlan 录入待完成。

### D-04-T3 过期警示与选座传参验收（TC-D-005/006/010）

在 D-API-05 与详情快照链路上补充组合验收用例：

- `ExpiryWarningAcceptanceTest`（TC-D-005/010）：采集时间早于当前超过 90 秒时详情返回 `invalid.type=STALE`、`since=过期时刻`、全部座位 `UNCONFIRMED` 且 `FREE=0`，重复读取不延长有效期；采集时刻恰好 90 秒时保持四态且无 `invalid`；发送 `STREAM_LOST` 信号后从应用到详情响应实测 < 1000ms，展示 `invalid` 且全部降级；仅收到恢复信号后 `invalid` 清除但座位仍为 `UNCONFIRMED`，必须收到采集时间晚于恢复信号的新有效帧才恢复四态。
- `FeedbackContextAcceptanceTest#tcD006SelectingDifferentSeatsRestoresRoomLayoutPositionAndObservationTimeAndClosedRoomHasNoEntry`（TC-D-006）：同一页面选择两个不同 `seatKey` 签发的上下文分别还原对应内部位置、教室、布局版本、真实观测时间与来源；教室不可用时返回 40302 且不签发上下文、不新增签发记录。

执行记录（2026-12-17，本地 Windows）：定向 `mvn -B -ntp -Dtest=ExpiryWarningAcceptanceTest,FeedbackContextAcceptanceTest test` 通过 14 项（`ExpiryWarningAcceptanceTest` 1 项、`FeedbackContextAcceptanceTest` 13 项，0 failures/errors/skipped）；全量 `mvn -B -ntp clean verify` 通过 169 项（0 failures/errors/skipped）；SpotBugs 检查 `BugInstance size is 0`、`Error size is 0`。

2026-12-27 已补测浏览器订阅、选位、与 E 的反馈联动。正式 1 秒时延验收、共享环境、TestPlan 与签审待执行。

### D-NFR-08-T1 学生越权操作拒绝验收（D 服务范围）

`StudentAdminAttemptsAcceptanceTest` 验证学生账号调用 D 服务接口：

- 访问非空闲教室详情：IF-D-01 返回 403 与业务码 40302，统一错误信封 `data=null`、无 `X-Page-Id`，资格未通过时不读取布局，记录 `ROOM_UNAVAILABLE` 脱敏审计。
- 调用管理员历史回放：IF-D-03 返回 403 与业务码 40301，统一错误信封、无 `X-Page-Id`，记录 `FORBIDDEN` 脱敏审计且不触发历史帧/历史布局查询。

执行记录（2026-12-17，本地 Windows）：定向 `mvn -B -ntp -Dtest=StudentAdminAttemptsAcceptanceTest test` 通过 1 项（0 failures/errors/skipped）；全量 `mvn -B -ntp clean verify` 通过 162 项（0 failures/errors/skipped）；SpotBugs 检查 `BugInstance size is 0`、`Error size is 0`。

2026-12-27 已补测 D 页面及接口拒绝。A/B 管理接口写入拦截、生产网关、TestPlan 与组长签审仍需相应环境和授权。

### D-NFR-05-T3 TN-D-005 四态一致性验收归档

归档运行编号 `20261217-d-tn-d-005`，本地归档目录 `04-测试/20261217-d-tn-d-005/`，包含 `TN-D-005.md`、三组定向 Maven 原始日志、Surefire 报告与 SHA-256 清单；本地归档文件不提交到本仓库。

| 用例组 | 分支与提交 | 定向结果 | 核验指标 |
| --- | --- | --- | --- |
| D-NFR-05-T1 四态切换、乱序与换版 | `test/d-state-consistency` @ `d19b523` | 3 项通过 | 4 座连续 5 帧四态 20/20；重复/乱序覆盖 0 次；换版后旧帧被拒绝 |
| D-NFR-05-T2 四态正确率与乱序覆盖 | `test/d-four-state-accuracy` @ `775196a` | 1 项通过 | 12 座 4 帧四态 48/48；乱序后保持 48/48；合计 96/96 |
| D-NFR-05-T4 观测时间、可用数与来源 | `test/d-source-observation` @ `17c9d0c` | 1 项通过 | 5 个场景来源/时间/可用数/四态均 5/5 匹配 |

本机已补测 C 查询空座数与 D 详情、四态显示、色觉模拟及去色截图。共享环境、人工辨识和组长签审待执行。

### D-NFR-06-T3 TN-D-006 失效提示可靠性验收归档

归档运行编号 `20261217-d-tn-d-006`，本地归档目录 `04-测试/20261217-d-tn-d-006/`（含 `TN-D-006.md`、两组定向 Maven 原始日志、Surefire 报告与 SHA-256 清单；本地归档文件不提交到本仓库）。

| 用例组 | 分支与提交 | 定向结果 | 核验指标 |
| --- | --- | --- | --- |
| D-NFR-06-T1 失效/恢复信号 | `test/d-invalid-signal` @ `a2f9509` | 6 项通过 | 四类 `monitor.invalid` 均展示 `invalid` 并降级 `UNCONFIRMED`、`FREE=0`；未映射机位保守降级整室；恢复信号后需新有效帧才恢复四态 |
| D-NFR-06-T2 90 秒边界与 1 秒提示 | `test/d-invalid-latency` @ `a58738a` | 2 项通过 | 恰好 90 秒仍有效；超过 1ms 返回 `STALE` 与过期起点、`FREE=0`；`STREAM_LOST` 应用至详情响应 < 1000ms，连续 5 次读取保持失效提示 |

可控 SSE 样例覆盖失效、恢复和换版后的页面结果。正式时延、十间教室并发压测、TestPlan 与组长签审仍待执行。

### D-NFR-04-T3 TN-D-004 映射核查表归档

归档运行编号 `20261217-d-tn-d-004`，本地归档目录 `04-测试/20261217-d-tn-d-004/`（含 `TN-D-004.md`、定向 Maven 原始日志、Surefire 报告与 SHA-256 清单；本地归档文件不提交到本仓库）。

| 用例组 | 分支与提交 | 定向结果 | 核验指标 |
| --- | --- | --- | --- |
| D-NFR-04-T2 内部位置映射准确率 | `test/d-mapping-accuracy` @ `19a2f1d` | 1 项通过 | 100 座布局两页期望/实测合计 200/200（100%），错位 0；随机 `seatKey` 与内部 `posId` 一对一，坐标逐座匹配；响应不泄露内部 `posId` |

整体状态为**部分执行**。后端内部映射 200/200 通过。本机另验证了固定样例 100 个节点、真实接口 728 个节点及选位到反馈的联动。物理位置核准、共享环境、TestPlan 与签审仍待执行。

### D-NFR-09-T3 TN-D-009 布局扩展性回归归档

归档运行编号 `20261217-d-tn-d-009`，本地归档目录 `04-测试/20261217-d-tn-d-009/`（含 `TN-D-009.md`、两组定向 Maven 原始日志、Surefire 报告与 SHA-256 清单；本地归档文件不提交到本仓库）。

| 用例组 | 分支与提交 | 定向结果 | 核验指标 |
| --- | --- | --- | --- |
| D-NFR-09-T1 两类布局与模拟数据源 | `test/d-layout-extensibility` @ `49cf2d4` | 2 项通过 | `B3-D101`（1×6，6 座）与 `B3-D102`（4×5，20 座）经同一详情/事件链路正确显示与映射；非法容量/行列配置被领域校验拒绝 |
| D-NFR-09-T2 布局热切换端侧兼容性 | `test/d-layout-hot-switch` @ `1c56a2d` | 1 项通过 | v1（2×3，6 座）→ v2（3×4，12 座）切换后同一接口字段结构一致；v2 初始全 `UNCONFIRMED`，`LIVE` 帧后四态/来源/时间正确；映射覆盖新布局且不泄露 `posId` |

整体状态为**部分执行**。后端布局扩展、热切换回归及本机多种布局渲染已验证。双实例吞吐、共享环境、TestPlan 与签审待执行。

### D-NFR-08-T3 TN-D-008 权限测试日志归档

归档运行编号 `20261217-d-tn-d-008`，本地归档目录 `04-测试/20261217-d-tn-d-008/`（含 `TN-D-008.md`、两组定向 Maven 原始日志、Surefire 报告与 SHA-256 清单；本地归档文件不提交到本仓库）。

| 用例组 | 分支与提交 | 定向结果 | 核验指标 |
| --- | --- | --- | --- |
| 学生越权/无资格详情拒绝 | `test/d-unauthorized-denial` @ `673153a` | 1 项通过 | 7 类越权/无资格/过期/伪造身份头场景 7/7 被拒绝（100%），统一错误信封 `data=null`、无 `X-Page-Id`、无标识泄露、不读布局/不签发映射并记录脱敏审计；授权学生正向对照 200 |
| 管理员回放角色/教室范围校验 | `feat/d-replay` @ `f7490e1` | 1 项通过 | 非管理员/越范围角色被拒绝并写 `SECURITY_DENIED` 审计，合法管理员回放可用 |

整体状态为**部分执行**。D 页面路由及接口已在本机验证拒绝。A/B 管理操作、生产认证、审计逐项复核、TestPlan 与签审仍待执行。

### D-NFR-11-T3 TN-D-011 交付检查表归档

归档运行编号 `20261217-d-tn-d-011`，本地归档目录 `04-测试/20261217-d-tn-d-011/`（含 `TN-D-011.md`、定向 Maven 原始日志、Surefire 报告与 SHA-256 清单；本地归档文件不提交到本仓库）。

| 用例组 | 分支与提交 | 定向结果 | 核验指标 |
| --- | --- | --- | --- |
| D-NFR-11-T2 源码/配置/接口文档清单核对 | `test/d-delivery-checklist` @ `ffa10ac` | 1 项通过 | 源码分层与关键类、`pom.xml` Java 21/`-Xlint:all -Werror`、配置默认值与 README 一致、OpenAPI 4 操作/字段/四态枚举、公共契约 5 文件、3 个 D 订阅主题与 DLT 规则、3 份冻结迁移/7 张表均核对通过 |

整体状态为**部分执行**。服务有独立启动入口，前端已构建，隔离服务联调见开头。洁净环境独立部署、回滚、TestPlan 和签审仍待执行。

### D-NFR-01-T3 TN-D-001 前端性能报告归档

归档运行编号 `20261217-d-tn-d-001`，本地归档目录 `04-测试/20261217-d-tn-d-001/TN-D-001.md`（本地归档文件不提交到本仓库）。

| 用例组 | 计划检查内容 | 实际结果 | 原始数据 |
| --- | --- | --- | --- |
| D-NFR-01-T1 固定桌面/移动浏览器热缓存加载 100 座详情 | 记录浏览器首屏性能轨迹 | 未执行 | 无 |
| D-NFR-01-T2 采集首屏与详情接口耗时 | 首屏 P95 ≤ 500 ms、详情接口 P95 ≤ 200 ms | 未执行 | 无 |

整体状态：**BLOCKED / 未执行**（缺少授权性能环境，按 `tests/performance/README.md` 不在本地执行性能压测、不把设计容量当实测结果；不宣称 TN-D-001 通过）。

### D-NFR-02-T3 TN-D-002 同步日志归档

归档运行编号 `20261217-d-tn-d-002`，本地归档目录 `04-测试/20261217-d-tn-d-002/TN-D-002.md`（本地归档文件不提交到本仓库）。

| 用例组 | 计划检查内容 | 实际结果 | 原始数据 |
| --- | --- | --- | --- |
| D-NFR-02-T1 B 状态输出与前端虚拟座位渲染时间戳 | 按同帧配对 B 发布与渲染时刻 | 未执行 | 无 |
| D-NFR-02-T2 统计差值核验同步 P95 ≤ 1 秒 | B 发布至渲染 P95 ≤ 1 秒 | 未执行 | 无 |

整体状态：**BLOCKED / 未执行**（缺少正式 B 采样和授权性能环境，不将本地测试耗时当作 P95 实测结果；不宣称 TN-D-002 通过）。

### D-NFR-03-T3 TN-D-003 全链路报告归档

归档运行编号 `20261217-d-tn-d-003`，本地归档目录 `04-测试/20261217-d-tn-d-003/TN-D-003.md`（本地归档文件不提交到本仓库）。

| 用例组 | 计划检查内容 | 实际结果 | 原始数据 |
| --- | --- | --- | --- |
| D-NFR-03-T1 即时态与第二次入座采样帧至前端渲染全链路打点 | 保留采集、发布、渲染时刻 | 未执行 | 无 |
| D-NFR-03-T2 分组核验 P95 ≤ 4 秒 | 空闲/物品占座从即时采样起算、入座从第二次有效采样起算 | 未执行 | 无 |

整体状态：**BLOCKED / 未执行**（缺少正式 B/A 采样和授权性能环境，不在本地以替代耗时充当 P95 实测结果；不宣称 TN-D-003 通过）。

### D-NFR-07-T3 TN-D-007 可用性记录归档

归档运行编号 `20261217-d-tn-d-007`，本地归档目录 `04-测试/20261217-d-tn-d-007/TN-D-007.md`（本地归档文件不提交到本仓库）。

| 用例组 | 计划检查内容 | 实际结果 | 原始数据 |
| --- | --- | --- | --- |
| D-NFR-07-T1 反馈任务路径 | 设计接口约定并评审 | 路径已实现，待组内签审 | 见下文步骤 |
| D-NFR-07-T2 操作点击次数 | 选位至 E 反馈页 ≤ 3 次 | 本机通过，进入 2 次、默认类型第 3 次按钮点击提交 | `20261227-013111-feedback` |
| D-NFR-07-T4 四态截图 | 正常、红绿色觉障碍、灰度显示 | 已留图并核对文字与对比度，待人工签审 | `20261227-013053-browser` |

整体状态为**部分执行**。浏览器实测与人工验收分开归档。

### D-NFR-10-T3 TN-D-010 压测分项报告归档

归档运行编号 `20261217-d-tn-d-010`，本地归档目录 `04-测试/20261217-d-tn-d-010/TN-D-010.md`（本地归档文件不提交到本仓库）。

| 用例组 | 计划检查内容 | 实际结果 | 原始数据 |
| --- | --- | --- | --- |
| D-NFR-10-T1 30000 QPS 分期压测 | 首轮纯查询/业务链路，二期叠加十路视频混合压测 | 未执行 | 无 |
| D-NFR-10-T2 详情接口分项指标 | 详情 P95 ≤ 200 ms、成功率 ≥ 99.9% | 未执行 | 无 |

整体状态：**BLOCKED / 未执行**（按 `tests/performance/README.md` 性能测试仅在授权环境执行，缺少独立负载机、100 室 × 100 座数据与持续 30 分钟压测环境；不宣称 TN-D-010 通过）。

### D-NFR-07-T1 学生座位反馈任务路径与接口约定（待组内评审）

目标：学生从详情页点选具体座位到进入 E 反馈页不超过 2 次点击、到 E 反馈页实际提交不超过 3 次点击，链路不泄露内部位置编号。

| 步骤 | 学生操作 / 点击计数 | 调用与数据 | 预期页面行为 |
| --- | --- | --- | --- |
| 1 | 从 C 查询或 D 博学楼导览进入详情页 | `GET /api/v1/seatmap/rooms/{roomId}?date=&slot=`（IF-D-01） | 展示无编号座位（`seatKey/x/y/displayState`）与公告时段、来源、最新采集时间。失效提示存在时展示不可用标识 |
| 2 | 点击目标座位（第 1 次点击） | 读取当前页 `seatKey` 与 `layoutVersion`。`restricted=true` 显示暂停推荐安全提示 | 选中该座位并保留教室、布局版本、真实观测时间。闭室或资格失效时页面无反馈入口 |
| 3 | 点击“手动反馈此座位”（第 2 次点击） | `POST /api/v1/seatmap/rooms/{roomId}/feedback-contexts`（D-API-05），携带 `X-Page-Id`、`Idempotency-Key` 与请求体 `{seatKey, layoutVersion}` | D 复核本人/会话/页面/资格/布局与临时键，返回 `ctx` 与 `expiresAt`（AEAD 密文，默认 10 分钟有效）。接口接受 `observedAt=null` 的场景与页面入口分开。UI-21 仅对已确认空闲且 `restricted=false` 的座位启用反馈 |
| 4 | 跳转 E 反馈页（进入反馈页累计 2 次点击），在 E 页面点击提交（第 3 次点击，实际提交累计 3 次） | `GET /feedback/new?ctx=<opaque>`（IF-D-04），由 E 的 UI-23 接手调用 IF-E-01 | 页面文案、日志、埋点不记录、不展示完整 `ctx`（密文仍是 E 接口接受的完整凭据）。访问日志对查询参数脱敏，排查问题使用 `traceId`。URL/页面不展示内部 `posId` 或令牌明文 |

页面刷新、换版、闭室或会话失效后要重新读取详情或重新签发。D 只签发上下文，E 接收反馈。计数从点座位开始，进入反馈页为第 2 次点击。默认类型下填写说明后，提交按钮是第 3 次点击。文字输入、软键盘和另选反馈类型未纳入此三次按钮点击。

本机验证记录见开头的 M2 补测表，组内正式签审仍待完成。

### D-02-T1 四态图例与色彩、图标

从 Chrome 渲染后的 SVG 图标前景色与座位底色计算相对亮度。灰度和绿色盲模拟下仍有图形、图例文字及可访问名称。

| displayState | 图例 | 座位图标 | 图标色 | 底色 | 图标对比度 |
| --- | --- | --- | --- | --- | --- |
| `FREE` | 空闲 | 对勾 | `#096047` | `#caf1de` | 6.18∶1 |
| `OCCUPIED` | 有人就座 | 人形 | `#365c91` | `#dce9fa` | 5.52∶1 |
| `RESERVED_BY_ITEM` | 物品占座 | 书包 | `#844c08` | `#ffedc7` | 6.03∶1 |
| `UNCONFIRMED` | 暂未确认 | 问号 | `#506070` | `#edf0f3` | 5.65∶1 |

座位热区最小 44×44 CSS px。`restricted=true` 叠加独立锁标和“暂停推荐”提示，四态统计保持不变。限制缺失时显示“!”和待核提示，其中空闲座位使用灰色并禁止反馈。学生 DOM 和图例不显示内部编号。

### SYS-NFR-11 / TN-SYS-011 系统交互与易用性联合验收记录

归档运行编号 `20261217-tn-sys-011`，本地归档目录 `04-测试/20261217-tn-sys-011/TN-SYS-011.md`（本地归档文件不提交到本仓库）。

| 核验项 | 计划检查内容 | 实际结果 |
| --- | --- | --- |
| 无编号四态图例 | 普通、色觉模拟、灰度下均可区分四态 | 已核对 D 座位图 DOM、三套截图与对比度，待人工签审 |
| ≤3 次点击反馈 | 选位至 E 反馈页 ≤3 次 | 本机 2 次进入，默认类型第 3 次按钮点击提交 |
| 禁入提示 | 非开放与闭室 | 本机 40302 拒绝，闭室事件样例触发清图及终止跳转 |
| 语音/Agent 异常回退 | 转写异常可澄清或返回普通筛选 | 未执行 |

整体状态为**部分执行**。语音与 Agent 回退、共享环境和生产认证仍需联合验收。

### D-NFR-04-T1 布局坐标与渲染节点比对记录

- 后端坐标与位置映射比对证据：PR #197（100 座布局两页合计 200/200 坐标/映射一致，错位 0，响应不泄露内部 `posId`）与 PR #205（v1 2×3 6 座→v2 3×4 12 座热切换后坐标与 8/4 字段结构一致）；本地归档见 PR #218 / `04-测试/20261217-d-tn-d-004/TN-D-004.md`。
- 2026-12-27 前端补测完成 100 座固定坐标及 728 个本机服务返回坐标的 SVG 比对，见本机补测表。

### D-NFR-01-T1 在固定桌面/移动浏览器热缓存环境加载 100 座位教室详情 验收状态记录

- CodeArts 任务：`TASK-71279215`；关联 Issue：#250；Story：`STORY-71277553`；需求与测试：NFR-D-001 / TN-D-001
- 关联归档报告 PR：#228（归档结论已在仓库 README 记录；本地原始归档未提交）

| 步骤 | 内容 | 预期结果 | 实际结果 |
| --- | --- | --- | --- |
| 1 | 准备固定数据、时钟与 100 座/多室测试数据 | 数据与版本固定可复核 | 未执行 |
| 2 | 在授权/真实环境执行压测或渲染采样 | 按需求核验指标并留存原始日志 | 未执行 |

整体状态为 **BLOCKED / 未执行**。仍缺经批准的性能与负载环境。按 `tests/performance/README.md` 在设计评审和资源预算获批后执行，本机交互耗时仅作调试参考。

验收环境与样本约定（计划，尚未执行，待前端与性能评审确认）：
- 桌面浏览器：Chrome 稳定版 ≥ 120，桌面视口 1440×900（记录实际完整版本号与操作系统）。
- 移动浏览器：Android Chrome 稳定版 ≥ 120 与 iOS Safari ≥ 17，移动视口 390×844（记录实际完整版本号与设备型号）。
- 热缓存预热：正式计时前先完成同源静态资源加载与至少一次 IF-D-01 请求，使浏览器缓存、HTTP 连接及服务端连接池进入热态；预热请求不计入首屏与接口耗时统计。
- 100 座样本：固定单教室 100 座（10×10）布局 v1 与固定 B 观测/资格夹具，记录 layoutVersion、数据生成脚本摘要与缓存策略，供 D-NFR-01-T3 归档报告复用。

### D-NFR-01-T2 采集首屏与详情接口耗时核验首屏 P95≤500ms 且接口 P95≤200ms 验收状态记录

- CodeArts 任务：`TASK-71279216`；关联 Issue：#251；Story：`STORY-71277553`；需求与测试：NFR-D-001 / TN-D-001
- 关联归档报告 PR：#228（归档结论已在仓库 README 记录；本地原始归档未提交）

| 步骤 | 内容 | 预期结果 | 实际结果 |
| --- | --- | --- | --- |
| 1 | 准备固定数据、时钟与 100 座/多室测试数据 | 数据与版本固定可复核 | 未执行 |
| 2 | 在授权/真实环境执行压测或渲染采样 | 按需求核验指标并留存原始日志 | 未执行 |

整体状态为 **BLOCKED / 未执行**。仍缺经批准的性能与负载环境。按 `tests/performance/README.md` 在设计评审和资源预算获批后执行，本机交互耗时仅作调试参考。

验收环境与样本约定（计划，尚未执行，待前端与性能评审确认）：
- 桌面浏览器：Chrome 稳定版 ≥ 120，桌面视口 1440×900（记录实际完整版本号与操作系统）。
- 移动浏览器：Android Chrome 稳定版 ≥ 120 与 iOS Safari ≥ 17，移动视口 390×844（记录实际完整版本号与设备型号）。
- 热缓存预热：正式计时前先完成同源静态资源加载与至少一次 IF-D-01 请求，使浏览器缓存、HTTP 连接及服务端连接池进入热态；预热请求不计入首屏与接口耗时统计。
- 100 座样本：固定单教室 100 座（10×10）布局 v1 与固定 B 观测/资格夹具，记录 layoutVersion、数据生成脚本摘要与缓存策略，供 D-NFR-01-T3 归档报告复用。

### D-NFR-02-T1 记录模块B状态输出与前端虚拟座位渲染时间戳 验收状态记录

- CodeArts 任务：`TASK-71279218`；关联 Issue：#252；Story：`STORY-71277554`；需求与测试：NFR-D-002 / TN-D-002
- 关联归档报告 PR：#230（归档结论已在仓库 README 记录；本地原始归档未提交）

| 步骤 | 内容 | 预期结果 | 实际结果 |
| --- | --- | --- | --- |
| 1 | 准备固定数据、时钟与 100 座/多室测试数据 | 数据与版本固定可复核 | 未执行 |
| 2 | 在授权/真实环境执行压测或渲染采样 | 按需求核验指标并留存原始日志 | 未执行 |

整体状态为 **BLOCKED / 未执行**。仍缺经批准的性能与负载环境。按 `tests/performance/README.md` 在设计评审和资源预算获批后执行，本机交互耗时仅作调试参考。

### D-NFR-02-T2 统计差值核验同步P95≤1秒 验收状态记录

- CodeArts 任务：`TASK-71279219`；关联 Issue：#253；Story：`STORY-71277554`；需求与测试：NFR-D-002 / TN-D-002
- 关联归档报告 PR：#230（归档结论已在仓库 README 记录；本地原始归档未提交）

| 步骤 | 内容 | 预期结果 | 实际结果 |
| --- | --- | --- | --- |
| 1 | 准备固定数据、时钟与 100 座/多室测试数据 | 数据与版本固定可复核 | 未执行 |
| 2 | 在授权/真实环境执行压测或渲染采样 | 按需求核验指标并留存原始日志 | 未执行 |

整体状态为 **BLOCKED / 未执行**。仍缺经批准的性能与负载环境。按 `tests/performance/README.md` 在设计评审和资源预算获批后执行，本机交互耗时仅作调试参考。

### D-NFR-03-T1 打通即时状态与第二次入座采样帧至前端渲染全链路打点 验收状态记录

- CodeArts 任务：`TASK-71279221`；关联 Issue：#254；Story：`STORY-71277555`；需求与测试：NFR-D-003 / TN-D-003
- 关联归档报告 PR：#232（归档结论已在仓库 README 记录；本地原始归档未提交）

| 步骤 | 内容 | 预期结果 | 实际结果 |
| --- | --- | --- | --- |
| 1 | 准备固定数据、时钟与 100 座/多室测试数据 | 数据与版本固定可复核 | 未执行 |
| 2 | 在授权/真实环境执行压测或渲染采样 | 按需求核验指标并留存原始日志 | 未执行 |

整体状态为 **BLOCKED / 未执行**。仍缺经批准的性能与负载环境。按 `tests/performance/README.md` 在设计评审和资源预算获批后执行，本机交互耗时仅作调试参考。

### D-NFR-03-T2 分别测量即时态及第二次入座观测至渲染延迟核验 P95≤4秒 验收状态记录

- CodeArts 任务：`TASK-71279222`；关联 Issue：#255；Story：`STORY-71277555`；需求与测试：NFR-D-003 / TN-D-003
- 关联归档报告 PR：#232（归档结论已在仓库 README 记录；本地原始归档未提交）

| 步骤 | 内容 | 预期结果 | 实际结果 |
| --- | --- | --- | --- |
| 1 | 准备固定数据、时钟与 100 座/多室测试数据 | 数据与版本固定可复核 | 未执行 |
| 2 | 在授权/真实环境执行压测或渲染采样 | 按需求核验指标并留存原始日志 | 未执行 |

整体状态为 **BLOCKED / 未执行**。仍缺经批准的性能与负载环境。按 `tests/performance/README.md` 在设计评审和资源预算获批后执行，本机交互耗时仅作调试参考。

### D-NFR-07-T2 统计操作点击次数（≤3次） 验收状态记录

- CodeArts 任务：`TASK-71279235`；关联 Issue：#257；Story：`STORY-71277559`；需求与测试：NFR-D-007 / TN-D-007
- 关联归档报告 PR：#234（归档结论已在仓库 README 记录；本地原始归档未提交）

| 步骤 | 内容 | 预期结果 | 实际结果 |
| --- | --- | --- | --- |
| 1 | 准备前端页面与浏览器 | 可操作并保存证据 | 已构建生产包，Chrome 和 Edge 桌面及模拟手机视口可用 |
| 2 | 统计选位后的按钮点击 | ≤3 次进入反馈页 | 空闲座位 → 手动反馈此座位 → 提交反馈，第 2 次已进入 E，默认类型第 3 次按钮点击提交成功 |

本机记录见 `20261227-013111-feedback/checks.jsonl`。说明文字由自动化填入，未统计输入法和变更类型的额外操作。

### D-NFR-07-T4 生成正常、红绿色觉障碍、灰度三种显示的四态截图并逐态判读 验收状态记录

- CodeArts 任务：`TASK-71279237`；关联 Issue：#258；Story：`STORY-71277559`；需求与测试：NFR-D-007 / TN-D-007
- 关联归档报告 PR：#234（归档结论已在仓库 README 记录；本地原始归档未提交）

| 步骤 | 内容 | 预期结果 | 实际结果 |
| --- | --- | --- | --- |
| 1 | 准备前端页面与浏览器 | 可操作并保存证据 | 已构建生产包，Chrome 和 Edge 桌面及模拟手机视口可用 |
| 2 | 对照普通、绿色盲模拟及灰度截图 | 四态无需凭颜色识别 | 以对勾、人形、书包、问号逐态核对。四态图标对比度均 ≥ 4.5∶1 |

本机记录见 `20261227-013053-browser/`，桌面及 390 px 视口均保存了三套截图，仍待人工辨识签审。

### D-NFR-09-T4 对比1个与2个服务实例的详情查询吞吐 验收状态记录

- CodeArts 任务：`TASK-71279244`；关联 Issue：#259；Story：`STORY-71277561`；需求与测试：NFR-D-009 / TN-D-009
- 关联归档报告 PR：#220（归档结论已在仓库 README 记录；本地原始归档未提交）

| 步骤 | 内容 | 预期结果 | 实际结果 |
| --- | --- | --- | --- |
| 1 | 准备固定数据、时钟与 100 座/多室测试数据 | 数据与版本固定可复核 | 未执行 |
| 2 | 在授权/真实环境执行压测或渲染采样 | 按需求核验指标并留存原始日志 | 未执行 |

整体状态为 **BLOCKED / 未执行**。仍缺经批准的性能与负载环境。按 `tests/performance/README.md` 在设计评审和资源预算获批后执行，本机交互耗时仅作调试参考。

### D-NFR-10-T1 参与 30000 QPS 分期压测（首轮纯查询/业务链路，二期叠加十路视频） 验收状态记录

- CodeArts 任务：`TASK-71279245`；关联 Issue：#260；Story：`STORY-71277562`；需求与测试：NFR-D-010 / TN-D-010
- 关联归档报告 PR：#236（归档结论已在仓库 README 记录；本地原始归档未提交）

| 步骤 | 内容 | 预期结果 | 实际结果 |
| --- | --- | --- | --- |
| 1 | 准备固定数据、时钟与 100 座/多室测试数据 | 数据与版本固定可复核 | 未执行 |
| 2 | 在授权/真实环境执行压测或渲染采样 | 按需求核验指标并留存原始日志 | 未执行 |

整体状态为 **BLOCKED / 未执行**。仍缺经批准的性能与负载环境。按 `tests/performance/README.md` 在设计评审和资源预算获批后执行，本机交互耗时仅作调试参考。

### D-NFR-10-T2 统计教室座位详情接口核验 P95≤200ms 且成功率≥99.9% 验收状态记录

- CodeArts 任务：`TASK-71279246`；关联 Issue：#261；Story：`STORY-71277562`；需求与测试：NFR-D-010 / TN-D-010
- 关联归档报告 PR：#236（归档结论已在仓库 README 记录；本地原始归档未提交）

| 步骤 | 内容 | 预期结果 | 实际结果 |
| --- | --- | --- | --- |
| 1 | 准备固定数据、时钟与 100 座/多室测试数据 | 数据与版本固定可复核 | 未执行 |
| 2 | 在授权/真实环境执行压测或渲染采样 | 按需求核验指标并留存原始日志 | 未执行 |

整体状态为 **BLOCKED / 未执行**。仍缺经批准的性能与负载环境。按 `tests/performance/README.md` 在设计评审和资源预算获批后执行，本机交互耗时仅作调试参考。

### D-NFR-11-T1 复现数字孪生前端与同步服务独立部署 验收状态记录

- CodeArts 任务：`TASK-71279248`；关联 Issue：#262；Story：`STORY-71277563`；需求与测试：NFR-D-011 / TN-D-011
- 关联归档报告 PR：#224（归档结论已在仓库 README 记录；本地原始归档未提交）

| 步骤 | 内容 | 预期结果 | 实际结果 |
| --- | --- | --- | --- |
| 1 | 补齐同步服务启动入口、`application.yml`、运行期配置装配与健康检查 | 可独立启动并通过健康检查 | 已完成：`SeatMapServiceApplication` 启动入口、运行配置装配、316 项测试通过，本地 8084 `/actuator/health` 返回 200 `{"status":"UP"}`（见上节） |
| 2 | 洁净环境准备前端与同步服务部署清单并独立部署 | 构建版本、健康检查与交付清单可复核 | 未执行 |

整体状态为**部分完成**。前端构建、同步服务启动和本机隔离环境联调已执行。`deploy/local/` 是本地演示工具，待组长提供洁净环境、正式部署清单与回滚目标后再做 TN-D-011。
