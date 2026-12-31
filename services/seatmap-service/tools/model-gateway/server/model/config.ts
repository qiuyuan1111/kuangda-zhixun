import fs from 'node:fs'
import os from 'node:os'
import path from 'node:path'

export type ModelConfigReason = 'MISSING' | 'INCOMPLETE' | 'INVALID' | 'UNREADABLE'

export interface ResolvedModelConfig {
  endpoint: string
  model: string
  apiKey: string
}

export interface ModelConfigResolution {
  configured: boolean
  reason: ModelConfigReason | null
  config: ResolvedModelConfig | null
}

const MAX_CONFIG_BYTES = 16 * 1024
const MAX_URL_LENGTH = 2048
const MAX_MODEL_LENGTH = 128
const MAX_API_KEY_LENGTH = 512

export function defaultModelConfigPath(
  env: NodeJS.ProcessEnv = process.env,
  platform: NodeJS.Platform = process.platform,
): string {
  const override = env.SEAT_MODEL_CONFIG
  if (typeof override === 'string' && override.trim()) return path.resolve(override.trim())
  if (platform === 'win32') {
    const base = env.LOCALAPPDATA?.trim() || path.join(os.homedir(), 'AppData', 'Local')
    return path.join(base, 'SeatMateD', 'model.local.json')
  }
  if (platform === 'darwin') {
    return path.join(os.homedir(), 'Library', 'Application Support', 'SeatMateD', 'model.local.json')
  }
  const base = env.XDG_CONFIG_HOME?.trim() || path.join(os.homedir(), '.config')
  return path.join(base, 'seatmate-d', 'model.local.json')
}

function isLoopbackHostname(hostname: string): boolean {
  const host = hostname.toLowerCase().replace(/^\[|\]$/g, '')
  return host === 'localhost' || host === '::1' || /^127(?:\.\d{1,3}){3}$/.test(host)
}

/** 解析兼容 Chat Completions 地址：保留用户前缀，只追加一次 /chat/completions，不擅自补 /v1。 */
export function resolveChatCompletionsEndpoint(rawBaseUrl: string): string | null {
  const trimmed = rawBaseUrl.trim()
  if (!trimmed || trimmed.length > MAX_URL_LENGTH) return null
  let url: URL
  try {
    url = new URL(trimmed)
  } catch {
    return null
  }
  if (url.username || url.password || url.search || url.hash) return null
  if (url.protocol === 'https:') {
    // 允许任意 HTTPS 远程地址
  } else if (url.protocol === 'http:') {
    if (!isLoopbackHostname(url.hostname)) return null
  } else {
    return null
  }
  if (!url.hostname) return null
  const pathname = url.pathname.replace(/\/+$/, '')
  const endpointPath = pathname.endsWith('/chat/completions') ? pathname : `${pathname}/chat/completions`
  url.pathname = endpointPath || '/chat/completions'
  return url.toString()
}

export function parseModelConfigText(rawText: string): ModelConfigResolution {
  let parsed: unknown
  try {
    parsed = JSON.parse(rawText) as unknown
  } catch {
    return { configured: false, reason: 'INVALID', config: null }
  }
  if (typeof parsed !== 'object' || parsed === null || Array.isArray(parsed)) {
    return { configured: false, reason: 'INVALID', config: null }
  }
  const record = parsed as Record<string, unknown>
  const allowedKeys = ['baseUrl', 'model', 'apiKey']
  if (Object.keys(record).some((key) => !allowedKeys.includes(key))) {
    return { configured: false, reason: 'INVALID', config: null }
  }
  const values: Record<string, string> = {}
  for (const key of allowedKeys) {
    const value = record[key]
    if (value === undefined) return { configured: false, reason: 'INCOMPLETE', config: null }
    if (typeof value !== 'string') return { configured: false, reason: 'INVALID', config: null }
    values[key] = value.trim()
  }
  if (!values.baseUrl || !values.model || !values.apiKey) {
    return { configured: false, reason: 'INCOMPLETE', config: null }
  }
  if (values.model.length > MAX_MODEL_LENGTH || values.apiKey.length > MAX_API_KEY_LENGTH) {
    return { configured: false, reason: 'INVALID', config: null }
  }
  if (/\s/.test(values.apiKey) || /[\r\n]/.test(values.model)) {
    return { configured: false, reason: 'INVALID', config: null }
  }
  const endpoint = resolveChatCompletionsEndpoint(values.baseUrl)
  if (!endpoint) return { configured: false, reason: 'INVALID', config: null }
  return {
    configured: true,
    reason: null,
    config: { endpoint, model: values.model, apiKey: values.apiKey },
  }
}

export function loadModelConfig(configPath: string): ModelConfigResolution {
  let stat: fs.Stats
  try {
    stat = fs.statSync(configPath)
  } catch (error) {
    const code = (error as NodeJS.ErrnoException).code
    return { configured: false, reason: code === 'ENOENT' ? 'MISSING' : 'UNREADABLE', config: null }
  }
  if (!stat.isFile() || stat.size > MAX_CONFIG_BYTES) {
    return { configured: false, reason: 'INVALID', config: null }
  }
  try {
    const text = fs.readFileSync(configPath, 'utf8').replace(/^\uFEFF/, '')
    return parseModelConfigText(text)
  } catch {
    return { configured: false, reason: 'UNREADABLE', config: null }
  }
}

export function emptyModelConfigResolution(reason: ModelConfigReason = 'MISSING'): ModelConfigResolution {
  return { configured: false, reason, config: null }
}
