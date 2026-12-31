import {
  emptyModelConfigResolution,
  loadModelConfig,
  type ModelConfigReason,
  type ModelConfigResolution,
} from './config.ts'
import { ModelError } from './errors.ts'
import { PREFERENCE_SYSTEM_PROMPT, REPAIR_SYSTEM_PROMPT } from './prompts.ts'
import { createFetchModelTransport, MODEL_UPSTREAM_TIMEOUT_MS, ModelTransportFailure, type ModelTransport } from './transport.ts'
import {
  extractModelJsonObject,
  MAX_MODEL_CONTENT_CHARS,
  prepareModelInput,
  validatePreferenceSuggestion,
  validateRepairUnderstanding,
  type ValidatedPreferenceSuggestion,
  type ValidatedRepairUnderstanding,
} from './validation.ts'

export interface ModelStatusView {
  configured: boolean
  reason?: ModelConfigReason
}

export interface ModelTestView {
  ok: true
  kind: 'preference'
  durationMs: number
}

export interface ModelServiceOptions {
  resolution: ModelConfigResolution
  transport?: ModelTransport
  upstreamTimeoutMs?: number
  rateWindowMs?: number
  maxRequestsPerWindow?: number
  now?: () => number
}

export interface ModelServiceLike {
  status(): ModelStatusView
  testConnection(studentId: string, signal?: AbortSignal): Promise<ModelTestView>
  parsePreference(studentId: string, text: string, signal?: AbortSignal): Promise<ValidatedPreferenceSuggestion>
  parseRepair(studentId: string, text: string, signal?: AbortSignal): Promise<ValidatedRepairUnderstanding>
}

const TEST_PREFERENCE_SAMPLE = '我想坐教室右边，最好旁边没人'
const DEFAULT_RATE_WINDOW_MS = 60_000
const DEFAULT_MAX_REQUESTS = 60

export class ModelService implements ModelServiceLike {
  private readonly resolution: ModelConfigResolution
  private readonly transport: ModelTransport
  private readonly upstreamTimeoutMs: number
  private readonly rateWindowMs: number
  private readonly maxRequestsPerWindow: number
  private readonly now: () => number
  private readonly requestsByStudent = new Map<string, number[]>()
  private inFlight = false

  constructor(options: ModelServiceOptions) {
    this.resolution = options.resolution
    this.transport = options.transport ?? createFetchModelTransport()
    this.upstreamTimeoutMs = options.upstreamTimeoutMs ?? MODEL_UPSTREAM_TIMEOUT_MS
    this.rateWindowMs = options.rateWindowMs ?? DEFAULT_RATE_WINDOW_MS
    this.maxRequestsPerWindow = options.maxRequestsPerWindow ?? DEFAULT_MAX_REQUESTS
    this.now = options.now ?? (() => Date.now())
  }

  status(): ModelStatusView {
    if (this.resolution.configured && this.resolution.config) return { configured: true }
    return { configured: false, reason: this.resolution.reason ?? 'MISSING' }
  }

  private enter(studentId: string): void {
    if (!this.resolution.configured || !this.resolution.config) throw new ModelError('NOT_CONFIGURED')
    if (this.inFlight) throw new ModelError('BUSY')
    const now = this.now()
    const windowStart = now - this.rateWindowMs
    const recent = (this.requestsByStudent.get(studentId) ?? []).filter((timestamp) => timestamp > windowStart)
    if (recent.length >= this.maxRequestsPerWindow) {
      this.requestsByStudent.set(studentId, recent)
      throw new ModelError('LOCAL_RATE_LIMIT')
    }
    recent.push(now)
    this.requestsByStudent.set(studentId, recent.slice(-this.maxRequestsPerWindow))
    this.inFlight = true
  }

  private leave(): void {
    this.inFlight = false
  }

