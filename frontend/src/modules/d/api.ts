import { ApiError, apiGet, apiPost, createTraceId, parseEnvelope } from '@/api/client'
import { readDemoRole, type DemoRole } from '@/stores/session'
import type { DisplayState, InvalidType, SeatPoint } from './rules'

export interface RoomInfo {
  building: string | null
  floor: number | null
  roomNo: string | null
}

export interface InvalidInfo {
  type: InvalidType
  since: string
}

export interface SeatDetailData {
  room: RoomInfo
  layoutVersion: number
  noticeSlot: string
  source: 'SIMULATED' | 'LIVE' | null
  latestCaptureTime: string | null
  invalid: InvalidInfo | null
  highlightFlag: boolean
  seats: SeatPoint[]
}

export interface ReplayData {
  roomId: string
  at: string
  layoutVersion: number
  source: 'REPLAY'
  replayBanner: string
  seats: SeatPoint[]
}

export interface FeedbackContextData {
  ctx: string
  expiresAt: string
}

export function fetchSeatDetail(
  roomId: string,
  params: { date: string; slot: string; signal?: AbortSignal },
) {
  const query = new URLSearchParams({ date: params.date, slot: params.slot })
  return apiGet<SeatDetailData>(
    `/api/v1/seatmap/rooms/${encodeURIComponent(roomId)}?${query.toString()}`,
    { role: 'STUDENT', signal: params.signal },
  )
}

export function fetchReplay(
  roomId: string,
  at: string,
  options: { role?: DemoRole; signal?: AbortSignal } = {},
) {
  const query = new URLSearchParams({ at })
  return apiGet<ReplayData>(
    `/api/v1/seatmap/rooms/${encodeURIComponent(roomId)}/replay?${query.toString()}`,
    { role: options.role ?? readDemoRole(), signal: options.signal },
  )
}

export function issueFeedbackContext(
  roomId: string,
  seatKey: string,
  layoutVersion: number,
  pageId: string,
  idempotencyKey?: string,
) {
  return apiPost<FeedbackContextData>(
    `/api/v1/seatmap/rooms/${encodeURIComponent(roomId)}/feedback-contexts`,
    { seatKey, layoutVersion },
    {
      role: 'STUDENT',
      headers: { 'X-Page-Id': pageId },
      idempotencyKey,
    },
  )
}

export interface StateStreamPayload {
  layoutVersion: number
  source: 'SIMULATED' | 'LIVE'
  latestCaptureTime: string
  seats: Array<{ seatKey: string; displayState: DisplayState }>
}

export interface InvalidStreamPayload {
  layoutVersion: number
  invalid: InvalidInfo
  seatKeys: string[]
}

export interface RestrictionStreamPayload {
  layoutVersion: number
  seatKey: string
  restricted?: boolean
}

export interface ClosedStreamPayload {
  code: number
  message: string
}

export interface LayoutStreamPayload {
  layoutVersion: number
}

export type SeatStreamEvent =
  | { event: 'state'; data: StateStreamPayload }
  | { event: 'invalid'; data: InvalidStreamPayload }
  | { event: 'restriction'; data: RestrictionStreamPayload }
  | { event: 'closed'; data: ClosedStreamPayload }
  | { event: 'layout'; data: LayoutStreamPayload }

export interface SseRecord {
  event: string
  data: string
}

export function parseSseBuffer(buffer: string): { records: SseRecord[]; rest: string } {
  const normalized = buffer.replace(/\r\n/g, '\n')
  const chunks = normalized.split('\n\n')
  const rest = chunks.pop() ?? ''
  const records: SseRecord[] = []
  for (const chunk of chunks) {
    let event = ''
    const dataLines: string[] = []
    for (const line of chunk.split('\n')) {
      if (!line || line.startsWith(':')) continue
      if (line.startsWith('event:')) event = line.slice(6).trim()
      else if (line.startsWith('data:')) dataLines.push(line.slice(5).trimStart())
    }
    if (event && dataLines.length > 0) records.push({ event, data: dataLines.join('\n') })
  }
  return { records, rest }
}

function decodeStreamRecord(record: SseRecord): SeatStreamEvent | null {
  let payload: unknown
  try {
    payload = JSON.parse(record.data)
  } catch {
    throw new Error('SSE 消息格式错误')
  }
  switch (record.event) {
    case 'state':
      return { event: 'state', data: payload as StateStreamPayload }
    case 'invalid':
      return { event: 'invalid', data: payload as InvalidStreamPayload }
    case 'restriction':
      return { event: 'restriction', data: payload as RestrictionStreamPayload }
    case 'closed':
      return { event: 'closed', data: payload as ClosedStreamPayload }
    case 'layout':
      return { event: 'layout', data: payload as LayoutStreamPayload }
    default:
      return null
  }
}

export async function streamSeatEvents(
  roomId: string,
  pageId: string,
  onEvent: (event: SeatStreamEvent) => void,
  options: { signal?: AbortSignal; role?: DemoRole; traceId?: string } = {},
): Promise<void> {
  const traceId = options.traceId ?? createTraceId()
  const headers = new Headers()
  headers.set('Accept', 'text/event-stream')
  headers.set('Cache-Control', 'no-cache')
  headers.set('X-Trace-Id', traceId)
  headers.set('X-Page-Id', pageId)
  headers.set('X-Demo-Role', options.role ?? readDemoRole())

  let response: Response
  try {
    response = await fetch(`/api/v1/seatmap/rooms/${encodeURIComponent(roomId)}/stream`, {
      method: 'GET',
      headers,
      signal: options.signal,
    })
  } catch (cause) {
    if (cause instanceof DOMException && cause.name === 'AbortError') throw cause
    throw new ApiError('无法连接实时状态流', 0, traceId, 0)
  }

  if (!response.ok) {
    const raw = await response.text()
    if (raw) {
      const envelope = parseEnvelope<unknown>(
        raw,
        response.status,
        response.headers.get('x-trace-id') ?? undefined,
      )
      throw new ApiError(envelope.message, envelope.code, envelope.traceId, response.status)
    }
    throw new ApiError(`实时状态流失败（HTTP ${response.status}）`, response.status, traceId, response.status)
  }
  if (!response.body) {
    throw new ApiError('实时状态流无响应体', 50301, traceId, response.status)
  }

  const reader = response.body.getReader()
  const decoder = new TextDecoder()
  let buffer = ''
  try {
    for (;;) {
      const { value, done } = await reader.read()
      if (done) {
        buffer += decoder.decode()
        if (buffer.trim()) {
          const flushed = parseSseBuffer(`${buffer}\n\n`)
          for (const record of flushed.records) {
            const decoded = decodeStreamRecord(record)
            if (decoded) onEvent(decoded)
          }
        }
        throw new ApiError('实时状态流已断开', 0, traceId, 0)
      }
      buffer += decoder.decode(value, { stream: true })
      const parsed = parseSseBuffer(buffer)
      buffer = parsed.rest
      for (const record of parsed.records) {
        const decoded = decodeStreamRecord(record)
        if (decoded) onEvent(decoded)
      }
    }
  } finally {
    reader.releaseLock()
  }
}
