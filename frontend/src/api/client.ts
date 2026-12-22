import { readDemoRole, type DemoRole } from '@/stores/session'

export interface ApiEnvelope<T> {
  code: number
  message: string
  traceId: string
  data: T
}

export class ApiError extends Error {
  readonly code: number
  readonly traceId: string
  readonly status: number

  constructor(message: string, code: number, traceId: string, status = 0) {
    super(message)
    this.name = 'ApiError'
    this.code = code
    this.traceId = traceId
    this.status = status
  }
}

export function createTraceId(): string {
  if (typeof crypto !== 'undefined' && typeof crypto.randomUUID === 'function') {
    return crypto.randomUUID()
  }
  const random = () => Math.floor(Math.random() * 0xffff_ffff).toString(16).padStart(8, '0')
  return `${random()}-${random().slice(0, 4)}-4${random().slice(1, 4)}-a${random().slice(1, 4)}-${random()}${random().slice(0, 4)}`
}

export function createIdempotencyKey(prefix = 'web'): string {
  return `${prefix}-${createTraceId()}`.slice(0, 128)
}

export function parseEnvelope<T>(
  raw: string,
  status: number,
  headerTraceId?: string,
): ApiEnvelope<T> {
  let parsed: unknown
  try {
    parsed = JSON.parse(raw)
  } catch {
    throw new ApiError('响应格式错误', status, headerTraceId ?? createTraceId(), status)
  }
  if (
    typeof parsed !== 'object' ||
    parsed === null ||
    typeof (parsed as Record<string, unknown>).code !== 'number' ||
    typeof (parsed as Record<string, unknown>).message !== 'string'
  ) {
    throw new ApiError('响应格式错误', status, headerTraceId ?? createTraceId(), status)
  }
  const envelope = parsed as ApiEnvelope<T>
  if (!Number.isInteger(envelope.code) || envelope.code !== 0) {
    throw new ApiError(
      envelope.message || `请求失败（${envelope.code}）`,
      envelope.code,
      envelope.traceId || headerTraceId || createTraceId(),
      status,
    )
  }
  return {
    ...envelope,
    traceId: envelope.traceId || headerTraceId || '',
  }
}

export interface ApiRequestOptions {
  method?: string
  body?: unknown
  headers?: Record<string, string>
  role?: DemoRole
  traceId?: string
  idempotencyKey?: string
  signal?: AbortSignal
}

export interface ApiResult<T> {
  data: T
  envelope: ApiEnvelope<T>
  headers: Headers
}

export async function apiRequest<T>(
  path: string,
  options: ApiRequestOptions = {},
): Promise<ApiResult<T>> {
  const method = (options.method ?? 'GET').toUpperCase()
  const traceId = options.traceId ?? createTraceId()
  const headers = new Headers(options.headers)
  headers.set('Accept', 'application/json')
  headers.set('X-Trace-Id', traceId)
  headers.set('X-Demo-Role', options.role ?? readDemoRole())
  if (method !== 'GET' && !headers.has('Idempotency-Key')) {
    headers.set('Idempotency-Key', options.idempotencyKey ?? createIdempotencyKey())
  }
  let body: string | undefined
  if (options.body !== undefined) {
    headers.set('Content-Type', 'application/json')
    body = JSON.stringify(options.body)
  }

  let response: Response
  try {
    response = await fetch(path, {
      method,
      headers,
      body,
      signal: options.signal,
    })
  } catch (cause) {
    if (cause instanceof DOMException && cause.name === 'AbortError') throw cause
    throw new ApiError('无法连接服务，请确认测试环境已启动', 0, traceId, 0)
  }

  const raw = await response.text()
  if (!raw) {
    throw new ApiError(`服务返回空响应（HTTP ${response.status}）`, response.status, traceId, response.status)
  }
  const envelope = parseEnvelope<T>(
    raw,
    response.status,
    response.headers.get('x-trace-id') ?? undefined,
  )
  if (!response.ok) {
    throw new ApiError(envelope.message || `HTTP ${response.status}`, envelope.code, envelope.traceId, response.status)
  }
  return { data: envelope.data, envelope, headers: response.headers }
}

export function apiGet<T>(path: string, options: Omit<ApiRequestOptions, 'method'> = {}) {
  return apiRequest<T>(path, { ...options, method: 'GET' })
}

export function apiPost<T>(
  path: string,
  body?: unknown,
  options: Omit<ApiRequestOptions, 'method' | 'body'> = {},
) {
  return apiRequest<T>(path, { ...options, method: 'POST', body })
}
