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

export type PowerSide = 'LEFT' | 'RIGHT' | 'ANY'
export type PowerMode = 'off' | 'soft' | 'hard'
export type PowerAssignment = 'ME' | 'SPECIFIED' | 'ALL' | 'UNKNOWN'
export type PowerPointStatus = 'COMMON_UNVERIFIED' | 'VERIFIED' | 'NOT_PROVIDED'
export type PowerRelationKind = 'tight' | 'near' | 'none'
export type PowerCorrectionKind = 'IN_USE' | 'NO_POWER' | 'CABLE_SHORT' | 'MISSING'

export interface PowerPointConfig {
  id: string
  side: Exclude<PowerSide, 'ANY'>
  label: string
  shortLabel: string
}

export interface FacilityConfig {
  roomId: string
  layoutVersion: number
  templateSource: string
  orientation: 'FRONT_TOP'
  status: PowerPointStatus
  sourceNote: string
  wall: 'BACK'
  rowZone: 'BACK'
  colZone: 'CENTER'
  points: PowerPointConfig[]
}

export interface PowerPointView {
  id: string
  side: Exclude<PowerSide, 'ANY'>
  label: string
  shortLabel: string
  row: number
  col: number
  frontCellId: string
  frontSeatKey: string | null
  nearCellIds: string[]
  nearSeatKeys: string[]
  x: number
  y: number
  status: PowerPointStatus
  statusLabel: string
  sourceNote: string
  fieldPending: boolean
  active: boolean
  correction: PowerCorrectionKind | null
  correctionLabel: string | null
  frontStateLabel: string
}

export interface PowerSeatRelation {
  relation: PowerRelationKind
  pointId: string | null
  pointSide: Exclude<PowerSide, 'ANY'> | null
  label: string
  sourceNote: string
}

export interface PowerView {
  available: boolean
  reason: string
  sourceNote: string
  points: PowerPointView[]
  relationsByCell: Record<string, PowerSeatRelation>
  demand: {
    mode: PowerMode
    count: number
    side: PowerSide
    assignment: PowerAssignment
    askCount: boolean
  }
  matchedInPrimary: number
  missingTight: number
  note: string
  conflictNote: string | null
  canConfirmPosition: boolean
  needsPositionConsent: boolean
}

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
  /** 明确拒绝拆分时，连待商议的分排预案也不展示。 */
  splitForbidden?: boolean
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
  templateSource: string | null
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
  powerMatched: number
  powerRequired: number
  powerTightCellIds: string[]
  powerTightSides: Array<Exclude<PowerSide, 'ANY'>>
  powerNearCount: number
  powerNote: string
  powerSeatCellIds: string[]
  powerSeatKeys: string[]
  status: 'recommended' | 'pending' | 'accepted' | 'backup' | 'comparison'
  explanationReason: string
  revision: number
  layoutVersion: number
  createdAt: number
}