  private validateProviderContent(text: string): unknown {
    let outer: unknown
    try {
      outer = JSON.parse(text) as unknown
    } catch {
      throw new ModelError('INVALID_RESPONSE')
    }
    if (typeof outer !== 'object' || outer === null || Array.isArray(outer)) throw new ModelError('INVALID_RESPONSE')
    const choices = (outer as Record<string, unknown>).choices
    if (!Array.isArray(choices) || choices.length === 0) throw new ModelError('INVALID_RESPONSE')
    const first = choices[0]
    if (typeof first !== 'object' || first === null || Array.isArray(first)) throw new ModelError('INVALID_RESPONSE')
    // 部分兼容服务省略 finish_reason。明确标成截断、过滤或工具调用的结果一律弃用。
    const choice = first as Record<string, unknown>
    if (choice.finish_reason !== undefined && choice.finish_reason !== 'stop') throw new ModelError('INVALID_RESPONSE')
    const message = choice.message
    if (typeof message !== 'object' || message === null || Array.isArray(message)) throw new ModelError('INVALID_RESPONSE')
    const msg = message as Record<string, unknown>
    if (msg.tool_calls != null || msg.function_call != null || msg.refusal) throw new ModelError('INVALID_RESPONSE')
    const content = msg.content
    if (typeof content !== 'string') throw new ModelError('INVALID_RESPONSE')
    const trimmed = content.trim()
    if (!trimmed || trimmed.length > MAX_MODEL_CONTENT_CHARS) throw new ModelError('INVALID_RESPONSE')
    const parsed = extractModelJsonObject(trimmed)
    if (parsed === null) throw new ModelError('INVALID_RESPONSE')
    return parsed
  }

  private async complete(kind: 'preference' | 'repair', rawText: string, studentId: string, signal?: AbortSignal): Promise<unknown> {
    this.enter(studentId)
    try {
      const config = this.resolution.config!
      const userText = prepareModelInput(rawText)
      if (!userText) throw new ModelError('INPUT_REJECTED')
      let response
      try {
        response = await this.transport.send({
          kind,
          endpoint: config.endpoint,
          model: config.model,
          apiKey: config.apiKey,
          systemPrompt: kind === 'preference' ? PREFERENCE_SYSTEM_PROMPT : REPAIR_SYSTEM_PROMPT,
          userText,
          timeoutMs: this.upstreamTimeoutMs,
          signal,
        })
      } catch (error) {
        if (error instanceof ModelTransportFailure) {
          if (error.kind === 'TIMEOUT' || error.kind === 'ABORT') throw new ModelError('TIMEOUT')
          if (error.kind === 'SIZE') throw new ModelError('INVALID_RESPONSE')
          throw new ModelError('NETWORK')
        }
        throw new ModelError('NETWORK')
      }
      const status = response.status
      if (status === 401 || status === 403) throw new ModelError('AUTH')
      if (status === 429) throw new ModelError('RATE_LIMIT')
      if (status >= 300 && status < 400) throw new ModelError('REDIRECT')
      if (status === 400 || status === 404 || status === 405 || status === 422) throw new ModelError('ENDPOINT')
      if (status < 200 || status >= 300) throw new ModelError('UPSTREAM')
      const contentObject = this.validateProviderContent(response.text)
      if (kind === 'preference') {
        const validated = validatePreferenceSuggestion(contentObject)
        if (!validated) throw new ModelError('INVALID_SCHEMA')
        return validated
      }
      const validated = validateRepairUnderstanding(contentObject)
      if (!validated) throw new ModelError('INVALID_SCHEMA')
      return validated
    } finally {
      this.leave()
    }
  }

  async parsePreference(studentId: string, text: string, signal?: AbortSignal): Promise<ValidatedPreferenceSuggestion> {
    return await this.complete('preference', text, studentId, signal) as ValidatedPreferenceSuggestion
  }

  async parseRepair(studentId: string, text: string, signal?: AbortSignal): Promise<ValidatedRepairUnderstanding> {
    return await this.complete('repair', text, studentId, signal) as ValidatedRepairUnderstanding
  }

  async testConnection(studentId: string, signal?: AbortSignal): Promise<ModelTestView> {
    const startedAt = this.now()
    await this.parsePreference(studentId, TEST_PREFERENCE_SAMPLE, signal)
    return { ok: true, kind: 'preference', durationMs: Math.max(0, this.now() - startedAt) }
  }
}

export function createModelServiceFromConfigPath(configPath: string, options: Omit<ModelServiceOptions, 'resolution'> = {}): ModelService {
  return new ModelService({ ...options, resolution: loadModelConfig(configPath) })
}

export function createOfflineModelService(): ModelService {
  return new ModelService({ resolution: emptyModelConfigResolution('MISSING') })
}
