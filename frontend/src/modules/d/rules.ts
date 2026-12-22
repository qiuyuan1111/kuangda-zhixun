export type DisplayState = 'FREE' | 'OCCUPIED' | 'RESERVED_BY_ITEM' | 'UNCONFIRMED'
export type InvalidType = 'PAUSED' | 'STREAM_LOST' | 'INFERENCE_FAILED' | 'STALE'

export interface SeatPoint {
  seatKey: string
  x: number
  y: number
  displayState: DisplayState
  restricted?: boolean
}

export interface DisplayStateMeta {
  label: string
  icon: string
  color: string
}

export const DISPLAY_STATE_META: Record<DisplayState, DisplayStateMeta> = {
  FREE: { label: '空闲', icon: '空', color: '#18794e' },
  OCCUPIED: { label: '有人就座', icon: '人', color: '#b42318' },
  RESERVED_BY_ITEM: { label: '物品占座', icon: '物', color: '#9a6700' },
  UNCONFIRMED: { label: '暂未确认', icon: '?', color: '#667085' },
}

export const DISPLAY_STATE_ORDER: DisplayState[] = [
  'FREE',
  'OCCUPIED',
  'RESERVED_BY_ITEM',
  'UNCONFIRMED',
]

const INVALID_LABELS: Record<InvalidType, string> = {
  PAUSED: '监测暂停',
  STREAM_LOST: '视频断流',
  INFERENCE_FAILED: '识别失败',
  STALE: '状态超龄',
}

export function displayStateMeta(state: string): DisplayStateMeta {
  return DISPLAY_STATE_META[state as DisplayState] ?? DISPLAY_STATE_META.UNCONFIRMED
}

export function displayStateLabel(state: string): string {
  return displayStateMeta(state).label
}

export function invalidTypeLabel(type: string): string {
  return INVALID_LABELS[type as InvalidType] ?? type
}

export function isFeedbackEligible(seat: Pick<SeatPoint, 'displayState' | 'restricted'> | null | undefined): boolean {
  return Boolean(seat) && seat?.displayState === 'FREE' && seat.restricted !== true
}

export function restrictionNote(seat: Pick<SeatPoint, 'restricted'>): string {
  if (seat.restricted === true) return '安全提示：该座位暂停推荐'
  if (seat.restricted === undefined) return '限制信息待核，不推荐该座位'
  return ''
}

export function todayInCampus(now = new Date()): string {
  return new Intl.DateTimeFormat('en-CA', {
    timeZone: 'Asia/Shanghai',
    year: 'numeric',
    month: '2-digit',
    day: '2-digit',
  }).format(now)
}

export function campusDateTime(now = new Date()): string {
  const parts = new Intl.DateTimeFormat('en-CA', {
    timeZone: 'Asia/Shanghai',
    year: 'numeric',
    month: '2-digit',
    day: '2-digit',
    hour: '2-digit',
    minute: '2-digit',
    second: '2-digit',
    hour12: false,
  }).formatToParts(now)
  const pick = (type: string) => parts.find((part) => part.type === type)?.value ?? '00'
  return `${pick('year')}-${pick('month')}-${pick('day')}T${pick('hour')}:${pick('minute')}:${pick('second')}+08:00`
}

export function formatDateTime(value: string | null | undefined): string {
  if (!value) return '暂无'
  const time = Date.parse(value)
  if (!Number.isFinite(time)) return value
  return new Date(time).toLocaleString('zh-CN', {
    timeZone: 'Asia/Shanghai',
    hour12: false,
  })
}

const REPLAY_AT_PATTERN = /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(\.\d{1,9})?(Z|[+-]\d{2}:\d{2})$/

export function normalizeReplayAt(value: string): string | null {
  const trimmed = value.trim()
  if (!REPLAY_AT_PATTERN.test(trimmed)) return null
  const time = Date.parse(trimmed)
  if (!Number.isFinite(time)) return null
  return trimmed
}

export interface LaidOutSeat extends SeatPoint {
  cx: number
  cy: number
  col: number
  row: number
}

export interface SeatLayout {
  width: number
  height: number
  cols: number
  rows: number
  items: LaidOutSeat[]
}

const CELL_WIDTH = 72
const CELL_HEIGHT = 54
const PADDING = 20

export function layoutSeats(seats: SeatPoint[]): SeatLayout {
  const xs = [...new Set(seats.map((seat) => seat.x))].sort((a, b) => a - b)
  const ys = [...new Set(seats.map((seat) => seat.y))].sort((a, b) => a - b)
  const cols = Math.max(1, xs.length)
  const rows = Math.max(1, ys.length)
  const items = seats.map((seat) => {
    const col = xs.indexOf(seat.x)
    const row = ys.indexOf(seat.y)
    return {
      ...seat,
      col,
      row,
      cx: PADDING + col * CELL_WIDTH + CELL_WIDTH / 2,
      cy: PADDING + row * CELL_HEIGHT + CELL_HEIGHT / 2,
    }
  })
  return {
    cols,
    rows,
    width: PADDING * 2 + cols * CELL_WIDTH,
    height: PADDING * 2 + rows * CELL_HEIGHT,
    items,
  }
}
