import type { RouteRecordRaw } from 'vue-router'
import { enabled } from './agent'

const routes: RouteRecordRaw[] = [
  {
    path: '/admin/monitor',
    name: 'monitor-status',
    component: () => import('./views/MonitorView.vue'),
    meta: {
      title: '监测状态',
      module: 'B',
      roles: ['MONITOR_ADMIN'],
      navLabel: '监测状态',
      navOrder: 10,
    },
  },
]

// The private launcher hosts B alone. Normal deployments keep their original routes.
const workbench: RouteRecordRaw[] = [
  { path: '/admin/monitor', redirect: '/admin/monitor/agent' },
  {
    path: '/admin/monitor/agent',
    name: 'b-monitor-agent',
    component: () => import('./views/AgentView.vue'),
    meta: { title: '监测助手', module: 'B', roles: ['MONITOR_ADMIN'], navLabel: '监测助手', navOrder: 10 },
  },
]

export default enabled ? workbench : routes
