import { afterEach, describe, expect, it, vi } from 'vitest'
import { getHistory, getLatest, seatSummary, type Frame } from './api'

const snapshot: Frame = {
  roomId: 'B2-B204', layoutVersion: 1, cameraId: 'TEST-01', sessionId: '2001',
  captureTime: '2026-12-22T02:00:00.000Z', publishTime: '2026-12-22T02:00:01.000Z',
  source: 'SIMULATED', modelVersion: 'test-v1',
  seats: [
    { posId: 'P01', state: 'AVAILABLE', valid: true },
    { posId: 'P02', state: 'OCCUPIED', valid: true },
    { posId: 'P03', state: 'RESERVED_BY_ITEM', valid: true },
    { posId: 'P04', state: 'UNKNOWN', valid: false },
    { posId: 'P05', state: 'AVAILABLE', valid: true },
    { posId: 'P06', state: 'OCCUPIED', valid: true },
  ],
}
const time = Date.parse(snapshot.captureTime)
const range = { from: '2026-12-22T10:00:00+08:00', to: '2026-12-22T10:30:00+08:00', page: 1 }

function respond(data: unknown, code = 0) {
  const fetcher = vi.fn().mockResolvedValue(new Response(
    JSON.stringify({ code, message: 'test', traceId: 'test-id', data }),
    { status: code ? 403 : 200 },
  ))
  vi.stubGlobal('fetch', fetcher)
  return fetcher
}

afterEach(() => vi.unstubAllGlobals())

describe('B 监测状态', () => {
  it('通过公共客户端读取 B2-B204 最新状态，仅有效空闲位计入空闲', async () => {
    const fetcher = respond(snapshot)
    const frame = await getLatest()
    expect(fetcher.mock.calls[0]?.[0]).toBe('/api/v1/monitor/rooms/B2-B204/states/latest')
    expect(seatSummary(frame, false, time).counts).toEqual({
      AVAILABLE: 2, OCCUPIED: 2, RESERVED_BY_ITEM: 1, UNKNOWN: 1,
    })
  })

  it('失效的空闲位置按未知显示，不改变接口数据', () => {
    const frame = { ...snapshot, seats: [{ posId: 'P01', state: 'AVAILABLE' as const, valid: false }] }
    expect(seatSummary(frame, false, time).allUnknown).toBe(true)
    expect(frame.seats[0]?.state).toBe('AVAILABLE')
  })

  it('采集后 90 秒仍有效，超时或未来的实时帧按未知处理，历史保留原状态', () => {
    expect(seatSummary(snapshot, false, time + 90_000).counts.AVAILABLE).toBe(2)
    expect(seatSummary(snapshot, false, time + 90_001).counts.UNKNOWN).toBe(6)
    expect(seatSummary(snapshot, false, time - 1).allUnknown).toBe(true)
    expect(seatSummary(snapshot, true, time + 90_001).counts.AVAILABLE).toBe(2)
  })

  it('拒绝把回放作为当前状态', async () => {
    respond({ ...snapshot, source: 'REPLAY' })
    await expect(getLatest()).rejects.toThrow('回放')
  })

  it('不展示错教室或重复位置的帧', async () => {
    respond({ ...snapshot, roomId: 'OTHER' })
    await expect(getLatest()).rejects.toThrow('核对')
    respond({ ...snapshot, seats: [...snapshot.seats, ...snapshot.seats] })
    await expect(getLatest()).rejects.toThrow('核对')
  })

  it('历史按帧分页并正确编码时区，保留六座完整回放', async () => {
    const frame = { ...snapshot, source: 'REPLAY' }
    const fetcher = respond({ items: [frame], page: 2, pageSize: 1, total: 2 })
    const result = await getHistory({ ...range, page: 2 })
    const url = new URL(fetcher.mock.calls[0]?.[0], 'http://localhost')
    expect(url.pathname).toBe('/api/v1/monitor/rooms/B2-B204/states/history')
    expect(Object.fromEntries(url.searchParams)).toEqual({ ...range, page: '2', pageSize: '1' })
    expect(result).toEqual({ frame, total: 2 })
  })

  it('没有历史记录时不合成座位', async () => {
    respond({ items: [], page: 1, pageSize: 1, total: 0 })
    expect(await getHistory(range)).toEqual({ frame: null, total: 0 })
  })

  it('不发送非法时间范围，保留接口权限错误', async () => {
    const fetcher = respond(null, 40301)
    await expect(getHistory({ ...range, to: range.from })).rejects.toThrow('结束时间')
    expect(fetcher).not.toHaveBeenCalled()
    await expect(getLatest()).rejects.toMatchObject({ code: 40301, traceId: 'test-id' })
  })
})
