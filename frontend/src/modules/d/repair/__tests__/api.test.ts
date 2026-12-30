import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { ApiError } from '@/api/client'
import { createRepairApiAdapter, D_CONTEXT_TIMEOUT_MS, E_CREATE_TIMEOUT_MS } from '../api'
import type { CreateFeedbackRequest, IssueContextRequest } from '../types'

function envelope(data: unknown) {
  return JSON.stringify({ code: 0, message: 'ok', traceId: 'trace-1', data })
}

function memoryStorage() {
  const data = new Map<string, string>()
  return {
    getItem: (key: string) => (data.has(key) ? data.get(key)! : null),
    setItem: (key: string, value: string) => {
      data.set(key, value)
    },
    removeItem: (key: string) => {
      data.delete(key)
    },
    clear: () => {
      data.clear()
    },
    key: (index: number) => [...data.keys()][index] ?? null,
    get length() {
      return data.size
    },
  }
}

const CONTEXT_INPUT: IssueContextRequest = {
  pageId: 'pg_1',
  roomId: 'B2-B204',
  date: '2026-12-28',
  slot: 'S3',
  layoutVersion: 1,
  seatKey: 'k_615',
  idempotencyKey: 'ctx-key-1',
}

const CREATE_INPUT: CreateFeedbackRequest = {
  ctx: 'v1.sim.secret',
  type: 'DAMAGED',
  description: '椅背断裂，请检修',
  idempotencyKey: 'fb-key-1',
}

function requestOf(mock: ReturnType<typeof vi.fn>, index = 0) {
  const [url, init] = mock.mock.calls[index] as [string, RequestInit]
  const headers = init.headers as Headers
  return {
    url,
    method: init.method,
    body: typeof init.body === 'string' ? (JSON.parse(init.body) as unknown) : undefined,
    headers,
  }
}

