import type { RouteRecordRaw } from 'vue-router'

const routes: RouteRecordRaw[] = [
  {
    path: '/search',
    name: 'search-home',
    component: () => import('./views/SearchHomeView.vue'),
    meta: {
      title: '寻座首页',
      module: 'C',
      roles: ['STUDENT'],
      navLabel: '寻座首页',
      navOrder: 10,
    },
  },
  {
    path: '/chat',
    name: 'agent-chat',
    component: () => import('./views/AgentChatView.vue'),
    meta: {
      title: '智能寻座对话',
      module: 'C',
      roles: ['STUDENT'],
      navLabel: '智能寻座',
      navOrder: 11,
    },
  },
]

export default routes