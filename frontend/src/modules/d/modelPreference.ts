import type {
  GuidePreferenceSuggestion,
  GuideStructuredPreferencePatch,
  PriorityLevel,
  RegionPreference,
} from './agent/v3/types'
import type { ModelPreferenceSuggestion } from './modelApi'

export interface PreferenceObjectiveLike {
  groupSize: number
  seatedCount: number
  region: RegionPreference
  regionLevel: PriorityLevel
  neighborBothEmpty: boolean
  neighborLevel: PriorityLevel
  goalPriority: 'keep' | 'connect'
  allowSplit: boolean
}

export interface PreferencePreview extends GuidePreferenceSuggestion {
  structurallyValid: boolean
  valid: boolean
  actionable: boolean
  canApply: boolean
  error: string | null
  needCount: number
  summary: string
  changes: string[]
  groupSize: number
  seatedCount: number
  suggestedGroupSize?: number
  suggestedSeatedCount?: number
  patch: GuideStructuredPreferencePatch
}

const REGIONS: readonly string[] = [
  'ANY', 'LEFT', 'CENTER', 'RIGHT', 'FRONT', 'MIDDLE', 'BACK',
  'FRONT_LEFT', 'FRONT_CENTER', 'FRONT_RIGHT',
  'MIDDLE_LEFT', 'MIDDLE_CENTER', 'MIDDLE_RIGHT',
  'BACK_LEFT', 'BACK_CENTER', 'BACK_RIGHT',
]
const REGION_LABELS: Record<string, string> = {
  ANY: '不限区域', LEFT: '左侧', RIGHT: '右侧', CENTER: '中间列',
  FRONT: '前排', MIDDLE: '中间排', BACK: '后排',
  FRONT_LEFT: '左前方', FRONT_CENTER: '前中', FRONT_RIGHT: '右前方',
  MIDDLE_LEFT: '左中部', MIDDLE_CENTER: '正中', MIDDLE_RIGHT: '右中部',
  BACK_LEFT: '左后方', BACK_CENTER: '后中', BACK_RIGHT: '右后方',
}

function regionLabel(region: RegionPreference): string {
  return REGION_LABELS[region] ?? region
}

function neighborLabel(enabled: boolean, level: PriorityLevel): string {
  if (!enabled) return '邻座不限'
  return `旁边没人（${level === 'hard' ? '必须' : '尽量'}）`
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value)
}

