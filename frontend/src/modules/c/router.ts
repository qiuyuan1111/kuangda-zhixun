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
]

export default routes