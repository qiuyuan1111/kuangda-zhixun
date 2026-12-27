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
  icon: 'check' | 'person' | 'bag' | 'question'
  color: string
}

export const DISPLAY_STATE_META: Record<DisplayState, DisplayStateMeta> = {
  FREE: { label: '空闲', icon: 'check', color: '#096047' },
  OCCUPIED: { label: '有人就座', icon: 'person', color: '#365c91' },
  RESERVED_BY_ITEM: { label: '物品占座', icon: 'bag', color: '#844c08' },
  UNCONFIRMED: { label: '暂未确认', icon: 'question', color: '#506070' },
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
  if (typeof seat.restricted === 'boolean') {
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
    color: seat.displayState === 'FREE' ? '#506070' : base.color,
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
  if (typeof seat.restricted !== 'boolean') return '限制信息不可用/待核，不推荐且不显示可用'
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


export function locationText(value: string | null | undefined) {
  return value?.trim() || '未提供'
}

export function floorText(floor: number | null | undefined) {
  return Number.isInteger(floor) ? floor + ' 层' : '未提供'
}

export function seatSummary(seats: SeatPoint[]) {
  const counts: Record<DisplayState, number> = {
    FREE: 0, OCCUPIED: 0, RESERVED_BY_ITEM: 0, UNCONFIRMED: 0,
  }
  let locked = 0
  let pending = 0
  let available = 0
  let confirmed = false
  for (const seat of seats) {
    // B 的原始观测与 E 的可推荐资格分别计数。
    const state = DISPLAY_STATE_ORDER.includes(seat.displayState) ? seat.displayState : 'UNCONFIRMED'
    counts[state]++
    if (seat.restricted === true) locked++
    if (typeof seat.restricted !== 'boolean') pending++
    else if (state !== 'UNCONFIRMED') confirmed = true
    if (isFeedbackEligible(seat)) available++
  }
  return { counts, locked, pending, available: confirmed ? available : null }
}

export const TARGET_SIZE = 44

// Preserve the relative spacing of rows and aisles. The minimum scale depends on the
// nearest pair of seats, not on viewport width. Tightly spaced seats scroll together.
export function layoutSeats(seats: SeatPoint[]): SeatLayout {
  const xs = new Set(seats.map(s => s.x))
  const ys = new Set(seats.map(s => s.y))
  const minX = seats.length ? Math.min(...xs) : 0
  const minY = seats.length ? Math.min(...ys) : 0
  const dx = seats.length ? Math.max(...xs) - minX : 0
  const dy = seats.length ? Math.max(...ys) - minY : 0
  let nearest = Infinity
  let nearestX = Infinity
  let nearestY = Infinity
  for (let i = 0; i < seats.length; i++) {
    const a = seats[i]!
    for (let j = 0; j < i; j++) {
      const b = seats[j]!
      const gapX = Math.abs(a.x - b.x)
      const gapY = Math.abs(a.y - b.y)
      if (gapX) nearestX = Math.min(nearestX, gapX)
      if (gapY) nearestY = Math.min(nearestY, gapY)
      const gap = Math.max(gapX, gapY)
      if (gap > 0) nearest = Math.min(nearest, gap)
    }
  }
  // Normalized grids can have different row and column pitches. Keep gaps
  // proportional on each axis, without magnifying tiny offsets in staggered rows.
  function scale(span: number, smallestGap: number) {
    return span ? Math.max((TARGET_SIZE + 2) / Math.max(nearest, smallestGap), 168 / span) : 1
  }
  const scaleX = scale(dx, nearestX)
  const scaleY = scale(dy, nearestY)
  const padding = TARGET_SIZE / 2 + 5
  const width = Math.ceil(dx * scaleX) + 2 * padding
  const height = Math.ceil(dy * scaleY) + 2 * padding
  const items = seats.map(seat => ({
    ...seat,
    cx: padding + (seat.x - minX) * scaleX,
    cy: padding + (seat.y - minY) * scaleY,
  }))
  return { cols: xs.size, rows: ys.size, width, height, items }
}