describe('AG-06 报修接口适配器', () => {
  const storage = memoryStorage()
  let fetchMock: ReturnType<typeof vi.fn>

  beforeEach(() => {
    storage.clear()
    storage.setItem('campus.demo.role', 'STUDENT')
    vi.stubGlobal('localStorage', storage)
  })

  afterEach(() => {
    vi.useRealTimers()
    vi.unstubAllGlobals()
  })

  it('D 签发上下文：携带学生身份、页面标识与独立幂等键，请求体严格两字段且 ctx 不出现在 URL', async () => {
    fetchMock = vi.fn(
      async () =>
        new Response(envelope({ ctx: 'ctx-new', expiresAt: '2026-12-28T02:10:00.000Z' }), {
          status: 200,
        }),
    )
    vi.stubGlobal('fetch', fetchMock)
    const adapter = createRepairApiAdapter()
    const result = await adapter.issueContext(CONTEXT_INPUT)
    expect(result).toEqual({ ctx: 'ctx-new', expiresAt: '2026-12-28T02:10:00.000Z' })
    const request = requestOf(fetchMock)
    expect(request.url).toBe('/api/v1/seatmap/rooms/B2-B204/feedback-contexts')
    expect(request.url).not.toContain('ctx')
    expect(request.method).toBe('POST')
    expect(request.body).toEqual({ seatKey: 'k_615', layoutVersion: 1 })
    expect(request.headers.get('X-Page-Id')).toBe('pg_1')
    expect(request.headers.get('Idempotency-Key')).toBe('ctx-key-1')
    expect(request.headers.get('X-Demo-Role')).toBe('STUDENT')
    expect(request.headers.get('X-Trace-Id')).toBeTruthy()
    expect(request.headers.get('Content-Type')).toBe('application/json')
    expect(fetchMock).toHaveBeenCalledTimes(1)
  })

  it('E 建单：严格三字段请求体与独立建单幂等键，不复用签发键', async () => {
    fetchMock = vi.fn(
      async () =>
        new Response(
          envelope({
            ticketNo: 'FB-20261228-ABCDEF0123456789',
            status: 'PENDING',
            createdAt: '2026-12-28T02:00:00.000Z',
          }),
          { status: 200 },
        ),
    )
    vi.stubGlobal('fetch', fetchMock)
    const adapter = createRepairApiAdapter()
    const result = await adapter.createFeedback(CREATE_INPUT)
    expect(result).toMatchObject({ ticketNo: 'FB-20261228-ABCDEF0123456789', status: 'PENDING' })
    const request = requestOf(fetchMock)
    expect(request.url).toBe('/api/v1/governance/feedbacks')
    expect(request.url).not.toContain('v1.sim.secret')
    expect(request.method).toBe('POST')
    expect(Object.keys(request.body as Record<string, unknown>).sort()).toEqual([
      'ctx',
      'description',
      'type',
    ])
    expect(request.body).toEqual({
      ctx: 'v1.sim.secret',
      type: 'DAMAGED',
      description: '椅背断裂，请检修',
    })
    expect(request.headers.get('Idempotency-Key')).toBe('fb-key-1')
    expect(request.headers.get('Idempotency-Key')).not.toBe(CONTEXT_INPUT.idempotencyKey)
    expect(request.headers.get('X-Demo-Role')).toBe('STUDENT')
  })

  it('本人记录查询：分页与可选状态过滤进入查询串，不携带 ctx', async () => {
    fetchMock = vi.fn(
      async () =>
        new Response(envelope({ items: [], page: 2, pageSize: 50, total: 0 }), { status: 200 }),
    )
    vi.stubGlobal('fetch', fetchMock)
    const adapter = createRepairApiAdapter()
    const page = await adapter.fetchMine({ page: 2, pageSize: 50, status: 'PROCESSING' })
    expect(page).toMatchObject({ page: 2, pageSize: 50, total: 0 })
    let request = requestOf(fetchMock)
    expect(request.url).toBe(
      '/api/v1/governance/feedbacks/mine?page=2&pageSize=50&status=PROCESSING',
    )
    expect(request.method).toBe('GET')
    expect(request.body).toBeUndefined()
    expect(request.headers.get('X-Demo-Role')).toBe('STUDENT')
    expect(request.url).not.toContain('ctx')

    fetchMock.mockResolvedValueOnce(
      new Response(envelope({ items: [], page: 1, pageSize: 100, total: 0 }), { status: 200 }),
    )
    await adapter.fetchMine({ page: 1, pageSize: 100 })
    request = requestOf(fetchMock, 1)
    expect(request.url).toBe('/api/v1/governance/feedbacks/mine?page=1&pageSize=100')
  })

  it('E 错误信封透传业务错误码、状态与 traceId', async () => {
    fetchMock = vi.fn(
      async () =>
        new Response(
          JSON.stringify({
            code: 40901,
            message: '同一幂等键不能用于不同内容',
            traceId: 'trace-conflict',
            data: null,
          }),
          { status: 409 },
        ),
    )
    vi.stubGlobal('fetch', fetchMock)
    const adapter = createRepairApiAdapter()
    await expect(adapter.createFeedback(CREATE_INPUT)).rejects.toMatchObject({
      name: 'ApiError',
      code: 40901,
      status: 409,
      traceId: 'trace-conflict',
      message: '同一幂等键不能用于不同内容',
    })
    await expect(adapter.createFeedback(CREATE_INPUT)).rejects.toBeInstanceOf(ApiError)
  })

  it('建单请求超时转换为结果不明的 ApiError（code=0,status=0），而不是成功或业务失败', async () => {
    vi.useFakeTimers()
    let aborted = false
    fetchMock = vi.fn(
      (_url: string, init: RequestInit) =>
        new Promise<Response>((_resolve, reject) => {
          init.signal?.addEventListener('abort', () => {
            aborted = true
            reject(new DOMException('aborted', 'AbortError'))
          })
        }),
    )
    vi.stubGlobal('fetch', fetchMock)
    const adapter = createRepairApiAdapter({ createTimeoutMs: 20 })
    const pending = adapter.createFeedback(CREATE_INPUT).catch((error: unknown) => error)
    expect(aborted).toBe(false)
    await vi.advanceTimersByTimeAsync(21)
    const error = await pending
    expect(aborted).toBe(true)
    expect(error).toBeInstanceOf(ApiError)
    expect(error).toMatchObject({
      name: 'ApiError',
      code: 0,
      status: 0,
      message: '提交请求超时，结果待核实',
    })
    expect((error as ApiError).traceId).toBeTruthy()
    expect(E_CREATE_TIMEOUT_MS).toBe(5000)
    expect(D_CONTEXT_TIMEOUT_MS).toBe(5000)
  })

  it('签发上下文超时同样转换为 ApiError，且不发送任何 E 请求', async () => {
    vi.useFakeTimers()
    fetchMock = vi.fn(
      (_url: string, init: RequestInit) =>
        new Promise<Response>((_resolve, reject) => {
          init.signal?.addEventListener('abort', () => {
            reject(new DOMException('aborted', 'AbortError'))
          })
        }),
    )
    vi.stubGlobal('fetch', fetchMock)
    const adapter = createRepairApiAdapter({ contextTimeoutMs: 15 })
    const pending = adapter.issueContext(CONTEXT_INPUT).catch((error: unknown) => error)
    await vi.advanceTimersByTimeAsync(16)
    const error = await pending
    expect(error).toMatchObject({
      name: 'ApiError',
      code: 0,
      status: 0,
      message: '签发反馈上下文超时，未向 E 提交',
    })
    expect(fetchMock).toHaveBeenCalledTimes(1)
    expect(fetchMock.mock.calls[0]![0]).not.toContain('/governance/')
  })

  it('非超时网络错误与 DOMException AbortError 透传；成功响应会清理超时定时器', async () => {
    const adapter = createRepairApiAdapter({ createTimeoutMs: 30 })
    fetchMock = vi.fn(async () => {
      throw new TypeError('Failed to fetch')
    })
    vi.stubGlobal('fetch', fetchMock)
    await expect(adapter.createFeedback(CREATE_INPUT)).rejects.toMatchObject({
      name: 'ApiError',
      code: 0,
      message: '无法连接服务，请确认测试环境已启动',
    })

    fetchMock = vi.fn(async () => {
      throw new DOMException('aborted', 'AbortError')
    })
    vi.stubGlobal('fetch', fetchMock)
    await expect(adapter.createFeedback(CREATE_INPUT)).rejects.toMatchObject({
      name: 'ApiError',
      code: 0,
      message: '提交请求超时，结果待核实',
    })

    vi.useFakeTimers()
    fetchMock = vi.fn(
      async () =>
        new Response(
          envelope({
            ticketNo: 'FB-20261228-ABCDEF0123456789',
            status: 'PENDING',
            createdAt: '2026-12-28T02:00:00.000Z',
          }),
          { status: 200 },
        ),
    )
    vi.stubGlobal('fetch', fetchMock)
    const pending = adapter.createFeedback(CREATE_INPUT)
    await vi.advanceTimersByTimeAsync(1)
    await expect(pending).resolves.toMatchObject({ status: 'PENDING' })
    fetchMock.mockClear()
    await vi.advanceTimersByTimeAsync(100)
    expect(fetchMock).not.toHaveBeenCalled()
  })
})
