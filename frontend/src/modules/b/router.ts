import type { RouteRecordRaw } from 'vue-router'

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

export default routes
