import { describe, expect, it } from 'vitest'
import { parseSseBuffer } from './api'
import {
  displayStateLabel,
  feedbackContextIdempotencyKey,
  isFeedbackEligible,
  layoutSeats,
  normalizeReplayAt,
  remainingInvalidKeys,
  restrictionNote,
  seatPresentation,
  type SeatPoint,
} from './rules'

const seats: SeatPoint[] = [
  { seatKey: 'k1', x: 1, y: 1, displayState: 'FREE', restricted: false },
  { seatKey: 'k2', x: 2, y: 1, displayState: 'OCCUPIED', restricted: false },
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

  it('仅空闲且已确认未受限（restricted=false）的座位允许反馈', () => {
    expect(isFeedbackEligible(seats[0])).toBe(true)
    expect(isFeedbackEligible({ ...seats[0], restricted: undefined })).toBe(false)
    expect(isFeedbackEligible({ ...seats[0], restricted: true })).toBe(false)
    expect(isFeedbackEligible(seats[1])).toBe(false)
    expect(isFeedbackEligible(seats[3])).toBe(false)
    expect(isFeedbackEligible(null)).toBe(false)
    expect(restrictionNote({ restricted: true })).toBe('安全提示：该座位暂停推荐')
    expect(restrictionNote({ restricted: undefined })).toBe('限制信息不可用/待核，不推荐且不显示可用')
    expect(restrictionNote({ restricted: false })).toBe('')
  })

  it('限制未知时呈现为不可用/待核而非绿色空闲', () => {
    const unknown = seatPresentation({ ...seats[0], restricted: undefined })
    expect(unknown.unknownRestriction).toBe(true)
    expect(unknown.label).toBe('限制信息缺失（不显示可用）')
    expect(unknown.color).not.toBe('#18794e')
    expect(unknown.accessibleLabel).toContain('限制信息不可用/待核')
    expect(unknown.accessibleLabel).toContain('不显示可用')
    const confirmedFree = seatPresentation(seats[0])
    expect(confirmedFree.unknownRestriction).toBe(false)
    expect(confirmedFree.label).toBe('空闲')
    expect(seatPresentation({ ...seats[1], restricted: undefined }).unknownRestriction).toBe(true)
    expect(seatPresentation(seats[2]).accessibleLabel).toBe('物品占座，暂停推荐')
  })

  it('SVG 布局按实际坐标比例映射并保留空列/空行的相对间距', () => {
    const layout = layoutSeats(seats)
    expect(layout.cols).toBe(2)
    expect(layout.rows).toBe(2)
    expect(layout.items).toHaveLength(4)
    expect(layout.width).toBeGreaterThan(0)
    const k2 = layout.items.find((item) => item.seatKey === 'k2')!
    const k1 = layout.items.find((item) => item.seatKey === 'k1')!
    expect(k2.cx).toBeGreaterThan(k1.cx)
    expect(k2.cy).toBe(k1.cy)

    const dense = layoutSeats([
      { seatKey: 'a', x: 0, y: 0, displayState: 'FREE', restricted: false },
      { seatKey: 'b', x: 1, y: 0, displayState: 'FREE', restricted: false },
      { seatKey: 'c', x: 2, y: 0, displayState: 'FREE', restricted: false },
    ])
    const sparse = layoutSeats([
      { seatKey: 'a', x: 0, y: 0, displayState: 'FREE', restricted: false },
      { seatKey: 'b', x: 1, y: 0, displayState: 'FREE', restricted: false },
      { seatKey: 'c', x: 3, y: 0, displayState: 'FREE', restricted: false },
    ])
    const denseGap =
      dense.items.find((item) => item.seatKey === 'b')!.cx -
      dense.items.find((item) => item.seatKey === 'a')!.cx
    const sparseGap =
      sparse.items.find((item) => item.seatKey === 'b')!.cx -
      sparse.items.find((item) => item.seatKey === 'a')!.cx
    expect(denseGap).toBeGreaterThan(sparseGap)
    const sparseLastGap =
      sparse.items.find((item) => item.seatKey === 'c')!.cx -
      sparse.items.find((item) => item.seatKey === 'b')!.cx
    expect(sparseLastGap).toBeGreaterThan(sparseGap)
  })

  it('反馈上下文幂等键随 pageId/座位/随机 nonce 变化且不超过 128 字符', () => {
    const first = feedbackContextIdempotencyKey('pg_1', 'k1', 'nonce-a')
    const second = feedbackContextIdempotencyKey('pg_1', 'k1', 'nonce-b')
    const newPage = feedbackContextIdempotencyKey('pg_2', 'k1', 'nonce-a')
    const otherSeat = feedbackContextIdempotencyKey('pg_1', 'k2', 'nonce-a')
    expect(first).not.toBe(second)
    expect(first).not.toBe(newPage)
    expect(first).not.toBe(otherSeat)
    expect(first.length).toBeLessThanOrEqual(128)
    expect(feedbackContextIdempotencyKey('p'.repeat(200), 'k'.repeat(200), 'n'.repeat(200)).length).toBeLessThanOrEqual(128)
  })

  it('失效座位集合仅在受影响的每个座位恢复新有效帧后才清空', () => {
    expect(
      remainingInvalidKeys(['k1', 'k2'], [{ seatKey: 'k1', displayState: 'FREE' }]),
    ).toEqual(['k2'])
    expect(
      remainingInvalidKeys(['k1', 'k2'], [{ seatKey: 'k1', displayState: 'UNCONFIRMED' }]),
    ).toEqual(['k1', 'k2'])
    expect(
      remainingInvalidKeys(
        ['k1', 'k2'],
        [
          { seatKey: 'k1', displayState: 'FREE' },
          { seatKey: 'k2', displayState: 'OCCUPIED' },
        ],
      ),
    ).toEqual([])
    expect(remainingInvalidKeys(['k1'], [])).toEqual(['k1'])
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
