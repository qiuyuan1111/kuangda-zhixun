import { afterEach, describe, expect, it, vi } from 'vitest'
import {
  listAuditLogs,
  putOpeningRules,
  receiveNoticeHandover,
  resolveNoticeHandover,
  upsertCalendarDate,
} from './governanceApi'

function okResponse(data: unknown) {
  return new Response(
    JSON.stringify({ code: 0, message: 'ok', traceId: 'trace-gov-test', data }),
    { status: 200, headers: { 'Content-Type': 'application/json' } },
  )
}

afterEach(() => vi.unstubAllGlobals())

describe('governanceApi', () => {
  it('IF-A-11b 严格发送 7 个开放规则允许字段与幂等键', async () => {
    const fetcher = vi.fn().mockResolvedValue(okResponse({ ruleVersion: 'RULE-2026-V1.1' }))
    vi.stubGlobal('fetch', fetcher)

    await putOpeningRules({
      baseVersion: 'RULE-2026-V1.0',
      reviewTimeoutMinutes: 60,
      prefetchHourLocal: 7,
      slotMapping: { doubleSlots: {} },
      validityPolicy: { expireAtSlotEnd: true },
      disablePolicy: { priorityOrder: ['DISABLED'] },
      changeReason: '调整预取时间',
    })

    const [url, init] = fetcher.mock.calls[0]!
    expect(url).toBe('/api/v1/resource/opening-rules')
    expect(init.method).toBe('PUT')
    expect(new Headers(init.headers).get('Idempotency-Key')).toBeTruthy()
    expect(Object.keys(JSON.parse(init.body)).sort()).toEqual([
      'baseVersion',
      'changeReason',
      'disablePolicy',
      'prefetchHourLocal',
      'reviewTimeoutMinutes',
      'slotMapping',
      'validityPolicy',
    ])
  })

  it('A-API-21 省略空白 remark 并传递正确日期路径', async () => {
    const fetcher = vi.fn().mockResolvedValue(okResponse({ calendarDate: '2026-12-25' }))
    vi.stubGlobal('fetch', fetcher)

    await upsertCalendarDate('2026-12-25', {
      termCode: '2026-2027-1',
      academicWeek: 16,
      weekday: 5,
      dayType: 'TEACHING_DAY',
      collectionEnabled: true,
      remark: '   ',
    })

    const [url, init] = fetcher.mock.calls[0]!
    expect(url).toBe('/api/v1/resource/calendars/2026-12-25')
    expect(Object.keys(JSON.parse(init.body)).sort()).toEqual([
      'academicWeek',
      'collectionEnabled',
      'dayType',
      'termCode',
      'weekday',
    ])
  })

  it('A-API-22 正确拼装审计日志分页筛选参数', async () => {
    const fetcher = vi.fn().mockResolvedValue(okResponse({ items: [], page: 1, pageSize: 20, total: 0 }))
    vi.stubGlobal('fetch', fetcher)

    await listAuditLogs({ noticeId: 'NTC-1', targetId: 'B2', page: 2, pageSize: 10 })
    const [url] = fetcher.mock.calls[0]!
    expect(url).toBe('/api/v1/resource/audit-logs?page=2&pageSize=10&noticeId=NTC-1&targetId=B2')
  })

  it('A-API-23 使用 GOVERNANCE_ADMIN 角色（代理为 SERVICE_E）且 A-API-24 显式发送 correctedNoticeVersion=null', async () => {
    const fetcher = vi
      .fn()
      .mockResolvedValueOnce(okResponse({ handoverId: 'HO-1', ticketNo: 'TK-1', status: 'RECEIVED' }))
      .mockResolvedValueOnce(okResponse({ handoverId: 'HO-1', ticketNo: 'TK-1', status: 'CLOSED_NO_CHANGE' }))
    vi.stubGlobal('fetch', fetcher)

    await receiveNoticeHandover({
      ticketNo: 'TK-1',
      roomId: 'B2-B204',
      date: '2026-12-24',
      periodPair: '3-4',
      evidenceSummary: '现场实测不符',
      handedOverBy: 'E-ADMIN',
      handedOverAt: '2026-12-24T12:00:00+08:00',
      expectedTicketVersion: 1,
    })
    const [, recvInit] = fetcher.mock.calls[0]!
    expect(new Headers(recvInit.headers).get('X-Demo-Role')).toBe('GOVERNANCE_ADMIN')

    await resolveNoticeHandover('TK-1', {
      version: 1,
      status: 'CLOSED_NO_CHANGE',
      correctedNoticeVersion: '',
      conclusion: '经核对原公告准确',
    })
    const [resolveUrl, resolveInit] = fetcher.mock.calls[1]!
    expect(resolveUrl).toBe('/api/v1/resource/notice-handovers/TK-1/resolve')
    const resolveBody = JSON.parse(resolveInit.body)
    expect('correctedNoticeVersion' in resolveBody).toBe(true)
    expect(resolveBody.correctedNoticeVersion).toBeNull()
  })
})
