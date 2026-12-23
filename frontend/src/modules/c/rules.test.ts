import { describe, expect, it } from 'vitest'
import { ApiError } from '@/api/client'
import {
  createSearchConditions,
  describeSearchError,
  describeUnavailableScope,
  emptyResultText,
  freeSeatText,
  isRecommendable,
  notRecommendableReason,
  sameSearchConditions,
  seatMapPath,
  seatMapPathForConditions,
  staleLabel,
  validateRoomQuery,
} from './rules'

describe('C 寻座首页规则', () => {
  it('未知与过期空座不折算为 0，过期不推荐', () => {
    expect(freeSeatText({ recommendableFree: null, stale: 'UNKNOWN' })).toBe('未知')
    expect(freeSeatText({ recommendableFree: null, stale: 'EXPIRED' })).toBe('已过期（不推荐）')
    expect(freeSeatText({ recommendableFree: 2, stale: 'FRESH' })).toBe('2 个可推荐空座')
    expect(freeSeatText({ recommendableFree: 0, stale: 'FRESH' })).toBe('0 个可推荐空座')
  })

  it('仅 AVAILABLE + FRESH + 已知空座可推荐跳转', () => {
    expect(
      isRecommendable({ eligibility: 'AVAILABLE', stale: 'FRESH', recommendableFree: 2 }),
    ).toBe(true)
    expect(
      isRecommendable({ eligibility: 'AVAILABLE', stale: 'FRESH', recommendableFree: 0 }),
    ).toBe(true)
    expect(
      isRecommendable({ eligibility: 'AVAILABLE', stale: 'FRESH', recommendableFree: null }),
    ).toBe(false)
    expect(
      isRecommendable({ eligibility: 'AVAILABLE', stale: 'EXPIRED', recommendableFree: 2 }),
    ).toBe(false)
    expect(
      isRecommendable({ eligibility: 'AVAILABLE', stale: 'UNKNOWN', recommendableFree: 2 }),
    ).toBe(false)
    expect(
      isRecommendable({ eligibility: 'UNAVAILABLE', stale: 'FRESH', recommendableFree: 2 }),
    ).toBe(false)
  })

  it('生成不可推荐原因与时效文案', () => {
    expect(
      notRecommendableReason({ eligibility: 'AVAILABLE', stale: 'EXPIRED', recommendableFree: null }),
    ).toBe('监测数据已过期，不推荐进入座位分布')
    expect(
      notRecommendableReason({ eligibility: 'AVAILABLE', stale: 'UNKNOWN', recommendableFree: null }),
    ).toBe('监测状态未知，不推荐进入座位分布')
    expect(
      notRecommendableReason({ eligibility: 'AVAILABLE', stale: 'FRESH', recommendableFree: 2 }),
    ).toBe('')
    expect(staleLabel('FRESH')).toBe('新鲜 FRESH')
    expect(staleLabel('EXPIRED')).toBe('已过期 EXPIRED')
  })

  it('跳转座位分布页携带教室与日期时段参数', () => {
    expect(seatMapPath('B2-B204', '2026-12-22', 'S3')).toBe(
      '/rooms/B2-B204?date=2026-12-22&slot=S3',
    )
    expect(seatMapPath('J1/305', '2026-12-22', 'S1')).toBe(
      '/rooms/J1%2F305?date=2026-12-22&slot=S1',
    )
  })

  it('改条件未查询时旧卡片仍按结果快照跳转，不能用 S1 卡片跳到 S3', () => {
    const resultConditions = createSearchConditions({
      date: '2026-12-22',
      slot: 'S1',
      building: ' B2 ',
      minFree: 2,
      sort: 'FREE_DESC',
      page: 1,
    })
    const changedForm = createSearchConditions({
      date: '2026-12-22',
      slot: 'S3',
      building: ' B2 ',
      minFree: 2,
      sort: 'FREE_DESC',
      page: 1,
    })
    expect(resultConditions.building).toBe('B2')
    expect(sameSearchConditions(resultConditions, changedForm)).toBe(false)
    const target = seatMapPathForConditions('B2-B204', resultConditions)
    expect(target).toBe('/rooms/B2-B204?date=2026-12-22&slot=S1')
    expect(target).not.toContain('slot=S3')
  })

  it('请求途中修改条件不影响在途请求快照与后续跳转', () => {
    const inFlight = createSearchConditions({
      date: '2026-12-22',
      slot: 'S1',
      building: '',
      minFree: null,
      sort: 'FREE_DESC',
      page: 1,
    })
    // 模拟请求发出后用户立即把时段/日期改成 S3 与次日，但尚未点击“查询候选”
    const laterForm = createSearchConditions({
      date: '2026-12-23',
      slot: 'S3',
      building: '',
      minFree: 0,
      sort: 'LOCATION_ASC',
      page: 2,
    })
    expect(sameSearchConditions(inFlight, laterForm)).toBe(false)
    expect(inFlight).toMatchObject({ date: '2026-12-22', slot: 'S1', minFree: 0, page: 1 })
    expect(seatMapPathForConditions('B2-B204', inFlight)).toBe(
      '/rooms/B2-B204?date=2026-12-22&slot=S1',
    )
  })

  it('校验筛选项参数', () => {
    expect(validateRoomQuery({ date: '2026-12-22', slot: 'S1', building: '', minFree: 0 })).toBeNull()
    expect(validateRoomQuery({ date: '', slot: 'S1', building: '', minFree: 0 })).toBe('请选择查询日期')
    expect(validateRoomQuery({ date: '2026/12/22', slot: 'S1', building: '', minFree: 0 })).toBe(
      '日期格式应为 YYYY-MM-DD',
    )
    expect(validateRoomQuery({ date: '2026-12-22', slot: 'S13', building: '', minFree: 0 })).toBe(
      '请选择时段 S1～S12',
    )
    expect(
      validateRoomQuery({ date: '2026-12-22', slot: 'S1', building: 'B2', minFree: 201 }),
    ).toBe('最低空座应为 0～200 的整数')
  })

  it('区分无候选与来源不可用范围，并格式化错误', () => {
    expect(emptyResultText(0)).toBe('暂无符合条件的候选教室，请调整筛选条件')
    expect(emptyResultText(1)).toContain('来源不可用')
    expect(
      describeUnavailableScope({
        campus: '南湖校区',
        buildingId: 'B2',
        venueCategory: '普通教室',
        date: '2026-12-22',
        periodPair: '3-4',
        reason: 'SOURCE_UNAVAILABLE',
      }),
    ).toBe('B2 · 普通教室 · 2026-12-22 · 3-4（来源不可用 SOURCE_UNAVAILABLE）')
    expect(describeSearchError(new ApiError('服务不可用', 50301, 'tr-1', 503))).toBe(
      '查询服务暂不可用：服务不可用（traceId: tr-1）',
    )
    expect(describeSearchError(new Error('网络错误'))).toBe('网络错误')
  })
})