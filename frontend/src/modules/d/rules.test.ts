import { describe, expect, it } from 'vitest'
import { parseSseBuffer } from './api'
import {
  displayStateLabel,
  isFeedbackEligible,
  layoutSeats,
  normalizeReplayAt,
  restrictionNote,
  type SeatPoint,
} from './rules'

const seats: SeatPoint[] = [
  { seatKey: 'k1', x: 1, y: 1, displayState: 'FREE', restricted: false },
  { seatKey: 'k2', x: 2, y: 1, displayState: 'OCCUPIED' },
  { seatKey: 'k3', x: 1, y: 2, displayState: 'RESERVED_BY_ITEM', restricted: true },
  { seatKey: 'k4', x: 2, y: 2, displayState: 'UNCONFIRMED' },
]

describe('D 模块前端规则', () => {
  it('四态标签覆盖空闲/有人/物品/未确认', () => {
    expect(displayStateLabel('FREE')).toBe('空闲')
    expect(displayStateLabel('OCCUPIED')).toBe('有人就座')
    expect(displayStateLabel('RESERVED_BY_ITEM')).toBe('物品占座')
    expect(displayStateLabel('UNCONFIRMED')).toBe('暂未确认')
    expect(displayStateLabel('UNKNOWN_VALUE')).toBe('暂未确认')
  })

  it('仅空闲且未暂停推荐的座位允许反馈', () => {
    expect(isFeedbackEligible(seats[0])).toBe(true)
    expect(isFeedbackEligible({ ...seats[0], restricted: true })).toBe(false)
    expect(isFeedbackEligible(seats[1])).toBe(false)
    expect(isFeedbackEligible(null)).toBe(false)
    expect(restrictionNote({ restricted: true })).toBe('安全提示：该座位暂停推荐')
    expect(restrictionNote({ restricted: undefined })).toBe('限制信息待核，不推荐该座位')
  })

  it('SVG 布局按坐标网格归一化', () => {
    const layout = layoutSeats(seats)
    expect(layout.cols).toBe(2)
    expect(layout.rows).toBe(2)
    expect(layout.items).toHaveLength(4)
    expect(layout.width).toBeGreaterThan(0)
    const k2 = layout.items.find((item) => item.seatKey === 'k2')!
    const k1 = layout.items.find((item) => item.seatKey === 'k1')!
    expect(k2.cx).toBeGreaterThan(k1.cx)
    expect(k2.cy).toBe(k1.cy)
  })

  it('回放时点仅接受带时区的完整秒级 ISO 时间', () => {
    expect(normalizeReplayAt(' 2026-12-22T08:30:00+08:00 ')).toBe('2026-12-22T08:30:00+08:00')
    expect(normalizeReplayAt('2026-12-22T00:30:00.500Z')).toBe('2026-12-22T00:30:00.500Z')
    expect(normalizeReplayAt('2026-12-22T08:30+08:00')).toBeNull()
    expect(normalizeReplayAt('2026-12-22 08:30:00')).toBeNull()
  })

  it('解析 SSE 记录并保留半包', () => {
    const first = parseSseBuffer(
      'event: state\ndata: {"layoutVersion":1,"source":"SIMULATED","latestCaptureTime":"2026-12-22T00:00:00Z","seats":[]}\n\nevent: inv',
    )
    expect(first.records).toHaveLength(1)
    expect(first.records[0].event).toBe('state')
    expect(first.rest).toBe('event: inv')
    const second = parseSseBuffer(
      `${first.rest}alid\ndata: {"layoutVersion":1,"invalid":{"type":"PAUSED","since":"2026-12-22T00:00:00Z"},"seatKeys":["k1"]}\n\n`,
    )
    expect(second.records[0].event).toBe('invalid')
    expect(second.rest).toBe('')
  })
})
