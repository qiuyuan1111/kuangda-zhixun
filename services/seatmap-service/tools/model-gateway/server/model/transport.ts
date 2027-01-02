export const MODEL_UPSTREAM_TIMEOUT_MS = 2500
export const MODEL_RESPONSE_MAX_BYTES = 512 * 1024

export interface ModelTransportRequest {
  endpoint: string
  model: string
  apiKey: string
  systemPrompt: string
  kind?: 'preference' | 'repair'
  userText: string
  timeoutMs: number
  signal?: AbortSignal
}

export interface ModelTransportResponse {
  status: number
  text: string
}

export interface ModelTransport {
  send(request: ModelTransportRequest): Promise<ModelTransportResponse>
}

export type ModelTransportFailureKind = 'TIMEOUT' | 'NETWORK' | 'SIZE' | 'ABORT'

export class ModelTransportFailure extends Error {
  readonly kind: ModelTransportFailureKind

  constructor(kind: ModelTransportFailureKind, message?: string) {
    super(message ?? kind)
    this.name = 'ModelTransportFailure'
    this.kind = kind
  }
}

function isAbortError(error: unknown): boolean {
  return (error instanceof DOMException || error instanceof Error) && error.name === 'AbortError'
}

// 只在 DeepSeek 官方 Chat Completions 上发送专用参数。兼容服务仍使用最小请求。
export function buildChatPayload(request: ModelTransportRequest) {
  const url = new URL(request.endpoint)
  const deepSeek = url.origin === 'https://api.deepseek.com' &&
    /^\/(?:v1\/)?chat\/completions$/.test(url.pathname)
  return {
    model: request.model,
    messages: [
      { role: 'system', content: request.systemPrompt },
      { role: 'user', content: request.userText },
    ],
    stream: false,
    ...(deepSeek ? {
      thinking: { type: 'disabled' },
      response_format: { type: 'json_object' },
      temperature: 0,
      max_tokens: request.kind === 'repair' ? 640 : 384,
    } : {}),
  }
}

/** 默认出站客户端：只发固定字段、不跟随重定向、限制响应体大小与单次预算。 */
export function createFetchModelTransport(): ModelTransport {
  return {
    async send(request: ModelTransportRequest): Promise<ModelTransportResponse> {
      const controller = new AbortController()
      let timedOut = false
      const timer = setTimeout(() => {
        timedOut = true
        controller.abort()
      }, request.timeoutMs)
      const onOuterAbort = () => controller.abort()
      if (request.signal) {
        if (request.signal.aborted) controller.abort()
        else request.signal.addEventListener('abort', onOuterAbort, { once: true })
      }
      try {
        let response: Response
        try {
          response = await fetch(request.endpoint, {
            method: 'POST',
            redirect: 'manual',
            headers: {
              'Authorization': `Bearer ${request.apiKey}`,
              'Content-Type': 'application/json',
              'Accept': 'application/json',
            },
            body: JSON.stringify(buildChatPayload(request)),
            signal: controller.signal,
          })
        } catch (error) {
          if (timedOut) throw new ModelTransportFailure('TIMEOUT')
          if (isAbortError(error)) {
            if (request.signal?.aborted) throw new ModelTransportFailure('ABORT')
            throw new ModelTransportFailure('TIMEOUT')
          }
          throw new ModelTransportFailure('NETWORK')
        }
        if (response.status < 200 || response.status >= 300) {
          // 不读取、不保留上游错误页，避免原始响应进入日志或界面。
          await response.body?.cancel().catch(() => {})
          return { status: response.status, text: '' }
        }
        const lengthHeader = response.headers.get('content-length')
        if (lengthHeader && Number(lengthHeader) > MODEL_RESPONSE_MAX_BYTES) {
          await response.body?.cancel().catch(() => {})
          throw new ModelTransportFailure('SIZE')
        }
        if (!response.body) throw new ModelTransportFailure('SIZE')
        const reader = response.body.getReader()
        const decoder = new TextDecoder()
        let total = 0
        let text = ''
        try {
          for (;;) {
            const { value, done } = await reader.read()
            if (done) break
            total += value.byteLength
            if (total > MODEL_RESPONSE_MAX_BYTES) {
              await reader.cancel().catch(() => {})
              throw new ModelTransportFailure('SIZE')
            }
            text += decoder.decode(value, { stream: true })
          }
          text += decoder.decode()
        } catch (error) {
          if (error instanceof ModelTransportFailure) throw error
          if (timedOut) throw new ModelTransportFailure('TIMEOUT')
          throw new ModelTransportFailure('NETWORK')
        }
        return { status: response.status, text }
      } finally {
        clearTimeout(timer)
        request.signal?.removeEventListener('abort', onOuterAbort)
      }
    },
  }
}
