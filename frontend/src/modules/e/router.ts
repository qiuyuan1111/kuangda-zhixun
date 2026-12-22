import type { RouteRecordRaw } from 'vue-router'

const routes: RouteRecordRaw[] = [
  {
    path: '/feedback/new',
    name: 'feedback-new',
    component: () => import('./views/FeedbackNewView.vue'),
    meta: {
      title: '提交反馈',
      module: 'E',
      roles: ['STUDENT'],
      navLabel: '提交反馈',
      navOrder: 10,
    },
  },
  {
    path: '/feedback/mine',
    name: 'feedback-mine',
    component: () => import('./views/FeedbackMineView.vue'),
    meta: {
      title: '我的反馈',
      module: 'E',
      roles: ['STUDENT'],
      navLabel: '我的反馈',
      navOrder: 20,
    },
  },
  {
    path: '/admin/governance/tickets',
    name: 'governance-tickets',
    component: () => import('./views/GovernanceTicketsView.vue'),
    meta: {
      title: '治理工单',
      module: 'E',
      roles: ['GOVERNANCE_ADMIN'],
      navLabel: '治理工单',
      navOrder: 10,
    },
  },
]

export default routes
