const PROBLEM_TYPES = ['DAMAGED', 'FACILITY', 'STATE_MISMATCH'] as const
type ProblemType = (typeof PROBLEM_TYPES)[number]
const INTENTS = ['EMPTY', 'CREATE_DRAFT', 'CLARIFY', 'PREFERENCE_ONLY', 'NO_REPAIR'] as const
type RepairIntent = (typeof INTENTS)[number]
const REGIONS = [
  'ANY', 'LEFT', 'CENTER', 'RIGHT', 'FRONT', 'MIDDLE', 'BACK',
  'FRONT_LEFT', 'FRONT_CENTER', 'FRONT_RIGHT',
  'MIDDLE_LEFT', 'MIDDLE_CENTER', 'MIDDLE_RIGHT',
  'BACK_LEFT', 'BACK_CENTER', 'BACK_RIGHT',
] as const
type Region = (typeof REGIONS)[number]

export const MAX_MODEL_INPUT_CHARS = 500
export const MAX_MODEL_DESCRIPTION_CHARS = 500
export const MAX_MODEL_CLARIFICATION_CHARS = 200
export const MAX_MODEL_CONTENT_CHARS = 20_000

export interface ValidatedPreferenceSuggestion {
  groupSize?: number
  seatedCount?: number
  gap?: number
  reseatCount?: number
  power?: {
    mode?: 'off' | 'soft' | 'hard'
    side?: 'ANY' | 'LEFT' | 'RIGHT'
    count?: number
    assignment?: 'ME' | 'SPECIFIED' | 'ALL'
  }
  patch: {
    region?: Region
    regionLevel?: 'hard' | 'soft'
    neighborBothEmpty?: boolean
    neighborLevel?: 'hard' | 'soft'
    goalPriority?: 'keep' | 'connect'
    allowSplit?: boolean
  }
  clarification: string | null
}

export interface ValidatedRepairUnderstanding {
  intent: RepairIntent
  type: ProblemType | null
  description: string
  keepPeers: boolean
  clarification: string | null
  suggestedTypes: ProblemType[]
}

const PHONE_PATTERN = /(?<!\d)1[3-9]\d{9}(?!\d)/g
const ID_CARD_PATTERN = /(?<![0-9A-Za-z])\d{17}[\dXx](?![0-9A-Za-z])/g
const STUDENT_NO_PATTERN = /((?:学号|工号|证件号|身份证号)\s*[:：]?\s*)[A-Za-z0-9-]{4,}/g
const CONTACT_PATTERN = /((?:手机号|电话|联系方式|姓名)\s*[:：]?\s*)[^\s，,。；;]{2,}/g
const LONG_DIGITS_PATTERN = /(?<!\d)\d{8,}(?!\d)/g

/** 与 src/repair/sanitize.ts 保持同一规则，供服务端在出站前再次脱敏。 */
export function sanitizeForModel(raw: string): string {
  if (typeof raw !== 'string') return ''
  return raw
    .replace(ID_CARD_PATTERN, '[已隐藏证件号]')
    .replace(PHONE_PATTERN, '[已隐藏联系方式]')
    .replace(STUDENT_NO_PATTERN, '$1[已隐藏]')
    .replace(CONTACT_PATTERN, '$1[已隐藏]')
    .replace(LONG_DIGITS_PATTERN, '[已隐藏编号]')
    .replace(/[ \t]+/g, ' ')
    .trim()
}

const SECRET_PATTERNS: ReadonlyArray<RegExp> = [
  /\bsk-[A-Za-z0-9_-]{8,}/i,
  /\bBearer\s+[A-Za-z0-9._~+/-]{8,}/i,
  /\bv1\.sim\.[A-Za-z0-9_-]+/i,
  /\bpg_[A-Za-z0-9]{8,}/,
  /\bk_[A-Za-z0-9]{10,}/,
  /(?:^|[?&\s])(?:ctx|api[_-]?key|access[_-]?token)\s*[:=]\s*[A-Za-z0-9._~+/-]{6,}/i,
  /\bP-[A-Z0-9]+-V\d+-\d+\b/,
]

export function containsSuspectedSecret(raw: string): boolean {
  return SECRET_PATTERNS.some((pattern) => pattern.test(raw))
}

export function limitModelText(raw: string, maxChars: number): string {
  const chars = [...raw]
  return chars.length <= maxChars ? raw : chars.slice(0, maxChars).join('')
}

function charLength(raw: string): number {
  return [...raw].length
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value)
}

function cleanString(value: unknown, maxChars: number, allowEmpty: boolean): string | null | undefined {
  if (value === null || value === undefined) return null
  if (typeof value !== 'string') return undefined
  const trimmed = value.replace(/[\u0000-\u0008\u000B\u000C\u000E-\u001F]/g, '').trim()
  if (!trimmed) return allowEmpty ? null : undefined
  return limitModelText(trimmed, maxChars)
}

