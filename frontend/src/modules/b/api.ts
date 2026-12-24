import { apiGet } from '@/api/client'

export const ROOM_ID = 'B2-B204'
const BASE = `/api/v1/monitor/rooms/${ROOM_ID}/states`
const STATE_TTL_MS = 90_000

export const seatLabels = {
  AVAILABLE: '空闲',
  OCCUPIED: '有人就座',
  RESERVED_BY_ITEM: '物品占座',
  UNKNOWN: '未知',
} as const

export type SeatState = keyof typeof seatLabels

interface Seat {
  posId: string
  state: SeatState
  valid: boolean
}

export interface Frame {
  roomId: string
  layoutVersion: number
  cameraId: string
  sessionId: string
  captureTime: string
  publishTime: string
  source: 'SIMULATED' | 'LIVE' | 'REPLAY'
  modelVersion: string
  seats: Seat[]
}

interface HistoryPage {
  items: Frame[]
  page: number
  pageSize: number
  total: number
}

// 按帧翻页，每次展示该帧的全部位置。
export type HistoryQuery = { from: string; to: string; page: number }

function checkFrame(frame: Frame, latest: boolean): Frame {
  if (
    frame?.roomId !== ROOM_ID ||
    !Array.isArray(frame.seats) ||
    !frame.seats.length ||
    frame.seats.some((seat) => !seat?.posId) ||
    new Set(frame.seats.map((seat) => seat.posId)).size !== frame.seats.length ||
    !Number.isFinite(Date.parse(frame.captureTime)) ||
    !frame.modelVersion ||
    !['LIVE', 'SIMULATED', 'REPLAY'].includes(frame.source)
  ) {
    throw new Error('无法核对教室或座位数据，请重新查询。')
  }
  if (latest && frame.source === 'REPLAY') {
    throw new Error('最新状态收到回放数据，已停止展示。')
  }
  return frame
}

export async function getLatest(signal?: AbortSignal): Promise<Frame> {
  const { data } = await apiGet<Frame>(`${BASE}/latest`, { signal })
  return checkFrame(data, true)
}

export async function getHistory({ from, to, page }: HistoryQuery, signal?: AbortSignal) {
  if (!(Date.parse(from) < Date.parse(to))) throw new Error('结束时间应晚于开始时间。')
  const params = new URLSearchParams({ from, to, page: String(page), pageSize: '1' })
  const { data } = await apiGet<HistoryPage>(`${BASE}/history?${params}`, { signal })
  if (!Array.isArray(data?.items) || data.page !== page || data.items.length > 1) {
    throw new Error('历史记录返回异常，请重新查询。')
  }
  return {
    frame: data.items.length ? checkFrame(data.items[0]!, false) : null,
    total: data.total,
  }
}

// 观测有效期从采集时刻算起。历史查询始终按当时的有效性展示。
export function seatSummary(frame: Frame, history: boolean, now: number) {
  const age = now - Date.parse(frame.captureTime)
  const expired = !history && (age > STATE_TTL_MS || age < 0)
  const counts: Record<SeatState, number> = {
    AVAILABLE: 0, OCCUPIED: 0, RESERVED_BY_ITEM: 0, UNKNOWN: 0,
  }
  const seats = frame.seats.map(({ posId, state, valid }) => {
    const known = Object.prototype.hasOwnProperty.call(seatLabels, state)
    const status = !expired && valid === true && known ? state : 'UNKNOWN'
    counts[status]++
    return { posId, status }
  })
  return { counts, seats, expired, allUnknown: counts.UNKNOWN === seats.length }
}