export interface GuideQuestionOptionIdExtra {
  option: 'adopt_cross_region' | 'back_to_compare' | 'allow_power_position' | 'apply_preview' | 'adopt_preview' | 'discard_preview' | 'undo_point_correction'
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
  | 'adopt_cross_region'
  | 'back_to_compare'
  | 'allow_power_position'
  | 'apply_preview'
  | 'adopt_preview'
  | 'discard_preview'

export interface GuideQuestionOption {
  id: GuideQuestionOptionId
  label: string
}

export interface GuideComparisonView {
  kind: 'region_vs_neighbor' | 'region_vs_connect' | 'power_vs_connect' | 'power_vs_region' | 'relaxation'
  question: string
  options: GuideQuestionOption[]
  plans: GuidePlanView[]
  revision: number
  note?: string
}

export interface GuideMemory {
  version: 1
  remember: boolean
  region: RegionPreference
  regionLevel: PriorityLevel
  neighborBothEmpty: boolean
  goalPriority: GoalPriority
  /** 仅在本人主动确认后保存“通常优先靠近插座”软偏好；不保存人数、方位、故障或临时避开。 */
  powerNear?: boolean
  updatedAt: string | null
}

export interface GuidePreferencePatch {
  region?: RegionPreference
  regionLevel?: PriorityLevel
  neighborBothEmpty?: boolean
  neighborLevel?: PriorityLevel
  goalPriority?: GoalPriority
  allowSplit?: boolean
  splitForbidden?: boolean
  allowCrossRegion?: boolean
  allowNonAdjacent?: boolean
  powerMode?: PowerMode
  powerSide?: PowerSide
  powerCount?: number
  powerAssignment?: PowerAssignment
  remember?: boolean
}

export interface GuidePowerPatch {
  mode?: PowerMode
  side?: PowerSide
  count?: number
  assignment?: PowerAssignment
}

export interface MemoryProposalView {
  changes: string[]
  next: {
    region: RegionPreference
    regionLevel: PriorityLevel
    neighborBothEmpty: boolean
    goalPriority: GoalPriority
    powerNear?: boolean
  }
  reason: string
}

export interface GuideActionPatch {
  raiseGroupSize?: number
  groupSize?: number
  seatedCount?: number
  gap?: number
  reseatCount?: number
  preferences?: GuidePreferencePatch
  power?: GuidePowerPatch
}

export interface GuideDecisionRecord {
  id: number
  at: string
  step: number
  category: 'CONDITION' | 'TRIGGER' | 'CANDIDATE' | 'DECISION' | 'ACTION' | 'RESULT' | 'TEMP'
  label: string
  title: string
  detail: string
  outcome: 'info' | 'temp' | 'adopted' | 'waiting' | 'rejected' | 'sent_unverified' | 'receipt'
}

export interface GuideProposalPlanView {
  signature: string
  cellIds: string[]
  seatKeys: string[]
  segmentCount: number
  cellCount: number
  regionText: string
  powerMatched: number
  powerRequired: number
  powerNote: string
  revision: number
}

export interface ReseatProposalView {
  kind: 'reseat'
  targetSide: PowerSide | null
  originalSeated: number
  count: number
  preservedSeats: number
  fillSeats: number
  requiresCrossRegion: boolean
  requiresSplit: boolean
  powerNote: string
  description: string
  plan: GuideProposalPlanView | null
  invalidReason: string | null
  avoidCellId: string | null
}

export interface RepairProposalView {
  kind: 'repair'
  proposalId: number
  type: 'FACILITY' | 'DAMAGED'
  description: string
  faultPointId: string | null
  faultPointLabel: string | null
  faultSide: PowerSide | null
  referenceCellId: string | null
  referenceSeatKey: string | null
  referenceLabel: string | null
  requiresReference: boolean
  note: string
  submitted: boolean
  receiptTicketNo: string | null
}

export interface GuideProposalsView {
  reseat: ReseatProposalView | null
  repair: RepairProposalView | null
  clarification: string | null
}

export interface GuideWhatIfView {
  active: boolean
  label: string
  changes: string[]
  baseline: string
  state: string
  stateLabel: string
  explanation: string
  summary: string
  reasons: string[]
  primary: GuidePlanView | null
  backup: GuidePlanView | null
  comparison: GuideComparisonView | null
  plans: GuidePlanView[]
  conditionsPatch: GuideActionPatch
  adoptable: boolean
  adoptLabel: string
  conflict: string | null
  baselineSignature: string | null
  createdAt: number
}

export interface GuideSeatExplainCheck {
  order: number
  code: string
  title: string
  detail: string
  status: 'pass' | 'block' | 'warn'
}

export interface GuideSeatExplainSuggestion {
  label: string
  description: string
  patch: GuideActionPatch
  previewPlanSummary: string
}

export interface GuideSeatExplainView {
  cellId: string
  seatKey: string | null
  label: string
  available: boolean
  revision: number
  checks: GuideSeatExplainCheck[]
  conclusion: string
  nextStep: string | null
  suggestion: GuideSeatExplainSuggestion | null
  relation: string
}

export interface GuideFollowUpResult {
  ok: boolean
  action: string
  message: string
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
    powerMode: PowerMode
    powerCount: number
    powerSide: PowerSide
    powerAssignment: PowerAssignment
  }
  power: PowerView
  whatIf: GuideWhatIfView | null
  proposals: GuideProposalsView
  decisionLog: GuideDecisionRecord[]
  pointCorrections: Array<{ pointId: string; kind: PowerCorrectionKind; label: string }>
  memoryProposal: MemoryProposalView | null
  canUndoPreference: boolean
  undoPreferenceLabel: string | null
  clarification: string | null
  askPowerCount: boolean
  solverStats: { solves: number; durationMs: number; maxStates: number }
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

export interface ParsedPreferenceText {
  patch: GuidePreferencePatch
  groupSize?: number
  seatedCount?: number
  gap?: number
  reseatCount?: number
  clarification?: string
  matched: boolean
  rest: string
  power?: GuidePowerPatch
  powerConsentNeeded?: boolean
  powerConsent?: boolean
  powerFault?: boolean
  faultSide?: PowerSide
  correction?: PowerCorrectionKind
  correctionSide?: PowerSide
  whatIf?: boolean
  revertPreview?: boolean
  explicitEdit?: boolean
  rememberRequest?: boolean
  undoPreference?: boolean
  reseatRequest?: boolean
  repairRequest?: boolean
  noRepair?: boolean
  keepPeers?: boolean
  onlyMe?: boolean
  ordinal?: number
  referSide?: 'LEFT' | 'RIGHT'
  useLast?: boolean
  anotherSide?: boolean
  justLikeThat?: boolean
  reseatScope?: 'ONE' | 'GROUP'
  askReseatScope?: boolean
}

/** 在线/离线结构化偏好建议：模型与表单同样只能更新这几项，不能设置长期记忆或授权。 */
export type GuideStructuredPreferencePatch = Omit<GuidePreferencePatch, 'remember'>

export interface GuidePreferenceSuggestion {
  groupSize?: number
  seatedCount?: number
  gap?: number
  reseatCount?: number
  patch: GuideStructuredPreferencePatch
  power?: GuidePowerPatch
  clarification: string | null
}

export type GuideSeed = {
  seatedCount?: number
  groupSize?: number
}
