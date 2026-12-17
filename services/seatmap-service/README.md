# seatmap-service（模块 D：座位分布与数字孪生）

- 技术栈：Java / Spring Boot
- 端口：8084
- 接口契约：`contracts/openapi/module-d.yaml`
- 数据库：`database/seatmap/migration/`（`campus_seatmap`）
- 公共契约：`contracts/common/`、`contracts/asyncapi/`

职责边界：布局投影、四态归约与 SSE、座位图查询、反馈上下文令牌 AEAD、历史回放；SSE 使用 Fetch+Bearer、断线重取快照。详细设计文档由组长在组内另行分发，不在本仓库。

编码前先读根目录 `AGENTS.md`。AI 只可修改本目录和经确认的 `database/seatmap/` 新迁移。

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
- 快照只读 D 已有的 B 观测与 E 限制。采集时刻按 UTC 读取，年龄超过 90 秒后失效。缺失、非本时段、失效或恢复后未收到新帧的座位均为 `UNCONFIRMED`。限制未知时省略 `restricted`。后续任务接入事件刷新和 B、E 回查。C 的跨会话绑定待确认，当前按普通详情展示。
- 每次成功请求生成独立的 `X-Page-Id` 和随机 `seatKey`。Redis 原子保存整页映射，`seatmap.page-ttl` 默认 `PT10M`，不超过时段剩余时间。解析前须重新确认身份、资格及当前布局版本。旧版键不能在新版解析，旧映射由 TTL 清理。两个缓存默认时长均为本模块可调参数，待联调确认。

## 本地验证

在本目录使用 JDK 21 和 Maven 3.9 执行 `mvn clean verify`。默认测试通过 MockMvc 对照冻结样例，并在本机回环地址模拟 A 的 HTTP 响应。静态检查可执行 `mvn compile com.github.spotbugs:spotbugs-maven-plugin:4.10.5.0:check`。

单独执行 `mvn -Dtest=JdbcAccessAuditIT test` 需要本机隔离 MySQL 8.0.30+ 和空库 `campus_seatmap`。通过环境变量 `SEATMAP_TEST_MYSQL_PORT`、`SEATMAP_TEST_MYSQL_USER`、`SEATMAP_TEST_MYSQL_PASSWORD` 注入连接信息。测试只连接 127.0.0.1，会先检查空库，再执行并校验仓库内 D 的冻结迁移，复跑迁移并写入测试审计。禁止指向共享库或正式环境。

单独执行 `mvn -Dtest=DetailSnapshotIT test` 使用另一份隔离空库，沿用上述变量，另以 `SEATMAP_TEST_REDIS_PORT` 指向本机隔离 Redis。测试通过 MockMvc、测试身份和 HTTP 模拟的 A 服务驱动真实 D 查询链路，逐点比较两套布局，检查跨页、跨会话和换版隔离。此测试禁用布局短缓存以确定性地切换测试版本。
