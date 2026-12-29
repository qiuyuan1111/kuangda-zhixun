import type { ConcreteZoneId, DisplayState, ZoneModel } from '../types'

export type RegionPreference = 'ANY' | 'LEFT' | 'CENTER' | 'RIGHT' | 'FRONT' | 'MIDDLE' | 'BACK' | ConcreteZoneId
export type PriorityLevel = 'hard' | 'soft'
export type GoalPriority = 'keep' | 'connect'
export type GuideAgentState =
  | 'IDLE'
  | 'ACTIVE'
  | 'COMPARING'
  | 'NEGOTIATING'
  | 'WAITING'
  | 'SUSPENDED'
  | 'LAYOUT_UNSUPPORTED'
  | 'SEATED'
  | 'ENDED'

export const REGION_OPTIONS: ReadonlyArray<{ value: RegionPreference; label: string }> = [
  { value: 'ANY', label: '不限区域' },
  { value: 'RIGHT', label: '右侧' },
  { value: 'LEFT', label: '左侧' },
  { value: 'CENTER', label: '中间列' },
  { value: 'FRONT', label: '前排' },
  { value: 'MIDDLE', label: '中间排' },
  { value: 'BACK', label: '后排' },
]

export type NeighborState = 'free' | 'person' | 'item' | 'unknown' | 'restricted' | 'none'

export interface NeighborInfo {
  left: NeighborState
  right: NeighborState
  sideCount: number
  bothEmpty: boolean
  summary: string
}

export interface GuidePreferences {
  region: RegionPreference
  regionLevel: PriorityLevel
  neighborBothEmpty: boolean
  neighborLevel: PriorityLevel
  goalPriority: GoalPriority
  allowSplit: boolean
  allowCrossRegion: boolean
  allowNonAdjacent: boolean
  remember: boolean
}

export interface GuideSeat {
  id: string
  seatKey: string
  row: number
  col: number
  x: number
  y: number
  displayState: DisplayState
  restricted?: boolean
}

export interface GuideBoard {
  roomId: string
  layoutVersion: number
  trustedAdjacency: boolean
  cells: GuideSeat[]
  byId: Map<string, GuideSeat>
  bySeatKey: Map<string, GuideSeat>
  adjacency: Map<string, { left?: string; right?: string }>
  zones: ZoneModel
  gridRows: number
  gridCols: number
  capabilityText: string
}

export interface GuidePlanSegment {
  cellIds: string[]
  row: number
  length: number
}

export interface GuidePlanView {
  signature: string
  role: 'A' | 'B' | 'PRIMARY' | 'BACKUP' | 'ADOPTED' | 'PENDING'
  cellIds: string[]
  seatKeys: string[]
  segments: GuidePlanSegment[]
  segmentCount: number
  cellCount: number
  regionText: string
  regionMatches: boolean
  neighborSatisfied: boolean
  neighborSummary: string
  overlap: number
  retainedCellIds: string[]
  distance: number
  status: 'recommended' | 'pending' | 'accepted' | 'backup' | 'comparison'
  explanationReason: string
  revision: number
  layoutVersion: number
  createdAt: number
}

export type GuideQuestionOptionId =
  | 'choose_a'
  | 'choose_b'
  | 'wait'
  | 'allow_cross_region'
  | 'refuse_cross_region'
  | 'allow_split'
  | 'allow_non_adjacent'
  | 'adopt_split'

export interface GuideQuestionOption {
  id: GuideQuestionOptionId
  label: string
}

export interface GuideComparisonView {
  kind: 'region_vs_neighbor' | 'relaxation'
  question: string
  options: GuideQuestionOption[]
  plans: GuidePlanView[]
  revision: number
}

export interface GuideMemory {
  version: 1
  remember: boolean
  region: RegionPreference
  regionLevel: PriorityLevel
  neighborBothEmpty: boolean
  goalPriority: GoalPriority
  updatedAt: string | null
}

export interface GuideTraceEntry {
  id: number
  at: string
  phase: 'PERCEIVE' | 'CHECK' | 'DECIDE' | 'ACT' | 'MEMORY'
  title: string
  detail: string
  tone: 'neutral' | 'good' | 'warn' | 'danger'
}

export interface GuideView {
  state: GuideAgentState
  stateLabel: string
  stateTone: 'good' | 'warn' | 'info' | 'danger' | 'muted'
  stateDetail: string
  layoutVersion: number | null
  revision: number
  latestCaptureTime: string | null
  capabilityText: string
  trustedAdjacency: boolean
  objective: {
    roomId: string
    date: string
    slot: string
    groupSize: number
    seatedCount: number
    needCount: number
    region: RegionPreference
    regionLabel: string
    regionLevel: PriorityLevel
    neighborBothEmpty: boolean
    neighborLevel: PriorityLevel
    goalPriority: GoalPriority
    allowSplit: boolean
    allowCrossRegion: boolean
    allowNonAdjacent: boolean
  }
  memory: GuideMemory
  counts: {
    free: number
    available: number
    pending: number
    avoid: number
    seated: number
    selectable: number
    gap: number
  }
  primary: GuidePlanView | null
  backup: GuidePlanView | null
  adopted: GuidePlanView | null
  comparison: GuideComparisonView | null
  question: GuideQuestionOption[] | null
  explanation: {
    title: string
    summary: string
    reasons: string[]
    compareNote?: string
    memoryNote?: string
  }
  trace: GuideTraceEntry[]
  avoidedCellIds: string[]
  avoidedSeatKeys: string[]
  seatedCellIds: string[]
  seatedSeatKeys: string[]
  keptPeers: boolean
  mappingError: string | null
  endedReason: 'SEATED' | 'CANCELLED' | 'ROOM_CLOSED' | null
  suspendedReason: 'STREAM_LOST' | 'STALE' | 'LAYOUT_RELOAD' | 'NO_OBSERVATION' | null
}

export interface GuideInitOptions {
  roomId?: string
  date?: string
  slot?: string
  memory?: GuideMemory
  onMemoryChange?: (memory: GuideMemory) => void
  now?: () => number
  templates?: ReadonlyArray<import('../types').LayoutTemplate>
}

export interface GuideSnapshotInput {
  layoutVersion: number
  seats: ReadonlyArray<{ seatKey: string; x: number; y: number; displayState: DisplayState; restricted?: boolean }>
  latestCaptureTime: string | null
}

export interface GuidePreferencePatch {
  region?: RegionPreference
  regionLevel?: PriorityLevel
  neighborBothEmpty?: boolean
  neighborLevel?: PriorityLevel
  goalPriority?: GoalPriority
  allowSplit?: boolean
  remember?: boolean
}

export interface ParsedPreferenceText {
  patch: GuidePreferencePatch
  groupSize?: number
  seatedCount?: number
  gap?: number
  reseatCount?: number
  clarification?: string
  matched: boolean
  rest: string
}

/** 在线/离线结构化偏好建议：模型与表单同样只能更新这几项，不能设置长期记忆或授权。 */
export type GuideStructuredPreferencePatch = Omit<GuidePreferencePatch, 'remember'>

export interface GuidePreferenceSuggestion {
  groupSize?: number
  seatedCount?: number
  gap?: number
  reseatCount?: number
  patch: GuideStructuredPreferencePatch
  clarification: string | null
}

export type GuideSeed = {
  seatedCount?: number
  groupSize?: number
}
