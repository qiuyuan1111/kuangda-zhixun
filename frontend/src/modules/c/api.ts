import {
  ApiError,
  apiGet,
  createIdempotencyKey,
  createTraceId,
  parseEnvelope,
} from '@/api/client'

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

export interface BuildingItem {
  buildingId: string
  buildingName: string
  buildingType: 'TEACHING' | 'DORM' | 'CANTEEN' | 'OTHER'
  /** IF-A-12 默认仅返回启用楼栋，响应不含 status；仅兼容包含该字段的管理端返回。 */
  status?: 'ENABLED' | 'DISABLED'
}

export interface NearbyTargetBuilding {
  buildingId: string
  buildingName: string
  walkMinutes: number
  rideMinutes: number
  pathSource: 'MATRIX' | 'FALLBACK'
}

export interface NearbyRoomItem {
  roomId: string
  building: string
  floor: number
  roomNo: string
  eligibility: EligibilityState
  freeSeatNow: number | null
  freeSeatLow: number | null
  freeSeatHigh: number | null
  seatProbability: 'HIGH' | 'MEDIUM' | 'LOW' | 'INSUFFICIENT'
  horizon: string
  basis: string
  selectedCount: number
  sortRule: string
}

export interface NearbyData {
  recommendId: string
  targetBuildings: NearbyTargetBuilding[]
  items: NearbyRoomItem[]
  degradeReason: string[]
  tideRuleVersion: string
  floorCostVersion: string
  generatedAt: string
  expiresAt: string
  unavailableScopes: UnavailableScope[]
}

/** IF-C-02 candidates 事件：与 IF-C-01 RoomListData.items 同构的当前时刻候选。 */
export interface AgentCandidatesData {
  items: RoomItem[]
  sortRule: string
  unavailableScopes: UnavailableScope[]
  generatedAt: string
}

/** IF-C-02 fallback.keep：已通过校验、可带入普通筛选表单的条件。 */
export interface AgentFallbackKeep {
  date?: string
  slot?: string
  building?: string
  minFree?: number
  startPlace?: string
  arriveAt?: string
  sameBuildingOnly?: boolean
  walkLimit?: number
}

export type AgentFallbackReason =
  | 'LLM_TIMEOUT'
  | 'LLM_UNAVAILABLE'
  | 'PARSE_FAILED'
  | 'CLARIFY_EXCEEDED'
  | 'NO_VALID_DATA'

export type AgentChatEvent =
  | { event: 'session'; data: { anonymousSessionId: string; traceId: string } }
  | { event: 'delta'; data: { text: string } }
  | { event: 'clarify'; data: { round: number; missingSlots: string[]; question: string } }
  | { event: 'candidates'; data: AgentCandidatesData }
  | { event: 'tide'; data: NearbyData }
  | {
      event: 'fallback'
      data: { reason: AgentFallbackReason; message: string; keep: AgentFallbackKeep }
    }
  | { event: 'rejected'; data: { code: number; message: string } }
  | { event: 'done'; data: { anonymousSessionId: string; traceId: string } }

export interface SseRecord {
  event: string
  data: string
}

/** 纯 SSE 分帧：支持多行 data、CRLF 与保留尚未完整的缓冲区残余。 */
export function parseSseBuffer(buffer: string): { records: SseRecord[]; rest: string } {
  const records: SseRecord[] = []
  let rest = buffer
  for (;;) {
    const boundary = /\r?\n\r?\n/.exec(rest)
    if (!boundary) break
    const frame = rest.slice(0, boundary.index)
    rest = rest.slice(boundary.index + boundary[0].length)
    let event = ''
    const dataLines: string[] = []
    for (const line of frame.replace(/\r\n/g, '\n').split('\n')) {
      if (!line || line.startsWith(':')) continue
      if (line.startsWith('event:')) event = line.slice(6).trim()
      else if (line.startsWith('data:')) dataLines.push(line.slice(5).trimStart())
    }
    if (event && dataLines.length > 0) records.push({ event, data: dataLines.join('\n') })
  }
  return { records, rest }
}

function decodeAgentEvent(record: SseRecord): AgentChatEvent | null {
  let payload: unknown
  try {
    payload = JSON.parse(record.data)
  } catch {
    throw new ApiError('SSE 消息格式错误', 50000, createTraceId(), 0)
  }
  if (typeof payload !== 'object' || payload === null) {
    throw new ApiError('SSE 载荷格式错误', 50000, createTraceId(), 0)
  }
  switch (record.event) {
    case 'session':
    case 'delta':
    case 'clarify':
    case 'candidates':
    case 'tide':
    case 'fallback':
    case 'rejected':
    case 'done':
      return { event: record.event, data: payload } as AgentChatEvent
    default:
      return null
  }
}

function isAbortError(error: unknown): boolean {
  return error instanceof Error && error.name === 'AbortError'
}

