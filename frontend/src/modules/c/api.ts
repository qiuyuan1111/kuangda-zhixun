import { apiGet } from '@/api/client'

export type StaleState = 'FRESH' | 'EXPIRED' | 'UNKNOWN'
export type EligibilityState = 'AVAILABLE' | 'UNAVAILABLE'
export type SortOption = 'FREE_DESC' | 'LOCATION_ASC'

export interface RoomItem {
  roomId: string
  building: string
  floor: number
  roomNo: string
  eligibility: EligibilityState
  noticeSlot: string
  recommendableFree: number | null
  latestCaptureTime: string | null
  stale: StaleState
  sortRule: string
}

export interface UnavailableScope {
  campus: string
  buildingId: string
  venueCategory: string
  date: string
  periodPair: string
  reason: string
}

export interface RoomListData {
  items: RoomItem[]
  page: number
  pageSize: number
  total: number
  sortRule: string
  unavailableScopes: UnavailableScope[]
}

export interface RoomQuery {
  date: string
  slot: string
  building?: string
  minFree?: number
  sort?: SortOption
  page?: number
  pageSize?: number
}

export const SLOT_OPTIONS: Array<{ value: string; label: string }> = Array.from(
  { length: 12 },
  (_, index) => {
    const slot = `S${index + 1}`
    return { value: slot, label: slot }
  },
)

export const SORT_OPTIONS: Array<{ value: SortOption; label: string }> = [
  { value: 'FREE_DESC', label: '可推荐空座数降序（默认）' },
  { value: 'LOCATION_ASC', label: '教学楼、楼层、房间号升序' },
]

export function todayInCampus(): string {
  return new Intl.DateTimeFormat('en-CA', {
    timeZone: 'Asia/Shanghai',
    year: 'numeric',
    month: '2-digit',
    day: '2-digit',
  }).format(new Date())
}

export function isSortOption(value: unknown): value is SortOption {
  return value === 'FREE_DESC' || value === 'LOCATION_ASC'
}

export function buildRoomQueryParams(query: RoomQuery): URLSearchParams {
  const params = new URLSearchParams()
  params.set('date', query.date)
  params.set('slot', query.slot)
  const building = query.building?.trim()
  if (building) params.set('building', building)
  if (typeof query.minFree === 'number' && Number.isFinite(query.minFree)) {
    params.set('minFree', String(query.minFree))
  }
  if (query.sort) params.set('sort', query.sort)
  if (query.page) params.set('page', String(query.page))
  if (query.pageSize) params.set('pageSize', String(query.pageSize))
  return params
}

/** IF-C-01：按日期、时段、教学楼、最低可推荐空座数查询候选教室并分页。 */
export function searchRooms(query: RoomQuery, signal?: AbortSignal) {
  const params = buildRoomQueryParams(query)
  return apiGet<RoomListData>(`/api/v1/search/rooms?${params.toString()}`, {
    role: 'STUDENT',
    signal,
  })
}