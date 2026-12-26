import { describe, expect, it } from 'vitest'
import routes from './router'
import {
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
})