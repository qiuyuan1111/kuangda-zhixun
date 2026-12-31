import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'
import { effectScope } from 'vue'
import { useStudentStore } from '@/modules/c/stores/student'
import { useSessionStore } from '@/stores/session'
import { accountKey, accountStorage, useGuideAccount } from '../accountMemory'
import { defaultGuideMemory, loadGuideMemory, saveGuideMemory, clearGuideMemory, GUIDE_MEMORY_STORAGE_KEY } from '../memory'

const records = new Map<string, string>()
const remembered = { ...defaultGuideMemory(), remember: true, region: 'RIGHT' as const, powerNear: true }
beforeEach(() => {
  setActivePinia(createPinia())
  records.clear()
  vi.stubGlobal('localStorage', {
    getItem: (key: string) => records.get(key) ?? null,
    setItem: (key: string, value: string) => records.set(key, value),
    removeItem: (key: string) => records.delete(key),
  })
})
afterEach(() => { vi.unstubAllGlobals(); vi.useRealTimers() })

describe('D 账户选座记忆', () => {
  it('只读本账号，旧公共键不迁移，清除互不影响', async () => {
    const a = await accountKey('student-alice')
    const b = await accountKey('student-bob')
    expect(a).not.toBe(b)
    expect(a).not.toContain('alice')
    const first = accountStorage(a, () => true)
    const second = accountStorage(b, () => true)
    records.set(GUIDE_MEMORY_STORAGE_KEY, JSON.stringify(remembered))
    expect(loadGuideMemory(first).remember).toBe(false)
    expect(saveGuideMemory(first, { ...remembered, note: 'secret' } as typeof remembered)).toBe(true)
    expect(records.get(a!)).not.toContain('secret')
    expect(loadGuideMemory(accountStorage(await accountKey('student-alice'), () => true))).toEqual(remembered)
    expect(loadGuideMemory(second).remember).toBe(false)
    saveGuideMemory(second, remembered)
    clearGuideMemory(first)
    expect(loadGuideMemory(first).remember).toBe(false)
    expect(loadGuideMemory(second)).toEqual(remembered)
  })
  it('未登录、浏览器拒绝存储及旧会话回调均降级', async () => {
    expect(accountStorage(await accountKey(''), () => true)).toBeNull()
    const key = await accountKey('student')
    expect(saveGuideMemory(accountStorage(key, () => false), remembered)).toBe(false)
    expect(records.size).toBe(0)
    vi.stubGlobal('localStorage', null)
    expect(saveGuideMemory(accountStorage(key, () => true), remembered)).toBe(false)
    expect(loadGuideMemory(accountStorage(key, () => true)).remember).toBe(false)
  })
  it('退出、换角色和到期均撤销旧助手，晚到的账户摘要不生效', async () => {
    const student = useStudentStore()
    const session = useSessionStore()
    const scope = effectScope()
    const reset = vi.fn()
    const account = scope.run(() => useGuideAccount(reset))!
    const login = () => student.applyAuth({ student: { id: 'a', studentNo: '', name: '', avatar: '', createdAt: '' },
      token: 'unit-only', expiresAt: new Date(Date.now() + 60000).toISOString() }, 'login')
    try {
      login()
      student.clearSession()
      await new Promise(resolve => setTimeout(resolve, 5))
      expect(account.key.value).toBeNull()
      login()
      await vi.waitFor(() => expect(account.key.value).toBeTruthy())
      const owner = account.key.value!
      expect(account.active(owner)).toBe(true)
      session.setRole('MONITOR_ADMIN')
      expect(account.active(owner)).toBe(false)
      vi.useFakeTimers()
      session.setRole('STUDENT')
      reset.mockClear()
      vi.advanceTimersByTime(60001)
      expect(account.active(owner)).toBe(false)
      expect(reset).toHaveBeenCalled()
    } finally { scope.stop() }
  })
})
