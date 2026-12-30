import { ApiError } from '@/api/client'
import type {
  AgentFallbackKeep,
  NearbyRoomItem,
  RoomItem,
  SortOption,
  StaleState,
  UnavailableScope,
} from './api'

const STALE_LABELS: Record<StaleState, string> = {
  FRESH: '新鲜 FRESH',
  EXPIRED: '已过期 EXPIRED',
  UNKNOWN: '未知 UNKNOWN',
}

const ERROR_HINTS: Record<number, string> = {
  40001: '参数有误',
  40101: '未登录或令牌无效',
  40301: '仅普通学生可访问寻座首页',
  40401: '楼栋不存在或已停用',
  42901: '请求过于频繁',
  50301: '查询服务暂不可用',
}

export function staleLabel(stale: string): string {
  return STALE_LABELS[stale as StaleState] ?? (stale || '未知')
}

/**
 * 可推荐空座展示文案：null 表示未知/暂未确认，禁止以 0 代替；过期不推荐。
 */
export function freeSeatText(room: Pick<RoomItem, 'recommendableFree' | 'stale'>): string {
  if (room.recommendableFree === null || room.recommendableFree === undefined) {
    return room.stale === 'EXPIRED' ? '已过期（不推荐）' : '未知'
  }
  if (room.stale !== 'FRESH') {
    return `${room.recommendableFree} 个（${room.stale === 'EXPIRED' ? '已过期，不推荐' : '状态未知，不推荐'}）`
  }
  return `${room.recommendableFree} 个可推荐空座`
}

export function isRecommendable(
  room: Pick<RoomItem, 'eligibility' | 'stale' | 'recommendableFree'>,
): boolean {
  return (
    room.eligibility === 'AVAILABLE' &&
    room.stale === 'FRESH' &&
    typeof room.recommendableFree === 'number'
  )
}

export function notRecommendableReason(
  room: Pick<RoomItem, 'eligibility' | 'stale' | 'recommendableFree'>,
): string {
  if (room.eligibility !== 'AVAILABLE') return '教室当前不可用'
  if (room.stale === 'EXPIRED') return '监测数据已过期，不推荐进入座位分布'
  if (room.stale === 'UNKNOWN') return '监测状态未知，不推荐进入座位分布'
  if (room.recommendableFree === null || room.recommendableFree === undefined) {
    return '空座数未知，不推荐进入座位分布'
  }
  return ''
}

export interface SearchConditions {
  date: string
  slot: string
  building: string
  minFree: number
  sort: SortOption
  page: number
}

/** 在发起请求前冻结当次查询条件，避免后续表单修改污染在途响应与结果跳转。 */
export function createSearchConditions(input: {
  date: string
  slot: string
  building: string
  minFree: number | null | undefined
  sort: SortOption
  page: number
}): SearchConditions {
  return {
    date: input.date,
    slot: input.slot,
    building: input.building.trim(),
    minFree: input.minFree ?? 0,
    sort: input.sort,
    page: input.page,
  }
}

export function sameSearchConditions(a: SearchConditions, b: SearchConditions): boolean {
  return (
    a.date === b.date &&
    a.slot === b.slot &&
    a.building === b.building &&
    a.minFree === b.minFree &&
    a.sort === b.sort &&
    a.page === b.page
  )
}

/** 学生端跳转 D 模块座位分布页（UI-21），不在前端展示内部位置 ID。 */
export function seatMapPath(roomId: string, date: string, slot: string): string {
  const params = new URLSearchParams({ date, slot })
  return `/rooms/${encodeURIComponent(roomId)}?${params.toString()}`
}

/** 跳转只读取结果快照中的日期与时段，禁止使用已被修改但尚未查询的表单值。 */
export function seatMapPathForConditions(roomId: string, conditions: SearchConditions): string {
  return seatMapPath(roomId, conditions.date, conditions.slot)
}

export function describeUnavailableScope(scope: UnavailableScope): string {
  const parts = [scope.buildingId, scope.venueCategory, scope.date, scope.periodPair].filter(Boolean)
  return `${parts.join(' · ')}（来源不可用 ${scope.reason}）`
}

/** 区分“查询成功但无候选”与“来源数据不可用”。 */
export function emptyResultText(unavailableScopeCount: number): string {
  return unavailableScopeCount > 0
    ? '该范围内暂无可用候选教室（部分范围来源不可用，请勿视为 0 空座）'
    : '暂无符合条件的候选教室，请调整筛选条件'
}

export function validateRoomQuery(input: {
  date: string
  slot: string
  building: string
  minFree: number | null | undefined
}): string | null {
  if (!input.date) return '请选择查询日期'
  if (!/^\d{4}-\d{2}-\d{2}$/.test(input.date)) return '日期格式应为 YYYY-MM-DD'
  if (!/^S([1-9]|1[0-2])$/.test(input.slot)) return '请选择具体时段'
  const building = input.building.trim()
  if (building && building.length > 16) return '楼栋编号长度应为 1～16'
  if (
    typeof input.minFree === 'number' &&
    (input.minFree < 0 || input.minFree > 200 || !Number.isInteger(input.minFree))
  ) {
    return '最低空座应为 0～200 的整数'
  }
  return null
}

