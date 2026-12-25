import { afterEach, describe, expect, it, vi } from 'vitest'
import router from '@/router'
import { archiveFor, launcherConfig, showPictures } from '@/studio/context'
import MonitorView from './MonitorView.vue'

// 使用公共路由和角色守卫，只把浏览器历史替换为内存历史。
vi.mock('vue-router', async (importOriginal) => {
  const actual = await importOriginal<typeof import('vue-router')>()
  return { ...actual, createWebHistory: actual.createMemoryHistory }
})

const path = '/admin/monitor'

afterEach(() => vi.unstubAllGlobals())

describe('B 监测页面入口', () => {
  it('监测管理员从首页进入监测页面，菜单和实际组件一致', async () => {
    vi.stubGlobal('document', { title: '' })
    vi.stubGlobal('localStorage', { getItem: () => 'MONITOR_ADMIN' })
    await router.push('/')
    const route = router.currentRoute.value
    expect(route.path).toBe(path)
    expect(route.meta).toMatchObject({ module: 'B', roles: ['MONITOR_ADMIN'], navLabel: '监测状态' })
    expect(route.matched[0]?.components?.default).toBe(MonitorView)
  })

  it.each(['STUDENT', 'RESOURCE_ADMIN', 'GOVERNANCE_ADMIN'])(
    '%s 直接访问监测页面时跳转至无权限页',
    async (role) => {
      vi.stubGlobal('document', { title: '' })
      vi.stubGlobal('localStorage', { getItem: () => role })
      await router.push('/403')
      await router.push(path)
      expect(router.currentRoute.value.path).toBe('/403')
      expect(router.currentRoute.value.query.from).toBe(path)
    },
  )
})

describe('本机联调与标准 API 隔离', () => {
  const setup = JSON.stringify({
    visionMode: 'ecs', pictures: false, archive: [],
    rooms: { TEST: { camera: 'unit', clip: 'clip', capacity: 1, grid: [[0, 0]] } },
  })

  it('缺少启动器时不请求本地索引和原始画面', async () => {
    const fetcher = vi.fn()
    vi.stubGlobal('fetch', fetcher)
    expect(showPictures).toBe(false)
    expect(await archiveFor('TEST')).toEqual([])
    expect(fetcher).not.toHaveBeenCalled()
  })

  it('限制联调开关的来源，忽略坏配置和非本机页面', () => {
    expect(launcherConfig('localhost', setup)).toMatchObject({ visionMode: 'ecs', pictures: false })
    expect(launcherConfig('127.0.0.1', setup).rooms?.TEST?.capacity).toBe(1)
    expect(launcherConfig('127.0.0.1', '{')).toEqual({})
    expect(launcherConfig('127.0.0.1', '{}')).toEqual({})
    expect(launcherConfig('campus.example', setup)).toEqual({})
  })
})
