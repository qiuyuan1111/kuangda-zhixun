import { describe, expect, it } from 'vitest'
import routes from './router'
import {
  fallbackKeepSummary,
  fallbackSearchPath,
  nearbySeatNowText,
  nearbySeatRangeText,
  seatProbabilityText,
} from './rules'

describe('C 智能寻座对话规则', () => {
  it('潮汐空座 null 显示未知或样本不足，绝不显示为 0', () => {
    expect(nearbySeatNowText({ freeSeatNow: null })).toBe('未知/样本不足')
    expect(nearbySeatNowText({ freeSeatNow: 0 })).toBe('0 个')
    expect(nearbySeatRangeText({ freeSeatLow: null, freeSeatHigh: null })).toBe('未知/样本不足')
    expect(nearbySeatRangeText({ freeSeatLow: 2, freeSeatHigh: 5 })).toBe('2～5 个')
    expect(seatProbabilityText('INSUFFICIENT')).toBe('样本不足')
  })

  it('新增 /chat 且保留 /search 学生路由', () => {
    expect(routes.map((route) => route.path)).toEqual(['/search', '/chat'])
    expect(routes.every((route) => route.meta?.roles?.includes('STUDENT'))).toBe(true)
  })

  it('fallback 的 keep 转为普通筛选预填参数，非法值不传递', () => {
    expect(fallbackSearchPath({ date: '2026-12-28', slot: 'S3', building: 'B2', minFree: 2 })).toBe(
      '/search?date=2026-12-28&slot=S3&building=B2&minFree=2',
    )
    expect(fallbackSearchPath({ date: 'bad', slot: 'S99', building: '  ', minFree: -1 })).toBe('/search')
    expect(fallbackSearchPath(undefined)).toBe('/search')
    expect(fallbackKeepSummary({ date: '2026-12-28', slot: 'S3', building: 'B2', minFree: 2 })).toBe(
      '日期 2026-12-28、第3-4节、教学楼 B2、最少空座 2',
    )
    expect(
      fallbackKeepSummary({
        date: '2026-12-28',
        slot: 'S3',
        arriveAt: '2026-12-28T10:30:00+08:00',
        building: 'B2',
        minFree: 2,
      }),
    ).toBe('日期 2026-12-28、时间 10:30、教学楼 B2、最少空座 2')
  })
})