import { readFileSync } from 'node:fs'
import { describe, expect, it } from 'vitest'
import { buildSnapshot, NOW } from '../../__tests__/helpers'
import { GUIDE_TEMPLATES, TEMPLATE_V1, TEMPLATE_REPLAY_FIXTURE } from '../../templates'
import { SeatGuideAgent } from '../agent'
import { resolvePowerMap } from '../facilities'
import { bindGuideBoard } from '../map'
import type { GuideSnapshotInput } from '../types'

const roomId = 'B2-B204'
const layout = new URL('../../../../../../../deploy/local/layouts.json', import.meta.url)
const bindings = new URL('../../../../../../../services/monitor-service/remote/bindings.json', import.meta.url)
const positions: { row: number; col: number; x: number; y: number; posId: string }[] =
  JSON.parse(readFileSync(layout, 'utf8'))[roomId].seats
const l08 = JSON.parse(readFileSync(bindings, 'utf8')).media.L08

// 使用仓库的独立坐标与临时键，不用待测模板自己生成输入。
function snapshot(free: string[] = []): GuideSnapshotInput {
  return {
    layoutVersion: 1,
    latestCaptureTime: new Date(NOW).toISOString(),
    seats: positions.map(({ row, col, x, y }, i) => ({
      seatKey: `test-${i}`, x, y,
      displayState: free.includes(`${row}-${col}`) ? 'FREE' as const : 'OCCUPIED' as const,
      restricted: row === 1 && col === 6,
    })).reverse(),
  }
}

const guide = () => new SeatGuideAgent({ roomId, now: () => NOW })

describe('B204 展示布局与旧版同为 v1', () => {
  it('L08 绑定和团队参考图逐座一致，乱序输入保留全部 110 个临时键', () => {
    expect(l08).toMatchObject({ room_id: roomId, layout_version: 1 })
    expect(positions).toHaveLength(110)
    expect(new Set(Object.keys(l08.positions))).toEqual(new Set(positions.map(p => p.posId)))
    expect(GUIDE_TEMPLATES).not.toContain(TEMPLATE_REPLAY_FIXTURE)
    const board = bindGuideBoard(roomId, snapshot(), GUIDE_TEMPLATES)
    expect(board).toMatchObject({ trustedAdjacency: true, gridRows: 9, gridCols: 16, templateSource: 'B_L08_SHOWCASE' })
    positions.forEach(({ row, col, x, y }, i) => {
      expect(board.bySeatKey.get(`test-${i}`)).toMatchObject({ row, col, x, y })
    })
    for (const r of [8, 9]) {
      for (let c = 1; c <= 4; c++) {
        expect(board.byId.has(`${r}-${c}`)).toBe(true)
        expect(board.byId.has(`${r}-${c + 12}`)).toBe(false)
      }
      expect(board.adjacency.get(`${r}-4`)?.right).toBeUndefined()
      expect(board.adjacency.get(`${r}-6`)?.left).toBeUndefined()
    }
  })

  it.each([8, 9])('新增左区第 %i 排可坐四人，故障座不可推荐', row => {
    const ids = [1, 2, 3, 4].map(col => `${row}-${col}`)
    const agent = guide()
    expect(agent.onSnapshot(snapshot(['1-6', ...ids]))).toBe(true)
    agent.applyPreferenceText('我们四个人想坐一起')
    expect(agent.getView().primary).toMatchObject({ cellIds: ids, segmentCount: 1 })
    expect(agent.onSeatsChanged(snapshot(['1-6']), 'restriction')).toBe(true)
    expect(agent.getView().counts.available).toBe(0)
    expect(agent.getView().primary).toBeNull()
  })

  it('后墙两端按中区定位，四连座满足一人靠电；插座草稿指向原座', () => {
    const agent = guide()
    const seats = snapshot(['9-6', '9-7', '9-8', '9-9', '9-11'])
    agent.onSnapshot(seats)
    agent.applyPreferenceText('我们四个人想坐一起，只有我电脑快没电了。')
    const view = agent.getView()
    expect(view.primary).toMatchObject({ cellIds: ['9-6', '9-7', '9-8', '9-9'], powerMatched: 1 })
    expect(view.power.points.map(p => p.frontCellId)).toEqual(['9-6', '9-11'])
    expect(view.power.points.every(p => p.status === 'COMMON_UNVERIFIED')).toBe(true)
    agent.applyPreferenceText('左边插座松了，帮我去另一头，报修先给我看。')
    const original = positions.findIndex(p => p.row === 9 && p.col === 6)
    expect(agent.getView().proposals.repair).toMatchObject({
      type: 'FACILITY', referenceCellId: '9-6', referenceSeatKey: `test-${original}`, submitted: false,
    })
  })

  it('同版本重新获取旧图时清除提案和避开项；相同几何重连保留本轮偏好', () => {
    const agent = guide()
    const current = snapshot(['9-1', '9-2', '9-3'])
    agent.onSnapshot(current)
    agent.avoidSeat('9-2')
    agent.onStreamLost()
    agent.onSnapshot(current)
    expect(agent.getView().avoidedCellIds).toContain('9-2')
    agent.noteSelectedCell('9-1')
    agent.applyPreferenceText('椅背断了，帮我换座，报修先让我看看')
    expect(agent.getView().proposals.repair?.referenceCellId).toBe('9-1')
    const old = buildSnapshot(TEMPLATE_V1, { free: [[9, 13]], captureAt: NOW }).input
    agent.onStreamLost()
    agent.onSnapshot(old)
    const view = agent.getView()
    expect(view.avoidedCellIds).toEqual([])
    expect(view.proposals.repair).toBeNull()
    expect(view.proposals.reseat).toBeNull()
    expect(view.primary?.cellIds).toEqual(['9-13'])
    expect(view.power.points).toHaveLength(2)
    expect(agent.onSeatsChanged(current)).toBe(false)
    expect(agent.getView().primary).toBeNull()
  })

  it('两版拼接、歧义、改坐标、错室或错版均不推断连座与插座', () => {
    const input = snapshot()
    const legacy = TEMPLATE_V1.cells.find(c => c.id === '9-13')!
    const mixed = { ...input, seats: [{ ...input.seats[0]!, x: legacy.x, y: legacy.y }, ...input.seats.slice(1)] }
    const shifted = { ...input, seats: input.seats.map((s, i) => i ? s : { ...s, x: s.x + 0.00001 }) }
    for (const board of [
      bindGuideBoard(roomId, mixed, GUIDE_TEMPLATES),
      bindGuideBoard(roomId, shifted, GUIDE_TEMPLATES),
      bindGuideBoard(roomId, input, [...GUIDE_TEMPLATES, GUIDE_TEMPLATES[0]!]),
      bindGuideBoard('B4-C104', input, GUIDE_TEMPLATES),
      bindGuideBoard(roomId, { ...input, layoutVersion: 2 }, GUIDE_TEMPLATES),
    ]) {
      expect(board.trustedAdjacency).toBe(false)
      expect(resolvePowerMap(board).available).toBe(false)
    }
    const external = bindGuideBoard(roomId, input, [{ ...GUIDE_TEMPLATES[0]!, source: 'OTHER' }])
    expect(resolvePowerMap(external).available).toBe(false)
  })
})