/** 客户端再次校验服务端返回的结构，避免渲染/应用任何未约定字段。 */
export function normalizeModelSuggestion(raw: unknown): ModelPreferenceSuggestion | null {
  if (!isRecord(raw)) return null
  const allowed = new Set(['groupSize', 'seatedCount', 'gap', 'reseatCount', 'patch', 'clarification'])
  if (Object.keys(raw).some((key) => !allowed.has(key))) return null
  const out: ModelPreferenceSuggestion = { patch: {}, clarification: null }
  if (raw.groupSize !== undefined) {
    if (typeof raw.groupSize !== 'number' || !Number.isInteger(raw.groupSize) || raw.groupSize < 1 || raw.groupSize > 1000) return null
    out.groupSize = raw.groupSize
  }
  if (raw.seatedCount !== undefined) {
    if (typeof raw.seatedCount !== 'number' || !Number.isInteger(raw.seatedCount) || raw.seatedCount < 0 || raw.seatedCount > 1000) return null
    out.seatedCount = raw.seatedCount
  }
  if (raw.gap !== undefined) {
    if (typeof raw.gap !== 'number' || !Number.isInteger(raw.gap) || raw.gap < 0 || raw.gap > 1000) return null
    out.gap = raw.gap
  }
  if (raw.reseatCount !== undefined) {
    if (typeof raw.reseatCount !== 'number' || !Number.isInteger(raw.reseatCount) || raw.reseatCount < 1 || raw.reseatCount > 1000) return null
    out.reseatCount = raw.reseatCount
  }
  if (raw.patch !== undefined) {
    if (!isRecord(raw.patch)) return null
    const allowedPatch = new Set(['region', 'regionLevel', 'neighborBothEmpty', 'neighborLevel', 'goalPriority', 'allowSplit'])
    if (Object.keys(raw.patch).some((key) => !allowedPatch.has(key))) return null
    const patch: GuideStructuredPreferencePatch = {}
    if (raw.patch.region !== undefined) {
      if (typeof raw.patch.region !== 'string' || !REGIONS.includes(raw.patch.region)) return null
      patch.region = raw.patch.region as RegionPreference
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
    out.patch = patch
  }
  if (raw.clarification !== undefined && raw.clarification !== null) {
    if (typeof raw.clarification !== 'string') return null
    const trimmed = raw.clarification.trim()
    if (trimmed.length > 200) return null
    out.clarification = trimmed || null
  }
  if (out.reseatCount !== undefined && out.gap !== undefined && out.reseatCount !== out.gap) return null
  if (out.groupSize !== undefined) {
    if (out.seatedCount !== undefined && out.seatedCount > out.groupSize) return null
    if (out.gap !== undefined && out.gap > out.groupSize) return null
    if (out.reseatCount !== undefined && out.reseatCount > out.groupSize) return null
    if (out.seatedCount !== undefined && out.gap !== undefined && out.groupSize - out.seatedCount !== out.gap) return null
    if (out.seatedCount !== undefined && out.reseatCount !== undefined && out.groupSize - out.seatedCount !== out.reseatCount) return null
  }
  const hasFields = out.groupSize !== undefined || out.seatedCount !== undefined ||
    out.gap !== undefined || out.reseatCount !== undefined || Object.keys(out.patch).length > 0
  if (!hasFields && !out.clarification) return null
  return out
}

/** 结合当前任务与教室容量生成“待核对”预览；未确认前不修改 Agent。 */
export function buildPreferencePreview(
  rawSuggestion: unknown,
  current: PreferenceObjectiveLike,
  capacity: number,
): PreferencePreview {
  const suggestion = normalizeModelSuggestion(rawSuggestion)
  const base: PreferencePreview = {
    structurallyValid: Boolean(suggestion),
    valid: false,
    actionable: false,
    canApply: false,
    error: null,
    needCount: 0,
    summary: '',
    changes: [],
    groupSize: current.groupSize,
    seatedCount: current.seatedCount,
    patch: {},
    clarification: null,
  }
  if (!suggestion) {
    return { ...base, error: '模型返回结构不符合约定，未采用' }
  }
  const nextGroup = suggestion.groupSize ?? current.groupSize
  const nextRegion = suggestion.patch.region ?? current.region
  const nextRegionLevel = suggestion.patch.regionLevel ?? current.regionLevel
  const nextNeighbor = suggestion.patch.neighborBothEmpty ?? current.neighborBothEmpty
  const nextNeighborLevel = suggestion.patch.neighborLevel ?? current.neighborLevel
  const nextPriority = suggestion.patch.goalPriority ?? current.goalPriority
  const nextAllowSplit = suggestion.patch.allowSplit ?? current.allowSplit
  const actionable = suggestion.groupSize !== undefined || suggestion.seatedCount !== undefined ||
    suggestion.gap !== undefined || suggestion.reseatCount !== undefined || Object.keys(suggestion.patch).length > 0
  const errors: string[] = []
  if (!Number.isInteger(nextGroup) || nextGroup <= 0) errors.push('总人数必须为大于 0 的整数')
  else if (Number.isInteger(capacity) && capacity > 0 && nextGroup > capacity) {
    errors.push(`当前教室最多容纳 ${capacity} 人，建议的 ${nextGroup} 人需重新核对`)
  }
  if (suggestion.reseatCount !== undefined && suggestion.reseatCount > nextGroup) {
    errors.push(`换座人数 ${suggestion.reseatCount} 人不能大于同行总人数 ${nextGroup} 人`)
  }
  if (suggestion.gap !== undefined && suggestion.gap > nextGroup) {
    errors.push(`剩余缺口 ${suggestion.gap} 席大于同行总人数 ${nextGroup} 人`)
  }
  if (suggestion.seatedCount !== undefined) {
    if (suggestion.seatedCount > nextGroup) errors.push(`已坐好 ${suggestion.seatedCount} 人不能大于总人数 ${nextGroup} 人`)
    else if (suggestion.gap !== undefined && nextGroup - suggestion.seatedCount !== suggestion.gap) {
      errors.push(`已坐好 ${suggestion.seatedCount} 人加剩余 ${suggestion.gap} 席不等于同行 ${nextGroup} 人`)
    } else if (suggestion.reseatCount !== undefined && nextGroup - suggestion.seatedCount !== suggestion.reseatCount) {
      errors.push(`已坐好 ${suggestion.seatedCount} 人与换座 ${suggestion.reseatCount} 人不一致`)
    }
  }
  const nextSeated = suggestion.seatedCount !== undefined
    ? suggestion.seatedCount
    : suggestion.reseatCount !== undefined
      ? Math.max(0, nextGroup - suggestion.reseatCount)
      : suggestion.gap !== undefined
        ? Math.max(0, nextGroup - suggestion.gap)
        : current.seatedCount
  if (!Number.isInteger(nextSeated) || nextSeated < 0) errors.push('已坐好人数必须为不小于 0 的整数')
  else if (nextSeated > nextGroup && suggestion.seatedCount === undefined) {
    errors.push(`已坐好 ${nextSeated} 人不能大于总人数 ${nextGroup} 人`)
  }
  const valid = errors.length === 0
  const changes: string[] = []
  if (nextGroup !== current.groupSize) changes.push(`同行人数 ${current.groupSize}→${nextGroup} 人`)
  if (nextSeated !== current.seatedCount) {
    changes.push(
      suggestion.reseatCount !== undefined && suggestion.seatedCount === undefined
        ? `换座 ${suggestion.reseatCount} 人（已坐好 ${current.seatedCount}→${nextSeated} 人）`
        : `已坐好 ${current.seatedCount}→${nextSeated} 人`,
    )
  }
  if (nextRegion !== current.region || nextRegionLevel !== current.regionLevel) {
    const oldRegion = current.region === 'ANY' ? '不限区域' : `${regionLabel(current.region)}（${current.regionLevel === 'hard' ? '必须' : '尽量'}）`
    const newRegion = nextRegion === 'ANY' ? '不限区域' : `${regionLabel(nextRegion)}（${nextRegionLevel === 'hard' ? '必须' : '尽量'}）`
    changes.push(`区域 ${oldRegion}→${newRegion}`)
  }
  if (nextNeighbor !== current.neighborBothEmpty || (nextNeighbor && nextNeighborLevel !== current.neighborLevel)) {
    changes.push(`邻座 ${neighborLabel(current.neighborBothEmpty, current.neighborLevel)}→${neighborLabel(nextNeighbor, nextNeighborLevel)}`)
  }
  if (nextPriority !== current.goalPriority) {
    changes.push(`取舍 ${current.goalPriority === 'keep' ? '优先保留原位置' : '优先同排连座'}→${nextPriority === 'keep' ? '优先保留原位置' : '优先同排连座'}`)
  }
  if (nextAllowSplit !== current.allowSplit) changes.push(`分排 ${current.allowSplit ? '允许' : '不允许'}→${nextAllowSplit ? '允许' : '不允许'}`)
  const regionText = nextRegion === 'ANY' ? '不限区域' : `${regionLabel(nextRegion)}（${nextRegionLevel === 'hard' ? '必须' : '尽量'}）`
  const summary = `${nextGroup}人同行${nextSeated > 0 ? `，已坐${nextSeated}人` : ''}，仍需${Math.max(0, nextGroup - nextSeated)}席，${regionText}，${neighborLabel(nextNeighbor, nextNeighborLevel)}`
  const canApply = valid && actionable && changes.length > 0
  const error = errors.length > 0
    ? errors.join('；')
    : !actionable
      ? null
      : changes.length === 0
        ? '与当前任务条件相同，无需重复应用'
        : null
  return {
    ...suggestion,
    structurallyValid: true,
    valid,
    actionable,
    canApply,
    error,
    needCount: Math.max(0, nextGroup - nextSeated),
    summary,
    changes,
    groupSize: nextGroup,
    seatedCount: nextSeated,
    ...(suggestion.groupSize !== undefined ? { suggestedGroupSize: suggestion.groupSize } : {}),
    ...(suggestion.seatedCount !== undefined ? { suggestedSeatedCount: suggestion.seatedCount } : {}),
    ...(suggestion.gap !== undefined ? { gap: suggestion.gap } : {}),
    ...(suggestion.reseatCount !== undefined ? { reseatCount: suggestion.reseatCount } : {}),
    patch: {
      ...(suggestion.patch.region !== undefined ? { region: suggestion.patch.region } : {}),
      ...(suggestion.patch.regionLevel !== undefined ? { regionLevel: suggestion.patch.regionLevel } : {}),
      ...(suggestion.patch.neighborBothEmpty !== undefined ? { neighborBothEmpty: suggestion.patch.neighborBothEmpty } : {}),
      ...(suggestion.patch.neighborLevel !== undefined ? { neighborLevel: suggestion.patch.neighborLevel } : {}),
      ...(suggestion.patch.goalPriority !== undefined ? { goalPriority: suggestion.patch.goalPriority } : {}),
      ...(suggestion.patch.allowSplit !== undefined ? { allowSplit: suggestion.patch.allowSplit } : {}),
    },
  }
}
