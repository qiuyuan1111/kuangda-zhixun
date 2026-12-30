import type { RouteRecordRaw } from 'vue-router'

const routes: RouteRecordRaw[] = [
  {
    path: '/boxue',
    name: 'seatmap-boxue',
    component: () => import('./views/BoxueView.vue'),
    meta: {
      title: '博学楼导览',
      module: 'D',
      roles: ['STUDENT'],
      navLabel: '博学楼',
      navOrder: 15,
    },
  },
  {
    path: '/rooms/B2-B204',
    name: 'seatmap-room-demo',
    component: () => import('./views/SeatMapView.vue'),
    meta: {
      title: '座位分布',
      module: 'D',
      roles: ['STUDENT'],
      navLabel: '座位分布',
      navOrder: 30,
    },
  },
  {
    path: '/rooms/:roomId',
    name: 'seatmap-room',
    component: () => import('./views/SeatMapView.vue'),
    meta: {
      title: '座位分布',
      module: 'D',
      roles: ['STUDENT'],
    },
  },
  {
    path: '/admin/seatmap/replay',
    name: 'admin-seatmap-replay',
    component: () => import('./views/ReplayView.vue'),
    meta: {
      title: '历史回放',
      module: 'D',
      roles: ['MONITOR_ADMIN', 'GOVERNANCE_ADMIN'],
      navLabel: '历史回放',
      navOrder: 30,
    },
  },
]

export default routes