/** 从模型 content 提取单个 JSON 对象；允许一个完整代码围栏，拒绝夹带解释、多个对象或非对象。 */
export function extractModelJsonObject(content: string): unknown | null {
  if (typeof content !== 'string') return null
  let text = content.replace(/^\uFEFF/, '').trim()
  if (!text || text.length > MAX_MODEL_CONTENT_CHARS) return null
  if (text.startsWith('```')) {
    const match = /^```(?:json|JSON)?\s*\n?([\s\S]*?)\n?```$/.exec(text)
    if (!match) return null
    text = (match[1] ?? '').trim()
    if (!text || text.includes('```')) return null
  }
  if (!text.startsWith('{') || !text.endsWith('}')) return null
  try {
    const parsed = JSON.parse(text) as unknown
    return isRecord(parsed) ? parsed : null
  } catch {
    return null
  }
}

export function validatePreferenceSuggestion(raw: unknown): ValidatedPreferenceSuggestion | null {
  if (!isRecord(raw)) return null
  const allowed = new Set(['groupSize', 'seatedCount', 'gap', 'reseatCount', 'patch', 'power', 'clarification'])
  if (Object.keys(raw).some((key) => !allowed.has(key))) return null

  let power: ValidatedPreferenceSuggestion['power']
  if (raw.power !== undefined) {
    if (!isRecord(raw.power)) return null
    const allowedPower = new Set(['mode', 'side', 'count', 'assignment'])
    if (Object.keys(raw.power).some((key) => !allowedPower.has(key))) return null
    const p: NonNullable<ValidatedPreferenceSuggestion['power']> = {}
    if (raw.power.mode !== undefined) {
      if (raw.power.mode !== 'off' && raw.power.mode !== 'soft' && raw.power.mode !== 'hard') return null
      p.mode = raw.power.mode
    }
    if (raw.power.side !== undefined) {
      if (raw.power.side !== 'ANY' && raw.power.side !== 'LEFT' && raw.power.side !== 'RIGHT') return null
      p.side = raw.power.side
    }
    if (raw.power.count !== undefined) {
      if (typeof raw.power.count !== 'number' || !Number.isInteger(raw.power.count) || raw.power.count < 0 || raw.power.count > 1000) return null
      p.count = raw.power.count
    }
    if (raw.power.assignment !== undefined) {
      if (raw.power.assignment !== 'ME' && raw.power.assignment !== 'SPECIFIED' && raw.power.assignment !== 'ALL') return null
      p.assignment = raw.power.assignment
    }
    if (p.mode === 'off' && p.count !== undefined && p.count > 0) return null
    if (p.assignment === 'ALL' && p.count !== undefined && p.count > 0) return null
    power = p
  }

  let groupSize: number | undefined
  if (raw.groupSize !== undefined) {
    if (typeof raw.groupSize !== 'number' || !Number.isInteger(raw.groupSize) || raw.groupSize < 1 || raw.groupSize > 1000) return null
    groupSize = raw.groupSize
  }
  let seatedCount: number | undefined
  if (raw.seatedCount !== undefined) {
    if (typeof raw.seatedCount !== 'number' || !Number.isInteger(raw.seatedCount) || raw.seatedCount < 0 || raw.seatedCount > 1000) return null
    seatedCount = raw.seatedCount
  }
  let gap: number | undefined
  if (raw.gap !== undefined) {
    if (typeof raw.gap !== 'number' || !Number.isInteger(raw.gap) || raw.gap < 0 || raw.gap > 1000) return null
    gap = raw.gap
  }
  let reseatCount: number | undefined
  if (raw.reseatCount !== undefined) {
    if (typeof raw.reseatCount !== 'number' || !Number.isInteger(raw.reseatCount) || raw.reseatCount < 1 || raw.reseatCount > 1000) return null
    reseatCount = raw.reseatCount
  }
  if (reseatCount !== undefined && gap !== undefined && reseatCount !== gap) return null
  if (groupSize !== undefined) {
    if (seatedCount !== undefined && seatedCount > groupSize) return null
    if (gap !== undefined && gap > groupSize) return null
    if (reseatCount !== undefined && reseatCount > groupSize) return null
    if (seatedCount !== undefined && gap !== undefined && groupSize - seatedCount !== gap) return null
    if (seatedCount !== undefined && reseatCount !== undefined && groupSize - seatedCount !== reseatCount) return null
  }

  const patch: ValidatedPreferenceSuggestion['patch'] = {}
  if (raw.patch !== undefined) {
    if (!isRecord(raw.patch)) return null
    const allowedPatch = new Set(['region', 'regionLevel', 'neighborBothEmpty', 'neighborLevel', 'goalPriority', 'allowSplit'])
    if (Object.keys(raw.patch).some((key) => !allowedPatch.has(key))) return null
    if (raw.patch.region !== undefined) {
      if (typeof raw.patch.region !== 'string' || !(REGIONS as readonly string[]).includes(raw.patch.region)) return null
      patch.region = raw.patch.region as Region
    }
    if (raw.patch.regionLevel !== undefined) {
      if (raw.patch.regionLevel !== 'hard' && raw.patch.regionLevel !== 'soft') return null
      patch.regionLevel = raw.patch.regionLevel
    }
    if (raw.patch.neighborBothEmpty !== undefined) {
      if (typeof raw.patch.neighborBothEmpty !== 'boolean') return null
      patch.neighborBothEmpty = raw.patch.neighborBothEmpty
    }
    if (raw.patch.neighborLevel !== undefined) {
      if (raw.patch.neighborLevel !== 'hard' && raw.patch.neighborLevel !== 'soft') return null
      patch.neighborLevel = raw.patch.neighborLevel
    }
    if (raw.patch.goalPriority !== undefined) {
      if (raw.patch.goalPriority !== 'keep' && raw.patch.goalPriority !== 'connect') return null
      patch.goalPriority = raw.patch.goalPriority
    }
    if (raw.patch.allowSplit !== undefined) {
      if (typeof raw.patch.allowSplit !== 'boolean') return null
      patch.allowSplit = raw.patch.allowSplit
    }
  }

  const clarification = cleanString(raw.clarification, MAX_MODEL_CLARIFICATION_CHARS, true)
  if (clarification === undefined) return null
  const hasActionable = groupSize !== undefined || seatedCount !== undefined ||
    gap !== undefined || reseatCount !== undefined ||
    (power !== undefined && Object.keys(power).length > 0) ||
    (raw.patch !== undefined && Object.keys(raw.patch).length > 0)
  if (!hasActionable && !clarification) return null
  return {
    ...(groupSize !== undefined ? { groupSize } : {}),
    ...(seatedCount !== undefined ? { seatedCount } : {}),
    ...(gap !== undefined ? { gap } : {}),
    ...(reseatCount !== undefined ? { reseatCount } : {}),
    ...(power !== undefined ? { power } : {}),
    patch,
    clarification: clarification ?? null,
  }
}