export function describeSearchError(error: unknown): string {
  if (error instanceof ApiError) {
    const hint = ERROR_HINTS[error.code]
    const base = hint ? `${hint}：${error.message}` : error.message
    return `${base}${error.traceId ? `（traceId: ${error.traceId}）` : ''}`
  }
  return error instanceof Error ? error.message : '查询失败，请稍后重试'
}

export function nearbySeatNowText(item: Pick<NearbyRoomItem, 'freeSeatNow'>): string {
  return item.freeSeatNow === null || item.freeSeatNow === undefined
    ? '未知/样本不足'
    : `${item.freeSeatNow} 个`
}

export function nearbySeatRangeText(
  item: Pick<NearbyRoomItem, 'freeSeatLow' | 'freeSeatHigh'>,
): string {
  if (item.freeSeatLow !== null && item.freeSeatLow !== undefined
    && item.freeSeatHigh !== null && item.freeSeatHigh !== undefined) {
    return `${item.freeSeatLow}～${item.freeSeatHigh} 个`
  }
  if (item.freeSeatLow !== null && item.freeSeatLow !== undefined) return `下界 ${item.freeSeatLow} 个`
  if (item.freeSeatHigh !== null && item.freeSeatHigh !== undefined) return `上界 ${item.freeSeatHigh} 个`
  return '未知/样本不足'
}

export function seatProbabilityText(value: NearbyRoomItem['seatProbability']): string {
  const labels: Record<NearbyRoomItem['seatProbability'], string> = {
    HIGH: '高',
    MEDIUM: '中',
    LOW: '低',
    INSUFFICIENT: '样本不足',
  }
  return labels[value]
}

export function describeChatError(error: unknown): string {
  if (error instanceof ApiError) {
    return `${error.message}${error.traceId ? `（traceId: ${error.traceId}）` : ''}`
  }
  return error instanceof Error ? error.message : '智能寻座失败，请稍后重试'
}

/** fallback.keep 转为普通筛选页可识别的查询参数，仅带入普通筛选表单已有字段。 */
export function fallbackSearchPath(keep?: AgentFallbackKeep | null): string {
  const params = new URLSearchParams()
  if (keep?.date && /^\d{4}-\d{2}-\d{2}$/.test(keep.date)) params.set('date', keep.date)
  if (keep?.slot && /^S([1-9]|1[0-2])$/.test(keep.slot)) params.set('slot', keep.slot)
  const building = keep?.building?.trim()
  if (building) params.set('building', building.slice(0, 64))
  const minFree = keep?.minFree
  if (typeof minFree === 'number' && Number.isInteger(minFree) && minFree >= 0 && minFree <= 200) {
    params.set('minFree', String(minFree))
  }
  const query = params.toString()
  return query ? `/search?${query}` : '/search'
}

/** 将内部单节编号（S1~S12）转为面向用户的“第3-4节”双节段表达，不暴露 S 编号。 */
export function periodLabel(slot?: string | null): string {
  if (!slot) return ''
  const matched = /^S(\d{1,2})$/i.exec(slot.trim())
  if (!matched) return slot
  const n = Number(matched[1])
  if (n < 1 || n > 12) return slot
  const start = n % 2 === 1 ? n : n - 1
  return `第${start}-${start + 1}节`
}

/** 从后端时间字符串中取出用户实际询问的时:分，用于回复展示，不做时段改写。 */
export function arrivalTimeLabel(iso?: string | null): string {
  if (!iso) return ''
  const matched = /T(\d{2}):(\d{2})/.exec(iso)
  return matched ? `${matched[1]}:${matched[2]}` : ''
}

export function fallbackKeepSummary(keep?: AgentFallbackKeep | null): string {
  const parts: string[] = []
  if (keep?.date && /^\d{4}-\d{2}-\d{2}$/.test(keep.date)) parts.push(`日期 ${keep.date}`)
  const arrivalTime = arrivalTimeLabel(keep?.arriveAt)
  if (arrivalTime) {
    parts.push(`时间 ${arrivalTime}`)
  } else if (keep?.slot && /^S([1-9]|1[0-2])$/.test(keep.slot)) {
    parts.push(periodLabel(keep.slot))
  }
  const building = keep?.building?.trim()
  if (building) parts.push(`教学楼 ${building.slice(0, 64)}`)
  const minFree = keep?.minFree
  if (typeof minFree === 'number' && Number.isInteger(minFree) && minFree >= 0 && minFree <= 200) {
    parts.push(`最少空座 ${minFree}`)
  }
  return parts.join('、')
}
