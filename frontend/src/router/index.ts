import { createRouter, createWebHistory, type RouteRecordRaw } from 'vue-router'
import { readDemoRole, type DemoRole } from '@/stores/session'
import ForbiddenView from '@/views/ForbiddenView.vue'
import NotFoundView from '@/views/NotFoundView.vue'

declare module 'vue-router' {
  interface RouteMeta {
    title?: string
    module?: string
    roles?: DemoRole[]
    navLabel?: string
    navOrder?: number
  }
}

const moduleLoaders = import.meta.glob<{ default: RouteRecordRaw[] }>('../modules/*/router.ts', {
  eager: true,
})

const moduleRoutes = Object.values(moduleLoaders).flatMap((module) => module.default)

function firstAccessiblePath(role: DemoRole): string {
  const candidates = moduleRoutes
    .filter(
      (route) =>
        route.meta?.navLabel && (!route.meta.roles || route.meta.roles.includes(role)),
    )
    .sort((a, b) => (a.meta?.navOrder ?? 999) - (b.meta?.navOrder ?? 999))
  return candidates[0]?.path ?? '/403'
}

const routes: RouteRecordRaw[] = [
  {
    path: '/',
    redirect: () => firstAccessiblePath(readDemoRole()),
  },
  ...moduleRoutes,
  { path: '/403', name: 'forbidden', component: ForbiddenView, meta: { title: '无权限' } },
  { path: '/:pathMatch(.*)*', name: 'not-found', component: NotFoundView, meta: { title: '页面不存在' } },
]

const router = createRouter({
  history: createWebHistory(),
  routes,
})

router.beforeEach((to) => {
  const roles = to.meta.roles
  if (!roles) return true
  if (!roles.includes(readDemoRole())) {
    return { path: '/403', query: { from: to.fullPath } }
  }
  return true
})

router.afterEach((to) => {
  document.title = to.meta.title ? `${to.meta.title} · 校园智能寻座` : '校园智能寻座'
})

export default router