export function validateRepairUnderstanding(raw: unknown): ValidatedRepairUnderstanding | null {
  if (!isRecord(raw)) return null
  const allowed = new Set(['intent', 'type', 'description', 'keepPeers', 'clarification', 'suggestedTypes'])
  if (Object.keys(raw).some((key) => !allowed.has(key))) return null
  const { intent, type, description, keepPeers, clarification } = raw
  if (typeof intent !== 'string' || !(INTENTS as readonly string[]).includes(intent)) return null
  if (type !== null && (typeof type !== 'string' || !(PROBLEM_TYPES as readonly string[]).includes(type))) return null
  if (typeof description !== 'string') return null
  if (typeof keepPeers !== 'boolean') return null
  if (clarification !== null && clarification !== undefined && typeof clarification !== 'string') return null
  let suggestedTypes: ProblemType[] = []
  if (raw.suggestedTypes !== undefined) {
    if (!Array.isArray(raw.suggestedTypes) || !raw.suggestedTypes.every((item) => typeof item === 'string' && (PROBLEM_TYPES as readonly string[]).includes(item))) {
      return null
    }
    suggestedTypes = [...new Set(raw.suggestedTypes as ProblemType[])]
  }
  const cleanDescription = limitModelText(
    sanitizeForModel(description),
    MAX_MODEL_DESCRIPTION_CHARS,
  )
  const cleanClarification = cleanString(clarification, MAX_MODEL_CLARIFICATION_CHARS, true)
  if (cleanClarification === undefined) return null
  const intentTyped = intent as RepairIntent
  const typeTyped = type as ProblemType | null
  if (intentTyped === 'CREATE_DRAFT') {
    if (!typeTyped || cleanDescription.length === 0 || cleanClarification) return null
    return {
      intent: intentTyped,
      type: typeTyped,
      description: cleanDescription,
      keepPeers,
      clarification: null,
      suggestedTypes: suggestedTypes.length > 0 ? suggestedTypes : [typeTyped],
    }
  }
  if (typeTyped !== null) return null
  if (intentTyped === 'CLARIFY' && !cleanClarification) return null
  return {
    intent: intentTyped,
    type: null,
    description: '',
    keepPeers,
    clarification: cleanClarification ?? null,
    suggestedTypes,
  }
}

export function isPreferenceTextAcceptable(text: string): boolean {
  if (typeof text !== 'string') return false
  const trimmed = text.trim()
  if (!trimmed) return false
  if (charLength(trimmed) > MAX_MODEL_INPUT_CHARS) return false
  return !containsSuspectedSecret(trimmed)
}

export function prepareModelInput(raw: string): string | null {
  if (!isPreferenceTextAcceptable(raw)) return null
  const sanitized = sanitizeForModel(raw)
  if (!sanitized || charLength(sanitized) > MAX_MODEL_INPUT_CHARS) return null
  return sanitized
}
