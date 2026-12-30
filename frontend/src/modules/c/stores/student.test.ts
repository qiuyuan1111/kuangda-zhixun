import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'
import { useStudentStore, validateRegistration } from './student'

class MemoryStorage {
  private map = new Map<string, string>()
  getItem(key: string) { return this.map.get(key) ?? null }
  setItem(key: string, value: string) { this.map.set(key, value) }
  removeItem(key: string) { this.map.delete(key) }
  keys() { return [...this.map.keys()] }
  clear() { this.map.clear() }
}

const profile = {
  id: 'u-1',
  studentNo: '20261234',
  name: '张三',
  avatar: 'preset:panda',
  createdAt: '2026-12-27T12:00:00Z',
}

function envelope(data: unknown): Response {
  return new Response(JSON.stringify({ code: 0, message: 'ok', traceId: 'trace-1', data }), {
    status: 200,
    headers: { 'content-type': 'application/json' },
  })
}

function errorEnvelope(message: string, code: number, status: number): Response {
  return new Response(JSON.stringify({ code, message, traceId: 'trace-1', data: null }), {
    status,
    headers: { 'content-type': 'application/json' },
  })
}

describe('student store', () => {
  let storage: MemoryStorage

  beforeEach(() => {
    setActivePinia(createPinia())
    storage = new MemoryStorage()
    vi.stubGlobal('localStorage', storage)
  })

  afterEach(() => {
    vi.unstubAllGlobals()
  })

  it('validates registration fields before calling backend', () => {
    const error = validateRegistration({
      studentNo: '12',
      name: '',
      password: 'short',
      confirmPassword: 'different',
      avatar: 'preset:panda',
    })
    expect(typeof error).toBe('string')
    expect(error?.length ?? 0).toBeGreaterThan(0)
  })

  it('keeps session token in memory only and rejects legacy localStorage payloads', async () => {
    storage.setItem('campus.student.session.v1', JSON.stringify({
      token: 'plaintext-token-from-old-version',
      expiresAt: '2099-01-01T00:00:00Z',
    }))
    const fetchMock = vi.fn().mockResolvedValue(envelope({
      token: 'raw-token',
      expiresAt: '2027-01-26T12:00:00Z',
      student: profile,
    }))
    vi.stubGlobal('fetch', fetchMock)

    const store = useStudentStore()
    expect(store.token).toBe('')
    expect(store.student).toBeNull()

    await store.register({
      studentNo: '20261234',
      name: '张三',
      password: 'secret1',
      confirmPassword: 'secret1',
      avatar: 'preset:panda',
    })

    expect(store.token).toBe('raw-token')
    expect(store.student?.studentNo).toBe('20261234')
    expect(storage.getItem('campus.student.session.v1')).not.toContain('raw-token')
    expect(storage.getItem('campus.student.session.v1')).not.toContain(store.token)
    expect(fetchMock.mock.calls[0]?.[0]).toBe('/api/v1/search/student/register')
  })

  it('restores the profile from an in-memory token only', async () => {
    const fetchMock = vi.fn().mockResolvedValue(envelope(profile))
    vi.stubGlobal('fetch', fetchMock)

    const store = useStudentStore()
    store.token = 'raw-session-token'
    store.tokenExpiresAt = '2099-01-01T00:00:00Z'

    const restored = await store.restore()

    expect(restored?.id).toBe('u-1')
    expect(store.student?.name).toBe('张三')
    expect(storage.keys()).toEqual([])
    const [, init] = fetchMock.mock.calls[0] as [string, RequestInit]
    expect(new Headers(init.headers).get('X-Student-Session')).toBe('raw-session-token')
  })

  it('does not call the backend on restore when there is no in-memory token', async () => {
    const fetchMock = vi.fn()
    vi.stubGlobal('fetch', fetchMock)

    const store = useStudentStore()
    const restored = await store.restore()

    expect(restored).toBeNull()
    expect(fetchMock).not.toHaveBeenCalled()
  })

  it('clears the in-memory session after logout', async () => {
    const fetchMock = vi.fn().mockResolvedValue(envelope(null))
    vi.stubGlobal('fetch', fetchMock)

    const store = useStudentStore()
    store.token = 'raw-session-token'
    store.tokenExpiresAt = '2099-01-01T00:00:00Z'
    store.student = profile

    await store.logout()

    expect(store.token).toBe('')
    expect(store.student).toBeNull()
    expect(storage.keys()).toEqual([])
    const [url, init] = fetchMock.mock.calls[0] as [string, RequestInit]
    expect(url).toBe('/api/v1/search/student/logout')
    expect(new Headers(init.headers).get('X-Student-Session')).toBe('raw-session-token')
  })

  it('maps a rate-limited login error without creating a session', async () => {
    const fetchMock = vi.fn().mockResolvedValue(
      errorEnvelope('登录失败次数过多，请 15 分钟后再试', 42901, 429),
    )
    vi.stubGlobal('fetch', fetchMock)

    const store = useStudentStore()

    await expect(store.login('20261234', 'secret1')).rejects.toMatchObject({ code: 42901 })
    expect(store.token).toBe('')
    expect(store.student).toBeNull()
  })
})