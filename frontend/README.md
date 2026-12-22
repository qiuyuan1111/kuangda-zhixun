# frontend（校园智能寻座平台前端）

- 技术栈：Vue 3 + TypeScript + Vite + Vue Router + Pinia + Element Plus
- 端口：80（容器内由 Nginx 提供静态资源，经统一网关访问后端）
- 接口契约：`contracts/openapi/campus-openapi.yaml`（权威）及各模块 YAML
- 公共契约：`contracts/common/`

要求：学生端移动优先、管理端桌面优先；四态同时使用文字/图标，未知不是 0 空座；禁止学生端显示内部位置 ID；SSE 按 Fetch+Bearer 与断线重取快照实现；内部接口不由浏览器直调。页面、路由、权限和视觉设计文档由组长在组内另行分发，不在本仓库。

编码前先读根目录 `AGENTS.md`。前端代码只放在本目录，不直接连接各服务数据库。

## 本地开发与测试

```bash
cd frontend
npm install
npm run build
npm run test -- --run
npm run dev
```

模块页面放在 `src/modules/<模块>/`：`views/`、`api.ts`、`router.ts`。公共路由通过 `import.meta.glob('../modules/*/router.ts')` 自动注册，不需要改公共入口。公共布局、样式、角色和 API 客户端由组长维护；各组员 PR **只允许新增/修改自己的 `src/modules/<模块>/` 目录**，不要修改 `package.json`、`package-lock.json`、`vite.config.ts`、`src/router/`、`src/layouts/`、`src/stores/`、`src/api/`、公共组件或 `README.md`。需要新增依赖或修改公共组件时通知组长统一合入。

### 模块路由约定

每个模块的 `router.ts` 导出 `RouteRecordRaw[]`，在路由 `meta` 中声明：

```ts
meta: {
  title: '页面标题',
  module: 'C',
  roles: ['STUDENT'],
  navLabel: '寻座首页', // 可选：需要出现在左侧菜单时填写
  navOrder: 10,        // 可选：菜单排序
}
```

左侧菜单、根路径首页和角色拦截会自动根据 `meta.roles` / `navLabel` / `navOrder` 生成；新增页面不需要改 `AppShell.vue` 或 `src/router/index.ts`。

### TEST 演示代理

本地开发时由 Vite 代理转发 `/api/v1/governance`、`/api/v1/seatmap`、`/api/v1/search`、`/api/v1/resource`、`/api/v1/monitor` 到隔离环境，并把请求头 `X-Demo-Role` 映射为对应测试令牌：

```bash
FRONTEND_DEMO_STUDENT_TOKEN=... \
FRONTEND_DEMO_RESOURCE_ADMIN_TOKEN=... \
FRONTEND_DEMO_MONITOR_ADMIN_TOKEN=... \
FRONTEND_DEMO_GOVERNANCE_ADMIN_TOKEN=... \
npm run dev
```

也可以放在本地被忽略的 `.env.local` 中，变量名见 `.env.example`（兼容旧变量名 `FRONTEND_DEMO_GOV_ADMIN_TOKEN`）。不得把真实 token 写入仓库；正式环境由统一网关登录鉴权，本代理仅用于 TEST 演示。

E 模块演示页面：

- `/feedback/new`：学生提交反馈；无 ctx 时可从 B2-B204 空闲座位获取演示上下文。
- `/feedback/mine`：我的反馈列表。
- `/admin/governance/tickets`：治理工单查询、受理、核实、修复确认和关闭。

