import { hasLauncher } from '@/studio/context'
import type { RouteRecordRaw } from 'vue-router'

const routes: RouteRecordRaw[] = [
  {
    path: '/admin/resource/rooms',
    name: 'resource-rooms',
    component: () => import('./views/ResourceRoomsView.vue'),
    meta: {
      title: hasLauncher ? '十路教室' : '教室管理',
      module: 'A',
      roles: ['RESOURCE_ADMIN'],
      navLabel: hasLauncher ? '十路教室' : '教室管理',
      navOrder: 10,
    },
  },
  {
    path: '/admin/resource/collection',
    name: 'resource-collection',
    component: () => import('./views/CollectionView.vue'),
    meta: { title:'教务采集',module:'A',roles:['RESOURCE_ADMIN'],navLabel:'教务采集',navOrder:9 },
  },
]

export default routes
