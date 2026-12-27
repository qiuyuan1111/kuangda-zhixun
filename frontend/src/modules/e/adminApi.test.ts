import { afterEach, describe, expect, it, vi } from 'vitest'
import { createReport, decideRelation, getStatistics, listHealthEvents, listRelations } from './api'

function okResponse(data: unknown) {
  return new Response(
    JSON.stringify({ code: 0, message: 'ok', traceId: 'trace-e-admin-test', data }),
    { status: 200, headers: { 'Content-Type': 'application/json' } },
  )
}

afterEach(() => vi.unstubAllGlobals())

describe('E 管理端 API', () => {
  it('E-API-19 分类统计携带角色头与 groupBy/roomId', async () => {
    const fetcher = vi.fn().mockResolvedValue(okResponse({ snapshotAt: '2026-12-27T00:00:00Z', items: [] }))
    vi.stubGlobal('fetch', fetcher)

    await getStatistics({ groupBy: 'type', roomId: 'B2-B204' })

    const [url, init] = fetcher.mock.calls[0]!
    expect(url).toBe('/api/v1/governance/statistics?groupBy=type&roomId=B2-B204')
    expect(new Headers(init.headers).get('X-Demo-Role')).toBe('GOVERNANCE_ADMIN')
  })

  it('E-API-17/18 关联查询与处置路径及幂等键', async () => {
    const fetcher = vi.fn()
      .mockResolvedValueOnce(okResponse({ items: [] }))
      .mockResolvedValueOnce(okResponse({ relationId: '1', status: 'CONFIRMED' }))
    vi.stubGlobal('fetch', fetcher)

    await listRelations('FB-20261227-0001')
    await decideRelation('1', { action: 'CONFIRM', reason: '同座位重复反馈' })

    expect(fetcher.mock.calls[0]![0]).toBe('/api/v1/governance/tickets/FB-20261227-0001/relations')
    const [url, init] = fetcher.mock.calls[1]!
    expect(url).toBe('/api/v1/governance/relations/1/decision')
    expect(init.method).toBe('POST')
    expect(new Headers(init.headers).get('Idempotency-Key')).toBeTruthy()
    expect(JSON.parse(init.body)).toEqual({ action: 'CONFIRM', reason: '同座位重复反馈' })
  })

  it('E-API-20/IF-E-07a 查询健康事件与创建报告', async () => {
    const fetcher = vi.fn()
      .mockResolvedValueOnce(okResponse({ items: [], page: 1, pageSize: 10, total: 0 }))
      .mockResolvedValueOnce(okResponse({ reportId: 'RPT-1', status: 'PENDING', createdAt: '2026-12-27T00:00:00Z' }))
    vi.stubGlobal('fetch', fetcher)

    await listHealthEvents({ page: 1, pageSize: 10, roomId: 'B2-B204', status: 'OPEN' })
    await createReport({ prompt: '2026-12-27 教室 B2-B204' })

    expect(fetcher.mock.calls[0]![0]).toBe(
      '/api/v1/governance/health-events?page=1&pageSize=10&roomId=B2-B204&status=OPEN',
    )
    const [url, init] = fetcher.mock.calls[1]!
    expect(url).toBe('/api/v1/governance/reports')
    expect(init.method).toBe('POST')
    expect(JSON.parse(init.body)).toEqual({ prompt: '2026-12-27 教室 B2-B204' })
  })
})
