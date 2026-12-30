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
  {
    path: '/admin/governance/reports',
    name: 'governance-reports',
    component: () => import('./views/GovernanceReportsView.vue'),
    meta: { title: '运营报告', module: 'E', roles: ['GOVERNANCE_ADMIN'], navLabel: '运营报告', navOrder: 20 },
  },
  {
    path: '/admin/governance/health-events',
    name: 'governance-health-events',
    component: () => import('./views/HealthEventsView.vue'),
    meta: { title: '健康事件', module: 'E', roles: ['GOVERNANCE_ADMIN'], navLabel: '健康事件', navOrder: 21 },
  },
  {
    path: '/admin/governance/statistics',
    name: 'governance-statistics',
    component: () => import('./views/GovernanceStatisticsView.vue'),
    meta: { title: '分类统计', module: 'E', roles: ['GOVERNANCE_ADMIN'], navLabel: '分类统计', navOrder: 22 },
  },
  {
    path: '/admin/governance/relations',
    name: 'governance-relations',
    component: () => import('./views/GovernanceRelationsView.vue'),
    meta: { title: '关联处置', module: 'E', roles: ['GOVERNANCE_ADMIN'], navLabel: '关联处置', navOrder: 23 },
  },
  {
    path: '/admin/governance/agent',
    name: 'governance-agent',
    component: () => import('./views/GovernanceAgentView.vue'),
    meta: { title: '治理助手', module: 'E', roles: ['GOVERNANCE_ADMIN'], navLabel: '治理助手', navOrder: 24 },
  },
]

export default routes
