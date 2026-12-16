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
- 分层有效期：查询日期为当日的近实时缓存 60 秒（`campus.search.cache.hot-near-ttl-seconds`），未来日期的同日远期缓存 900 秒（`campus.search.cache.hot-far-ttl-seconds`）。
- 仅当全部候选为 `FRESH` 且可推荐空座已知时才写入热点缓存；降级、未知、监测过期结果不缓存，并在命中时按监测有效时限（`monitor.fresh-threshold-seconds`）校验过期条目的即时失效。
- 缓存是进程内事件，不落库、不延长 A 资格或 B 监测的有效期；多实例各自独立。
