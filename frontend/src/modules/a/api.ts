import { apiGet, apiRequest } from '@/api/client'

export interface BuildingItem {
  buildingId: string
  buildingName: string
  buildingType: 'TEACHING' | 'DORM' | 'CANTEEN' | string
}

export interface BuildingListResult {
  items: BuildingItem[]
}

export interface RoomEligibilityItem {
  roomId: string
  buildingId: string
  buildingName: string
  floor: number
  roomNo: string
  venueCategory: string
  eligibility: 'AVAILABLE' | 'UNAVAILABLE' | string
  reason: string | null
  temporarilyClosed: boolean
  noticeVersion: string | null
  ruleVersion: string
  validFrom: string | null
  validTo: string | null
}

export interface UnavailableScopeItem {
  campus: string
  buildingId: string
  venueCategory: string
  date: string
  periodPair: string
  reason: string
}

export interface RoomEligibilityListResult {
  items: RoomEligibilityItem[]
  unavailableScopes: UnavailableScopeItem[]
  snapshotVersion: string
  page: number
  pageSize: number
  total: number
}

export interface RoomEligibilityDetail {
  roomId: string
  date: string
  slot: string
  periodPair: string
  eligibility: 'AVAILABLE' | 'UNAVAILABLE' | string
  reason: string | null
  noticeVersion: string | null
  ruleVersion: string
  validFrom: string | null
  validTo: string | null
}

export interface SeatPositionItem {
  posId: string
  row: number
  col: number
  x: number | string
  y: number | string
  prevPosId: string | null
}

export interface RoomLayoutDetail {
  roomId: string
  layoutVersion: number
  capacity: number
  gridRows: number
  gridCols: number
  seats: SeatPositionItem[]
  publishedAt: string | null
}

export interface LayoutHistoryItem {
  layoutVersion: number
  capacity: number
  status: 'PUBLISHED' | 'ARCHIVED' | string
  changeSummary: string | null
  publishedAt: string | null
}

export interface RoomLayoutHistoryResult {
  roomId: string
  items: LayoutHistoryItem[]
}

export interface PatchRoomStatusRequest {
  version: number
  enabled?: boolean
  temporarilyClosed?: boolean
  closeReason?: string
}

export interface PatchRoomStatusResult {
  roomId: string
  enabled: boolean
  temporarilyClosed: boolean
  version: number
  effectiveAt: string
}

export const SLOT_OPTIONS: Array<{ value: string; label: string }> = [
  { value: 'S1', label: 'S1（第 1-2 节）' },
  { value: 'S2', label: 'S2（第 1-2 节）' },
  { value: 'S3', label: 'S3（第 3-4 节）' },
  { value: 'S4', label: 'S4（第 3-4 节）' },
  { value: 'S5', label: 'S5（第 5-6 节）' },
  { value: 'S6', label: 'S6（第 5-6 节）' },
  { value: 'S7', label: 'S7（第 7-8 节）' },
  { value: 'S8', label: 'S8（第 7-8 节）' },
  { value: 'S9', label: 'S9（第 9-10 节）' },
  { value: 'S10', label: 'S10（第 9-10 节）' },
  { value: 'S11', label: 'S11（第 11-12 节）' },
  { value: 'S12', label: 'S12（第 11-12 节）' },
]

/** 返回校园当地时区（Asia/Shanghai）的当日 YYYY-MM-DD 日期字符串。 */
export function todayInCampus(): string {
  return new Intl.DateTimeFormat('en-CA', {
    timeZone: 'Asia/Shanghai',
    year: 'numeric',
    month: '2-digit',
    day: '2-digit',
  }).format(new Date())
}

/** IF-A-12：获取楼栋名称与类型清单。 */
export function listBuildings(includeDisabled = true, signal?: AbortSignal) {
  const query = new URLSearchParams({ includeDisabled: String(includeDisabled) })
  return apiGet<BuildingListResult>(`/api/v1/resource/buildings?${query.toString()}`, {
    role: 'RESOURCE_ADMIN',
    signal,
  })
}

/** IF-A-01：按日期、节次与可选楼栋分页查询开放资格清单。 */
export function listRooms(
  params: {
    date: string
    slot: string
    building?: string
    page: number
    pageSize: number
  },
  signal?: AbortSignal,
) {
  const query = new URLSearchParams({
    date: params.date,
    slot: params.slot,
    page: String(params.page),
    pageSize: String(params.pageSize),
  })
  if (params.building) query.set('building', params.building)
  return apiGet<RoomEligibilityListResult>(`/api/v1/resource/rooms?${query.toString()}`, {
    role: 'RESOURCE_ADMIN',
    signal,
  })
}

/** IF-A-02：校验单间教室指定日期与节次的自习资格。 */
export function getRoomEligibility(
  roomId: string,
  date: string,
  slot: string,
  signal?: AbortSignal,
) {
  const query = new URLSearchParams({ date, slot })
  return apiGet<RoomEligibilityDetail>(
    `/api/v1/resource/rooms/${encodeURIComponent(roomId)}/eligibility?${query.toString()}`,
    { role: 'RESOURCE_ADMIN', signal },
  )
}

/** IF-A-03：获取指定或最新已发布版本的无编号座位布局（仅管理端可见 posId）。 */
export function getRoomLayout(
  roomId: string,
  version?: number,
  signal?: AbortSignal,
) {
  const suffix = version !== undefined ? `?version=${encodeURIComponent(String(version))}` : ''
  return apiGet<RoomLayoutDetail>(
    `/api/v1/resource/rooms/${encodeURIComponent(roomId)}/layout${suffix}`,
    { role: 'RESOURCE_ADMIN', signal },
  )
}

/** A-API-15：查询教室座位布局版本历史。 */
export function listRoomLayouts(roomId: string, signal?: AbortSignal) {
  return apiGet<RoomLayoutHistoryResult>(
    `/api/v1/resource/rooms/${encodeURIComponent(roomId)}/layouts`,
    { role: 'RESOURCE_ADMIN', signal },
  )
}

/** IF-A-09：提交教室启停或临时关闭/恢复变更（携带乐观锁 version 与幂等键）。 */
export function patchRoomStatus(
  roomId: string,
  body: PatchRoomStatusRequest,
  signal?: AbortSignal,
) {
  const payload: PatchRoomStatusRequest = { version: body.version }
  if (typeof body.enabled === 'boolean') payload.enabled = body.enabled
  if (typeof body.temporarilyClosed === 'boolean') {
    payload.temporarilyClosed = body.temporarilyClosed
  }
  const trimmedReason = body.closeReason?.trim()
  if (trimmedReason) payload.closeReason = trimmedReason
  return apiRequest<PatchRoomStatusResult>(
    `/api/v1/resource/rooms/${encodeURIComponent(roomId)}`,
    {
      method: 'PATCH',
      body: payload,
      role: 'RESOURCE_ADMIN',
      idempotencyKey: `patch-room-${roomId}-v${body.version}-${Date.now()}`,
      signal,
    },
  )
}
