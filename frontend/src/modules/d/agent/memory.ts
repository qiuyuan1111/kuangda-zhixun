import {
  PLAN_KIND_LABELS,
  RELAXED_KINDS,
  isZoneId,
  type PreferenceMemory,
  type RelaxedKind,
  type StrategyFeedback,
  type StrategyFeedbackMap,
} from './types'

export const MEMORY_STORAGE_KEY = 'seatmate.agent.memory.v1'
const MAX_FEEDBACK_COUNT = 99

export interface MemoryStorage {
  getItem(key: string): string | null
  setItem(key: string, value: string): void
  removeItem(key: string): void
}

function freshFeedback(): StrategyFeedbackMap {
  return {
    GAP: { accepted: 0, rejected: 0 },
    SPLIT: { accepted: 0, rejected: 0 },
  }
}

export function defaultMemory(): PreferenceMemory {
  return {
    version: 1,
    preferredZone: 'FRONT_CENTER',
    allowGap: true,
    allowSplit: true,
    remember: true,
    feedback: freshFeedback(),
    updatedAt: null,
  }
}

export const DEFAULT_MEMORY: Readonly<PreferenceMemory> = defaultMemory()

export function cloneMemory(memory: PreferenceMemory): PreferenceMemory {
  return {
    version: 1,
    preferredZone: memory.preferredZone,
    allowGap: memory.allowGap,
    allowSplit: memory.allowSplit,
    remember: memory.remember,
    feedback: {
      GAP: { ...memory.feedback.GAP },
      SPLIT: { ...memory.feedback.SPLIT },
    },
    updatedAt: memory.updatedAt,
  }
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value)
}

function readCount(value: unknown): number {
  return typeof value === 'number' &&
    Number.isInteger(value) &&
    value >= 0 &&
    value <= MAX_FEEDBACK_COUNT
    ? value
    : 0
}

function readFeedback(value: unknown): StrategyFeedbackMap {
  if (!isRecord(value)) return freshFeedback()
  const readOne = (raw: unknown): StrategyFeedback => {
    if (!isRecord(raw)) return { accepted: 0, rejected: 0 }
    return { accepted: readCount(raw.accepted), rejected: readCount(raw.rejected) }
  }
  return { GAP: readOne(value.GAP), SPLIT: readOne(value.SPLIT) }
}

export function sanitizeMemory(value: unknown): PreferenceMemory | null {
  if (!isRecord(value) || value.version !== 1) return null
  if (!isZoneId(value.preferredZone)) return null
  if (typeof value.allowGap !== 'boolean' || typeof value.allowSplit !== 'boolean') return null
  return {
    version: 1,
    preferredZone: value.preferredZone,
    allowGap: value.allowGap,
    allowSplit: value.allowSplit,
    // 持久化内容只有在开启“记住偏好”时才会写入；读回时一律视为已开启记忆。
    remember: true,
    feedback: readFeedback(value.feedback),
    updatedAt:
      typeof value.updatedAt === 'string' && Number.isFinite(Date.parse(value.updatedAt))
        ? value.updatedAt
        : null,
  }
}

export function loadMemory(storage: MemoryStorage | null | undefined): PreferenceMemory {
  if (!storage) return defaultMemory()
  try {
    const raw = storage.getItem(MEMORY_STORAGE_KEY)
    if (!raw) return defaultMemory()
    const parsed: unknown = JSON.parse(raw)
    return sanitizeMemory(parsed) ?? defaultMemory()
  } catch {
    return defaultMemory()
  }
}

export function saveMemory(
  storage: MemoryStorage | null | undefined,
  memory: PreferenceMemory,
): boolean {
  if (!storage) return false
  try {
    if (!memory.remember) {
      storage.removeItem(MEMORY_STORAGE_KEY)
      return false
    }
    const { remember: _remember, ...persisted } = memory
    storage.setItem(MEMORY_STORAGE_KEY, JSON.stringify(persisted))
    return true
  } catch {
    return false
  }
}

export function clearMemory(storage: MemoryStorage | null | undefined): void {
  try {
    storage?.removeItem(MEMORY_STORAGE_KEY)
  } catch {
    // 本地存储不可用时不阻断当前会话
  }
}

export function withFeedback(
  memory: PreferenceMemory,
  kind: RelaxedKind,
  outcome: 'accepted' | 'rejected',
  updatedAt: string,
): PreferenceMemory {
  const next = cloneMemory(memory)
  const bucket = next.feedback[kind]
  if (outcome === 'accepted') bucket.accepted = Math.min(MAX_FEEDBACK_COUNT, bucket.accepted + 1)
  else bucket.rejected = Math.min(MAX_FEEDBACK_COUNT, bucket.rejected + 1)
  next.updatedAt = updatedAt
  return next
}

export function strategyBias(kind: string, feedback: StrategyFeedbackMap): number {
  if (kind === 'GAP' || kind === 'SPLIT') {
    const base = kind === 'GAP' ? 1 : 2
    const item = feedback[kind]
    // 反馈只作为“保留旧位、偏好距离并列”后的轻量偏置：被拒越多越靠后，被采用越多越靠前。
    const raw = base + 1.5 * Math.min(item.rejected, 2) - 0.75 * Math.min(item.accepted, 2)
    return Math.round(raw * 10_000) / 10_000
  }
  return 0
}

export function feedbackTotal(feedback: StrategyFeedback): number {
  return feedback.accepted + feedback.rejected
}

export interface LearningNote {
  kind: RelaxedKind
  label: string
  accepted: number
  rejected: number
  text: string
}

export function learningNotes(memory: PreferenceMemory): LearningNote[] {
  return RELAXED_KINDS.filter(kind => feedbackTotal(memory.feedback[kind]) > 0).map(kind => {
    const item = memory.feedback[kind]
    const parts: string[] = []
    if (item.accepted > 0) parts.push(`已采用 ${item.accepted} 次`)
    if (item.rejected > 0) parts.push(`未接受 ${item.rejected} 次`)
    return {
      kind,
      label: PLAN_KIND_LABELS[kind],
      accepted: item.accepted,
      rejected: item.rejected,
      text: `${PLAN_KIND_LABELS[kind]}：${parts.join('，')}`,
    }
  })
}

export function memoryHasLearning(memory: PreferenceMemory): boolean {
  return RELAXED_KINDS.some(kind => feedbackTotal(memory.feedback[kind]) > 0)
}
