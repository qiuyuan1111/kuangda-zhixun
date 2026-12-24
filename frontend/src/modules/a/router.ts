import type { RouteRecordRaw } from 'vue-router'

const routes: RouteRecordRaw[] = [
  {
    path: '/admin/resource/rooms',
    name: 'resource-rooms',
    component: () => import('./views/ResourceRoomsView.vue'),
    meta: {
      title: '教室管理',
      module: 'A',
      roles: ['RESOURCE_ADMIN'],
      navLabel: '教室管理',
      navOrder: 10,
    },
  },
]

export default routes
