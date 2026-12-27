import { hasLauncher } from '@/studio/context'
import type { RouteRecordRaw } from 'vue-router'

const routes: RouteRecordRaw[] = [
  {
    path: '/admin/resource/agent',
    name: 'resource-agent',
    component: () => import('./views/ResourceCopilotView.vue'),
    meta: {
      title: '智能核验助手',
      module: 'A',
      roles: ['RESOURCE_ADMIN'],
      navLabel: '智能核验助手',
      navOrder: 7,
    },
  },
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
    path: '/admin/resource/notices',
    name: 'resource-notices',
    component: () => import('./views/NoticeReviewView.vue'),
    meta: {
      title: '公告核验',
      module: 'A',
      roles: ['RESOURCE_ADMIN'],
      navLabel: '公告核验',
      navOrder: 8,
    },
  },
  {
    path: '/admin/resource/collection',
    name: 'resource-collection',
    component: () => import('./views/CollectionView.vue'),
    meta: { title:'教务采集',module:'A',roles:['RESOURCE_ADMIN'],navLabel:'教务采集',navOrder:9 },
  },
  {
    path: '/admin/resource/governance',
    name: 'resource-governance',
    component: () => import('./views/ResourceGovernanceView.vue'),
    meta: {
      title: '规则与审计',
      module: 'A',
      roles: ['RESOURCE_ADMIN'],
      navLabel: '规则与审计',
      navOrder: 11,
    },
  },
]

export default routes
