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

export interface SeatPresentation extends DisplayStateMeta {
  unknownRestriction: boolean
  accessibleLabel: string
}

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

export function seatPresentation(seat: SeatPoint): SeatPresentation {
  const base = displayStateMeta(seat.displayState)
  if (seat.restricted !== undefined) {
    return {
      ...base,
      unknownRestriction: false,
      accessibleLabel: `${base.label}${seat.restricted ? '，暂停推荐' : ''}`,
    }
  }
  const label = seat.displayState === 'FREE' ? '限制信息缺失（不显示可用）' : `${base.label}·限制待核`
  return {
    label,
    icon: base.icon,
    color: seat.displayState === 'FREE' ? '#667085' : base.color,
    unknownRestriction: true,
    accessibleLabel: `${base.label}，限制信息不可用/待核，不推荐${seat.displayState === 'FREE' ? '，不显示可用' : ''}`,
  }
}

export function isFeedbackEligible(
  seat: Pick<SeatPoint, 'displayState' | 'restricted'> | null | undefined,
): boolean {
  return Boolean(seat) && seat?.displayState === 'FREE' && seat.restricted === false
}

export function restrictionNote(seat: Pick<SeatPoint, 'restricted'>): string {
  if (seat.restricted === true) return '安全提示：该座位暂停推荐'
  if (seat.restricted === undefined) return '限制信息不可用/待核，不推荐且不显示可用'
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

export function feedbackContextIdempotencyKey(
  pageId: string,
  seatKey: string,
  nonce: string,
): string {
  const seed = `${pageId}|${seatKey}|${nonce}`
  let hash = 2166136261
  for (let index = 0; index < seed.length; index += 1) {
    hash ^= seed.charCodeAt(index)
    hash = Math.imul(hash, 16777619)
  }
  return `feedback-context-${(hash >>> 0).toString(16)}-${nonce}`.slice(0, 128)
}

export function remainingInvalidKeys(
  affected: string[],
  updates: Array<{ seatKey: string; displayState: DisplayState }>,
): string[] {
  const restored = new Set(
    updates.filter((item) => item.displayState !== 'UNCONFIRMED').map((item) => item.seatKey),
  )
  return affected.filter((key) => !restored.has(key))
}

export interface LaidOutSeat extends SeatPoint {
  cx: number
  cy: number
}

export interface SeatLayout {
  width: number
  height: number
  cols: number
  rows: number
  items: LaidOutSeat[]
}

const HORIZONTAL_PADDING = 44
const VERTICAL_PADDING = 36

export function layoutSeats(seats: SeatPoint[]): SeatLayout {
  const xs = [...new Set(seats.map((seat) => seat.x))].sort((a, b) => a - b)
  const ys = [...new Set(seats.map((seat) => seat.y))].sort((a, b) => a - b)
  const cols = Math.max(1, xs.length)
  const rows = Math.max(1, ys.length)
  const minX = xs.length ? xs[0] : 0
  const maxX = xs.length ? xs[xs.length - 1] : 0
  const minY = ys.length ? ys[0] : 0
  const maxY = ys.length ? ys[ys.length - 1] : 0
  const spanX = maxX - minX
  const spanY = maxY - minY

  const width = spanX > 0 ? 700 : 260
  const height =
    spanX > 0 && spanY > 0
      ? Math.max(220, Math.min(460, Math.round((width * spanY) / spanX)))
      : spanY > 0
        ? 420
        : 180
  const usableWidth = width - HORIZONTAL_PADDING * 2
  const usableHeight = height - VERTICAL_PADDING * 2
  const items = seats.map((seat) => ({
    ...seat,
    cx:
      spanX > 0
        ? HORIZONTAL_PADDING + ((seat.x - minX) / spanX) * usableWidth
        : width / 2,
    cy:
      spanY > 0
        ? VERTICAL_PADDING + ((seat.y - minY) / spanY) * usableHeight
        : height / 2,
  }))
  return { cols, rows, width, height, items }
}
