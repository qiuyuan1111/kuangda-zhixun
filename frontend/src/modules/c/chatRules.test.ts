import { describe, expect, it } from 'vitest'
import routes from './router'
import type { BuildingItem } from './api'
import {
  buildAgentMessage,
  messageMentionsBuilding,
  nearbySeatNowText,
  nearbySeatRangeText,
  seatProbabilityText,
  selectableBuildings,
} from './rules'

const dorm: BuildingItem = { buildingId: 'D1', buildingName: '宿舍1', buildingType: 'DORM', status: 'ENABLED' }
const teaching: BuildingItem = { buildingId: 'J1', buildingName: '教1楼', buildingType: 'TEACHING', status: 'ENABLED' }
const disabled: BuildingItem = { buildingId: 'J2', buildingName: '教2楼', buildingType: 'TEACHING', status: 'DISABLED' }

describe('C 智能寻座对话规则', () => {
  it('当前位置仅含启用宿舍楼，目标楼仅含启用教学楼', () => {
    expect(selectableBuildings([dorm, teaching, disabled], 'DORM')).toEqual([dorm])
    expect(selectableBuildings([dorm, teaching, disabled], 'TEACHING')).toEqual([teaching])
    expect(selectableBuildings([dorm, teaching, disabled])).toEqual([teaching, dorm])
  })

  it('兼容 IF-A-12 不返回 status 的启用楼栋清单', () => {
    const briefDorm = { buildingId: 'D2', buildingName: '宿舍2', buildingType: 'DORM' as const }
    expect(selectableBuildings([briefDorm], 'DORM')).toEqual([briefDorm])
  })

  it('按固定前缀拼接楼栋名称，原话提到对应楼栋时不重复拼接', () => {
    expect(buildAgentMessage('附近有空教室吗', dorm, teaching)).toBe('从宿舍1出发，去教1楼。附近有空教室吗')
    expect(buildAgentMessage('我在宿舍1，附近有空教室吗', dorm, teaching)).toBe('去教1楼。我在宿舍1，附近有空教室吗')
    expect(buildAgentMessage('去J1，附近有空教室吗', dorm, teaching)).toBe('从宿舍1出发。去J1，附近有空教室吗')
    expect(buildAgentMessage('明天下午3点去教1', dorm, teaching)).toBe('从宿舍1出发。明天下午3点去教1')
  })

  it('楼栋编号使用边界匹配，避免 J1 误匹配 J10', () => {
    expect(messageMentionsBuilding('去J1', teaching)).toBe(true)
    expect(messageMentionsBuilding('去J10', teaching)).toBe(false)
  })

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
