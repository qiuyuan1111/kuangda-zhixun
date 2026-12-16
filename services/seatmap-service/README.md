# seatmap-service（模块 D：座位分布与数字孪生）

- 技术栈：Java / Spring Boot
- 端口：8084
- 接口契约：`contracts/openapi/module-d.yaml`
- 数据库：`database/seatmap/migration/`（`campus_seatmap`）
- 公共契约：`contracts/common/`、`contracts/asyncapi/`

职责边界：布局投影、四态归约与 SSE、座位图查询、反馈上下文令牌 AEAD、历史回放；SSE 使用 Fetch+Bearer、断线重取快照。详细设计文档由组长在组内另行分发，不在本仓库。

编码前先读根目录 `AGENTS.md`。AI 只可修改本目录和经确认的 `database/seatmap/` 新迁移。

## D-01 学生详情准入

`GET /api/v1/seatmap/rooms/{roomId}?date=2026-12-16&slot=S1` 对应 IF-D-01。此阶段交付可编译的 Spring MVC 控制器和准入用例，尚未提供独立启动入口。完整布局、页面映射和公共认证接入前，成功分支只通过测试替身验证。

1. `DetailController.IdentityResolver` 应从服务端已验证的身份上下文取得有效角色、脱敏主体引用和当前教室的对象授权结果。未认证返回空身份。禁止信任客户端身份头。
2. `SeatMapQuery` 先检查学生权限，再通过 `ResourceEligibilityClient` 以 SERVICE_D 身份调用 IF-A-02。调用方注入 A 的基地址、超时预算、服务凭证提供器及用例时钟。推荐参数不能改变准入结果。
3. 仅同一教室、教学日和时段的有效 `AVAILABLE` 结果可以调用 `SnapshotReader`。已公布的未来时段允许查询。当前按北京时间解释教学日，以 `validTo` 为失效边界。缺公告版本、缺有效起止时间或资格无法确认时，保守返回 HTTP 403 和业务码 40302。
4. 拒绝响应与契约声明的 `40001/40101/40301/40302/40401/40901/42901/50001/50301` 统一由 `DetailErrorAdvice` 输出 `data=null` 信封，并回传单一规范 UUID 的 `X-Trace-Id`；拒绝时不读取布局或签发页面键。`SnapshotReader` 的布局缺失、版本冲突和依赖不可用分别映射为 `40401/40901/50301`，清除失败链路不泄露异常原文。
5. `JdbcAccessAudit` 使用 D 库的 `display_audit_log` 追加脱敏记录。准入拒绝写 `ACCESS_DENIED` / `SECURITY_DENIED`，快照同步失败写 `SYNC_FAILED`。写入失败时保留拒绝结果并输出脱敏告警。

## 本地验证

在本目录使用 JDK 21 和 Maven 3.9 执行 `mvn clean verify`。默认测试通过 MockMvc 对照冻结样例，并在本机回环地址模拟 A 的 HTTP 响应。静态检查可执行 `mvn compile com.github.spotbugs:spotbugs-maven-plugin:4.10.5.0:check`。

单独执行 `mvn -Dtest=JdbcAccessAuditIT test` 需要本机隔离 MySQL 8.0.30+ 和空库 `campus_seatmap`。通过环境变量 `SEATMAP_TEST_MYSQL_PORT`、`SEATMAP_TEST_MYSQL_USER`、`SEATMAP_TEST_MYSQL_PASSWORD` 注入连接信息。测试只连接 127.0.0.1，会先检查空库，再执行并校验仓库内 D 的冻结迁移，复跑迁移并写入测试审计。禁止指向共享库或正式环境。
