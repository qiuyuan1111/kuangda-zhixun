import { afterEach, describe, expect, it, vi } from 'vitest'
import {
  downloadNoticeOriginal,
  parseContentDispositionFilename,
  patchNoticeRow,
  uploadNoticeSource,
  verifyNotice,
} from './noticeApi'

afterEach(() => {
  vi.unstubAllGlobals()
})

describe('noticeApi', () => {
  it('uploadNoticeSource 发送 FormData 并附带管理员角色与幂等键', async () => {
    const responseData = {
      noticeId: 'NTC-100',
      taskId: 'TASK-100',
      status: 'PENDING_REVIEW',
      reviewVersion: 1,
      comparedNoticeVersion: null,
      isZeroEmptyList: false,
      totalRowCount: 2,
      unresolvedErrorCount: 0,
      capacityDiffCount: 0,
      reviewDueAt: '2026-12-24T11:00:00+08:00',
    }
    const fetcher = vi.fn().mockResolvedValue(
      new Response(JSON.stringify({ code: 0, message: 'ok', traceId: 't-up', data: responseData })),
    )
    vi.stubGlobal('fetch', fetcher)

    const result = await uploadNoticeSource({
      file: new File(['xlsx'], 'raw.xlsx'),
      sourceType: 'ACADEMIC_EXCEL',
      date: '2026-12-24',
      capturedAt: '2026-12-24T10:00:00+08:00',
      scope: {
        term: '2026-2027-1',
        campus: '南湖校区',
        week: 16,
        weekday: 4,
        buildingId: 'B2',
        venueCategory: '公用多媒体',
        periods: [3, 4],
      },
    })

    expect(result.data.noticeId).toBe('NTC-100')
    const [url, init] = fetcher.mock.calls[0]!
    expect(url).toBe('/api/v1/resource/notices')
    expect(init.method).toBe('POST')
    expect(init.body).toBeInstanceOf(FormData)
    const headers = new Headers(init.headers)
    expect(headers.get('X-Demo-Role')).toBe('RESOURCE_ADMIN')
    expect(headers.get('Idempotency-Key')).toBeTruthy()
    expect(headers.get('Content-Type')).toBeNull()
  })

  it('uploadNoticeSource 在 WECHAT_IMAGE 模式下忽略 annotatedFile', async () => {
    const fetcher = vi.fn().mockResolvedValue(
      new Response(
        JSON.stringify({
          code: 0,
          message: 'ok',
          traceId: 't-up-wx',
          data: { noticeId: 'NTC-WX', status: 'PENDING_REVIEW' },
        }),
      ),
    )
    vi.stubGlobal('fetch', fetcher)

    await uploadNoticeSource({
      file: new File(['img'], 'wechat.png', { type: 'image/png' }),
      annotatedFile: new File(['xlsx'], 'stale.xlsx'),
      sourceType: 'WECHAT_IMAGE',
      date: '2026-12-24',
      capturedAt: '2026-12-24T10:00:00+08:00',
      scope: {
        term: '2026-2027-1',
        campus: '南湖校区',
        week: 16,
        weekday: 4,
        buildingId: 'B2',
        venueCategory: '公用多媒体',
        periods: [3, 4],
      },
    })

    const form = fetcher.mock.calls[0]![1].body as FormData
    expect(form.get('annotatedFile')).toBeNull()
  })

  it('patchNoticeRow 仅发送契约允许字段', async () => {
    const fetcher = vi.fn().mockResolvedValue(
      new Response(
        JSON.stringify({
          code: 0,
          message: 'ok',
          traceId: 't-patch',
          data: {
            noticeId: 'NTC-1',
            rowId: 'ROW-1',
            reviewVersion: 2,
            unresolvedErrorCount: 0,
            row: { rowId: 'ROW-1', rowStatus: 'CORRECTED' },
          },
        }),
      ),
    )
    vi.stubGlobal('fetch', fetcher)

    await patchNoticeRow('NTC-1', 'ROW-1', {
      reviewVersion: 1,
      correctionReason: '匹配错误修正',
      draftVenueName: '  博2-B204 ',
      matchedRoomId: '   ',
      academicSeatCount: 110,
    })

    const [url, init] = fetcher.mock.calls[0]!
    expect(url).toBe('/api/v1/resource/notices/NTC-1/rows/ROW-1')
    expect(init.method).toBe('PATCH')
    expect(JSON.parse(init.body)).toEqual({
      reviewVersion: 1,
      correctionReason: '匹配错误修正',
      draftVenueName: '博2-B204',
      academicSeatCount: 110,
    })
  })

  it('verifyNotice 在 CONFIRM 时显式传 comparedNoticeVersion: null，REJECT 时省略', async () => {
    const fetcher = vi.fn().mockImplementation(() =>
      Promise.resolve(
        new Response(
          JSON.stringify({
            code: 0,
            message: 'ok',
            traceId: 't-ver',
            data: {
              noticeId: 'NTC-1',
              status: 'PUBLISHED',
              noticeVersion: 'NTC-V1',
              reviewVersion: 2,
              effectiveAt: '2026-12-24T10:00:00+08:00',
              reviewedAt: '2026-12-24T10:00:00+08:00',
            },
          }),
        ),
      ),
    )
    vi.stubGlobal('fetch', fetcher)

    await verifyNotice('NTC-1', {
      action: 'CONFIRM',
      reviewVersion: 1,
      comparedNoticeVersion: null,
      baseVersion: '  NTC-BASE-1 ',
    })
    expect(JSON.parse(fetcher.mock.calls[0]![1].body)).toEqual({
      action: 'CONFIRM',
      reviewVersion: 1,
      comparedNoticeVersion: null,
      baseVersion: 'NTC-BASE-1',
    })

    await verifyNotice('NTC-1', {
      action: 'REJECT',
      reviewVersion: 1,
      comparedNoticeVersion: 'SHOULD-OMIT',
      baseVersion: 'SHOULD-OMIT',
      remark: '数据不全',
    })
    expect(JSON.parse(fetcher.mock.calls[1]![1].body)).toEqual({
      action: 'REJECT',
      reviewVersion: 1,
      remark: '数据不全',
    })
  })

  it('downloadNoticeOriginal 解析 UTF-8 文件名并读取 Blob', async () => {
    expect(
      parseContentDispositionFilename(
        "attachment; filename*=UTF-8''%E5%8E%9F%E4%BB%B6.xlsx",
        'fallback.xlsx',
      ),
    ).toBe('原件.xlsx')
    const fetcher = vi.fn().mockResolvedValue(
      new Response(new Blob(['hello']), {
        status: 200,
        headers: {
          'Content-Type': 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet',
          'Content-Disposition': 'attachment; filename="notice.xlsx"',
          'x-trace-id': 't-dl',
        },
      }),
    )
    vi.stubGlobal('fetch', fetcher)

    const downloaded = await downloadNoticeOriginal('NTC-1', 'ACADEMIC_ORIGINAL')
    expect(downloaded.filename).toBe('notice.xlsx')
    expect(downloaded.traceId).toBe('t-dl')
    expect(await downloaded.blob.text()).toBe('hello')
  })
})