/** IF-C-02：独立读取 SSE 流，不复用只支持 JSON 的公共 apiRequest。 */
export async function streamAgentChat(
  message: string,
  anonymousSessionId: string,
  onEvent: (event: AgentChatEvent) => void,
  signal?: AbortSignal,
  studentSessionToken = '',
): Promise<void> {
  const traceId = createTraceId()
  const headers = new Headers({
    Accept: 'text/event-stream, application/json',
    'Cache-Control': 'no-cache',
    'Content-Type': 'application/json',
    'Idempotency-Key': createIdempotencyKey('agent-chat'),
    'X-Trace-Id': traceId,
    'X-Demo-Role': 'STUDENT',
  })
  if (studentSessionToken.trim()) {
    headers.set('X-Student-Session', studentSessionToken.trim())
  }
  const payload: { message: string; anonymousSessionId?: string } = { message }
  if (anonymousSessionId.trim()) payload.anonymousSessionId = anonymousSessionId.trim()
  let response: Response
  try {
    response = await fetch('/api/v1/search/agent/chat', {
      method: 'POST',
      headers,
      body: JSON.stringify(payload),
      signal,
    })
  } catch (cause) {
    if (isAbortError(cause)) throw cause
    throw new ApiError('无法连接智能寻座服务，请确认服务已启动', 0, traceId, 0)
  }
  if (!response.ok) {
    const raw = await response.text()
    if (raw) {
      try {
        const envelope = parseEnvelope<unknown>(raw, response.status, traceId)
        throw new ApiError(envelope.message || `HTTP ${response.status}`, envelope.code, traceId, response.status)
      } catch (cause) {
        if (cause instanceof ApiError) throw cause
      }
    }
    throw new ApiError(`智能寻座请求失败（HTTP ${response.status}）`, response.status, traceId, response.status)
  }
  if (!response.body) throw new ApiError('智能寻座响应缺少数据流', 50301, traceId, response.status)

  const reader = response.body.getReader()
  const decoder = new TextDecoder()
  let buffer = ''
  try {
    const emit = (record: SseRecord): boolean => {
      const decoded = decodeAgentEvent(record)
      if (decoded) onEvent(decoded)
      return decoded?.event === 'done'
    }
    for (;;) {
      const { value, done } = await reader.read()
      if (done) {
        buffer += decoder.decode()
        if (buffer.trim()) {
          const flushed = parseSseBuffer(`${buffer}\n\n`)
          for (const record of flushed.records) {
            if (emit(record)) return
          }
        }
        throw new ApiError('智能寻座连接中断，未收到结束事件', 0, traceId, 0)
      }
      buffer += decoder.decode(value, { stream: true })
      const parsed = parseSseBuffer(buffer)
      buffer = parsed.rest
      for (const record of parsed.records) {
        if (emit(record)) {
          void reader.cancel().catch(() => undefined)
          return
        }
      }
    }
  } catch (cause) {
    if (isAbortError(cause) || cause instanceof ApiError) throw cause
    throw new ApiError('智能寻座连接中断，请稍后重试', 0, traceId, 0)
  } finally {
    reader.releaseLock()
  }
}

export interface AsrTranscriptionData {
  text: string
  durationMs: number
  confidence: number | null
  truncated: boolean
}

/** IF-C-03：multipart 仅包含 audio，Content-Type 由浏览器自动生成边界。 */
export async function transcribeAudio(blob: Blob, signal?: AbortSignal): Promise<AsrTranscriptionData> {
  const traceId = createTraceId()
  const form = new FormData()
  form.append('audio', blob, 'recording.wav')
  let response: Response
  try {
    response = await fetch('/api/v1/search/asr', {
      method: 'POST',
      headers: new Headers({
        Accept: 'application/json',
        'Idempotency-Key': createIdempotencyKey('agent-asr'),
        'X-Trace-Id': traceId,
        'X-Demo-Role': 'STUDENT',
      }),
      body: form,
      signal,
    })
  } catch (cause) {
    if (isAbortError(cause)) throw cause
    throw new ApiError('无法连接语音转写服务', 0, traceId, 0)
  }
  const raw = await response.text()
  if (!raw) throw new ApiError(`语音转写返回空响应（HTTP ${response.status}）`, response.status, traceId, response.status)
  const envelope = parseEnvelope<AsrTranscriptionData>(raw, response.status, traceId)
  if (!response.ok) throw new ApiError(envelope.message, envelope.code, traceId, response.status)
  return envelope.data
}

/** IF-A-12：仅 SERVICE_C / RESOURCE_ADMIN 可读启用楼栋，不传 includeDisabled。 */
export async function listBuildings(signal?: AbortSignal): Promise<BuildingItem[]> {
  const result = await apiGet<{ items: BuildingItem[] }>('/api/v1/resource/buildings', {
    role: 'RESOURCE_ADMIN',
    signal,
  })
  return result.data.items
}
