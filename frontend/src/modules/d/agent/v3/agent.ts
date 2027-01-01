import { isZoneId } from '../types'
import { zoneOfCell } from '../layouts'
import { parsePreferenceText } from './intent'
import { parseIssueText } from '../../repair/issueParser'
import { cloneGuideMemory, defaultGuideMemory } from './memory'
import {
  bindGuideBoard,
  cellZoneText,
  friendlyRegion,
  isSelectable,
  neighborInfo,
  regionLabel,
  regionMatches,
} from './map'
import {
  getSolverStats,
  powerSummaryFor,
  solveGuide,
  type PowerSolveConfig,
  type SolvedPlan,
} from './solver'
import {
  FACILITY_CONFIGS,
  powerCorrectionLabel,
  powerPointViews,
  resolvePowerMap,
  type ResolvedPowerMap,
} from './facilities'
import {
  type GuideActionPatch,
  type GuideAgentState,
  type GuideBoard,
  type GuideComparisonView,
  type GuideDecisionRecord,
  type GuideInitOptions,
  type GuideMemory,
  type GuidePlanView,
  type GuideProposalPlanView,
  type GuidePreferencePatch,
  type GuidePreferenceSuggestion,
  type GuidePreferences,
  type GuideProposalsView,
  type GuideQuestionOption,
  type GuideQuestionOptionId,
  type GuideSeat,
  type GuideSeatExplainSuggestion,
  type GuideSeatExplainView,
  type GuideSnapshotInput,
  type GuideTraceEntry,
  type GuideView,
  type GuideWhatIfView,
  type MemoryProposalView,
  type ParsedPreferenceText,
  type PowerAssignment,
  type PowerCorrectionKind,
  type PowerMode,
  type PowerSide,
  type RepairProposalView,
  type RegionPreference,
  type ReseatProposalView,
} from './types'
import { GUIDE_TEMPLATES } from '../templates'

export interface GuideActionResult {
  ok: boolean
  reason?: string
  message?: string
}

interface PlanRecord extends SolvedPlan {
  revision: number
  layoutVersion: number
  createdAt: number
}

type InternalQuestion =
  | { kind: 'compare'; options: GuideQuestionOption[]; compareKind?: string }
  | { kind: 'ask_cross_region'; options: GuideQuestionOption[] }
  | { kind: 'ask_split'; options: GuideQuestionOption[] }
  | { kind: 'adopt_split'; options: GuideQuestionOption[] }
  | { kind: 'ask_non_adjacent'; options: GuideQuestionOption[] }
  | { kind: 'ask_power'; options: GuideQuestionOption[] }

interface SimulationOptions {
  prefs?: Partial<GuidePreferences>
  power?: Partial<PowerDemandState>
  groupSize?: number
  seatedCount?: number
  extraAvoid?: string[]
  nearCellId?: string | null
  now?: number
}

interface PowerDemandState {
  mode: PowerMode
  requested: number
  side: PowerSide
  assignment: PowerAssignment
  confirmedPosition: boolean
}

interface PowerCorrectionState {
  kind: PowerCorrectionKind
  cellId?: string
}

function emptyProposals(): GuideProposalsView {
  return { reseat: null, repair: null, clarification: null }
}

const STATE_META: Record<GuideAgentState, { label: string; tone: GuideView['stateTone'] }> = {
  IDLE: { label: '等待数据', tone: 'muted' },
  ACTIVE: { label: '方案有效', tone: 'good' },
  COMPARING: { label: '需要取舍', tone: 'warn' },
  NEGOTIATING: { label: '等待确认', tone: 'warn' },
  WAITING: { label: '等待时机', tone: 'info' },
  SUSPENDED: { label: '已撤回', tone: 'warn' },
  LAYOUT_UNSUPPORTED: { label: '暂不能规划', tone: 'danger' },
  SEATED: { label: '已结束引导', tone: 'good' },
  ENDED: { label: '已结束', tone: 'muted' },
}

function iso(now: number): string {
  return new Date(now).toISOString()
}

function cloneMemory(memory: GuideMemory): GuideMemory {
  return cloneGuideMemory(memory)
}

function prefsFromMemory(memory: GuideMemory): GuidePreferences {
  if (!memory.remember) return { ...defaultPrefsWithoutMemory() }
  return {
    region: memory.region,
    regionLevel: memory.regionLevel,
    neighborBothEmpty: memory.neighborBothEmpty,
    neighborLevel: 'soft',
    goalPriority: memory.goalPriority,
    allowSplit: true,
    allowCrossRegion: false,
    allowNonAdjacent: false,
    remember: true,
  }
}

function powerFromMemory(memory: GuideMemory): PowerDemandState {
  const enabled = Boolean(memory.remember && memory.powerNear)
  return {
    mode: enabled ? 'soft' : 'off',
    requested: enabled ? 1 : 0,
    side: 'ANY',
    assignment: enabled ? 'ME' : 'SPECIFIED',
    confirmedPosition: true,
  }
}

function defaultPrefsWithoutMemory(): GuidePreferences {
  return {
    region: 'ANY',
    regionLevel: 'soft',
    neighborBothEmpty: false,
    neighborLevel: 'soft',
    goalPriority: 'connect',
    allowSplit: true,
    allowCrossRegion: false,
    allowNonAdjacent: false,
    remember: false,
  }
}

function isRegionPreference(value: unknown): value is RegionPreference {
  if (typeof value !== 'string') return false
  if (isZoneId(value)) return true
  return [
    'ANY', 'LEFT', 'CENTER', 'RIGHT', 'FRONT', 'MIDDLE', 'BACK',
  ].includes(value)
}

function planToView(plan: PlanRecord | null, role: GuidePlanView['role'], status?: GuidePlanView['status']): GuidePlanView | null {
  if (!plan) return null
  return {
    signature: plan.signature,
    role,
    cellIds: [...plan.cellIds],
    seatKeys: [...plan.seatKeys],
    segments: plan.segments.map((segment) => ({ ...segment, cellIds: [...segment.cellIds] })),
    segmentCount: plan.segmentCount,
    cellCount: plan.cellIds.length,
    regionText: plan.regionText,
    regionMatches: plan.regionMatches,
    neighborSatisfied: plan.neighborSatisfied,
    neighborSummary: plan.neighborSummary,
    overlap: plan.overlap,
    retainedCellIds: [...plan.retainedCellIds],
    distance: plan.distance,
    powerMatched: plan.powerMatched ?? 0,
    powerRequired: plan.powerRequired ?? 0,
    powerTightCellIds: [...(plan.powerTightCellIds ?? [])],
    powerTightSides: [...(plan.powerTightSides ?? [])],
    powerNearCount: plan.powerNearCount ?? 0,
    powerNote: plan.powerNote ?? '',
    powerSeatCellIds: [...(plan.powerSeatCellIds ?? [])],
    powerSeatKeys: [...new Set(plan.powerSeatCellIds ?? [])]
      .map((id) => {
        const index = plan.cellIds.indexOf(id)
        return index >= 0 ? plan.seatKeys[index] : undefined
      })
      .filter((key): key is string => Boolean(key)),
    status: status ?? (role === 'ADOPTED' ? 'accepted' : role === 'PENDING' ? 'pending' : role === 'BACKUP' ? 'backup' : role === 'A' || role === 'B' ? 'comparison' : 'recommended'),
    explanationReason: '',
    revision: plan.revision,
    layoutVersion: plan.layoutVersion,
    createdAt: plan.createdAt,
  }
}

function segmentsLabel(plan: SolvedPlan): string {
  if (plan.segmentCount <= 1) return `同排连续 ${plan.cellIds.length} 席`
  return plan.segments.map((segment) => segment.length).join('+')
}

export class SeatGuideAgent {
  private readonly templates: ReadonlyArray<import('../types').LayoutTemplate>
  private readonly now: () => number
  private readonly onMemoryChange?: (memory: GuideMemory) => void
  private readonly roomId: string
  private readonly date: string
  private readonly slot: string

  private state: GuideAgentState = 'IDLE'
  private board: GuideBoard | null = null
  private lastBoundVersion: number | null = null
  private lastTemplateSource: GuideBoard['templateSource'] | undefined
  private latestCaptureTime: string | null = null
  private latestCaptureMs: number | null = null
  private memory: GuideMemory
  private prefs: GuidePreferences
  private groupSize = 1
  private seatedCount = 0
  private avoidedCellIds = new Set<string>()
  private seatedCellIds = new Set<string>()
  private anchorCellIds: string[] = []
  private nearCellId: string | null = null
  private adoptedPlan: PlanRecord | null = null
  private primaryPlan: PlanRecord | null = null
  private backupPlan: PlanRecord | null = null
  private planA: PlanRecord | null = null
  private planB: PlanRecord | null = null
  private questionState: InternalQuestion | null = null
  private splitDeclined = false
  private crossRegionDeclined = false
  private nonAdjacentDeclined = false
  private compareWaitSignature: string | null = null
  private adoptSplitWaitSignature: string | null = null
  private explanation: GuideView['explanation'] = {
    title: '等待有效座位数据',
    summary: '收到本页完整快照后，会按人数、区域和邻座偏好生成方案。',
    reasons: [],
  }
  private trace: GuideTraceEntry[] = []
  private traceSeq = 0
  private revision = 0
  private mappingError: string | null = null
  private suspendedReason: GuideView['suspendedReason'] = null
  private endedReason: GuideView['endedReason'] = null
  private lastActionError: string | null = null
  private lastComparisonRevision: number | null = null
  private power: PowerDemandState
  private powerCorrections = new Map<string, PowerCorrectionState>()
  private lastSnapshotInput: GuideSnapshotInput | null = null
  private lastPowerSide: Exclude<PowerSide, 'ANY'> | null = null
  private lastPowerPointId: string | null = null
  private selectedCellId: string | null = null
  private pendingPowerPatch: { mode?: PowerMode; side?: PowerSide; count?: number; assignment?: PowerAssignment } | null = null
  private pendingPowerText: ParsedPreferenceText | null = null
  private whatIf: GuideWhatIfView | null = null
  private proposals: GuideProposalsView = emptyProposals()
  private decisionLog: GuideDecisionRecord[] = []
  private decisionSeq = 0
  private decisionStep = 0
  private lastDecisionKey: string | null = null
  private lastVisiblePlans: Array<{ signature: string; role: 'A' | 'B' | 'PRIMARY' | 'BACKUP'; label: string; cellIds: string[] }> = []
  private changedOrdinals = new Set<number>()
  private repairSequence = 0
  private previewRevision = -1
  private preferenceUndoStack: Array<{ prefs: GuidePreferences; power: PowerDemandState }> = []
  private memoryProposal: MemoryProposalView | null = null
  private softPreferenceSelections = 0
  private memoryHintShown = false
  private clarification: string | null = null
  private askPowerCount = false
  private sessionPowerPositionConsent = false
  private facilityConfigs = FACILITY_CONFIGS

  constructor(options: GuideInitOptions = {}) {
    this.templates = options.templates ?? GUIDE_TEMPLATES
    this.now = options.now ?? (() => Date.now())
    this.onMemoryChange = options.onMemoryChange
    this.roomId = options.roomId ?? 'B2-B204'
    this.date = options.date ?? ''
    this.slot = options.slot ?? ''
    this.memory = cloneMemory(options.memory ?? defaultGuideMemory())
    this.prefs = prefsFromMemory(this.memory)
    this.power = powerFromMemory(this.memory)
  }

  getState(): GuideAgentState {
    return this.state
  }

  getMemory(): GuideMemory {
    return cloneMemory(this.memory)
  }

  getRevision(): number {
    return this.revision
  }

  getGroupSize(): number {
    return this.groupSize
  }

  getSeatedCount(): number {
    return this.seatedCount
  }

  private setState(next: GuideAgentState, _now: number): void {
    if (this.state !== next) {
      this.state = next
    }
  }

  private record(
    phase: GuideTraceEntry['phase'],
    title: string,
    detail: string,
    tone: GuideTraceEntry['tone'] = 'neutral',
    now = this.now(),
  ): void {
    this.traceSeq += 1
    this.trace.push({ id: this.traceSeq, at: iso(now), phase, title, detail, tone })
    if (this.trace.length > 100) this.trace.splice(0, this.trace.length - 100)
  }

  private emitMemory(): void {
    this.onMemoryChange?.(cloneMemory(this.memory))
  }

  private needCount(): number {
    return Math.max(0, this.groupSize - this.seatedCount)
  }

  private activePowerCount(): number {
    if (this.power.mode === 'off') return 0
    const need = this.needCount()
    if (need <= 0) return 0
    if (this.power.assignment === 'ALL') return need
    return Math.max(0, Math.min(this.power.requested, need))
  }

  private syncPowerForProgress(): void {
    if (this.power.mode === 'off' || this.power.assignment === 'ALL') {
      this.askPowerCount = false
      return
    }
    const need = this.needCount()
    this.askPowerCount = need > 0 && (this.power.requested > need ||
      (this.seatedCount > 0 && this.power.assignment === 'SPECIFIED' && this.power.requested > 0))
  }

  private recordDecision(
    category: GuideDecisionRecord['category'],
    label: string,
    title: string,
    detail: string,
    outcome: GuideDecisionRecord['outcome'] = 'info',
    now = this.now(),
    dedupeKey?: string,
  ): void {
    if (dedupeKey && dedupeKey === this.lastDecisionKey) return
    if (dedupeKey) this.lastDecisionKey = dedupeKey
    this.decisionSeq += 1
    this.decisionStep += 1
    this.decisionLog.push({
      id: this.decisionSeq,
      at: iso(now),
      step: this.decisionStep,
      category,
      label,
      title,
      detail,
      outcome,
    })
    if (this.decisionLog.length > 200) this.decisionLog.splice(0, this.decisionLog.length - 200)
  }

  private currentPowerMap(): ResolvedPowerMap {
    return resolvePowerMap(this.board, this.facilityConfigs)
  }

  private powerSolveConfig(map: ResolvedPowerMap = this.currentPowerMap()): PowerSolveConfig | null {
    const need = this.needCount()
    const count = this.activePowerCount()
    if (this.power.mode === 'off' || count <= 0 || need <= 0 || !map.available) return null
    const disabled = new Set<string>()
    const blockedByPoint = new Map<string, string[]>()
    for (const [pointId, correction] of this.powerCorrections) {
      if (correction.kind === 'IN_USE' || correction.kind === 'NO_POWER' || correction.kind === 'MISSING') disabled.add(pointId)
      if (correction.kind === 'CABLE_SHORT' && correction.cellId) {
        blockedByPoint.set(pointId, [...(blockedByPoint.get(pointId) ?? []), correction.cellId])
      }
    }
    const points = map.points
      .filter((point) => !disabled.has(point.id))
      .filter((point) => this.power.side === 'ANY' || point.side === this.power.side)
      .map((point) => ({
        id: point.id,
        side: point.side,
        frontCellId: point.frontCellId,
        nearCellIds: point.nearCellIds,
        ...(blockedByPoint.has(point.id) ? { blockedCellIds: blockedByPoint.get(point.id)! } : {}),
      }))
    if (points.length === 0) return null
    return {
      points,
      requireCount: count,
      mode: this.power.mode === 'hard' ? 'hard' : 'soft',
      side: this.power.side,
      requestedCount: count,
    }
  }

  private buildPowerView(primaryMatched = 0): GuideView['power'] {
    const map = this.currentPowerMap()
    const points = powerPointViews(map, this.board, this.powerCorrections, this.power.side)
    const count = this.activePowerCount()
    const relationsByCell: GuideView['power']['relationsByCell'] = {}
    if (map.available) {
      for (const [cellId, rel] of map.relations) relationsByCell[cellId] = { ...rel }
    }
    const missingTight = Math.max(0, count - primaryMatched)
    let note = ''
    let conflictNote: string | null = null
    if (this.power.mode !== 'off') {
      const primaryPrefix = primaryMatched > 0
        ? `当前方案紧靠参考位置 ${primaryMatched} 人${count > primaryMatched ? `（本轮需 ${count} 人）` : ''}。`
        : ''
      if (!map.available) {
        note = this.power.mode === 'hard'
          ? '该教室暂无插座位置资料，无法确认必须紧靠参考位置的条件；请重新选择普通条件。'
          : '该教室暂无插座位置资料，已按普通条件选座；不猜测插座位置。'
      } else if (count <= 0 && this.needCount() > 0) {
        note = '本轮没有需要靠近电源的人。'
      } else if (this.power.mode === 'hard') {
        note = missingTight > 0
          ? `必须紧靠参考位置；当前方案还缺 ${missingTight} 处紧靠位置（附近席不算满足）。`
          : `${primaryPrefix}必须紧靠参考位置（图上关系，到场仍需确认能否使用）。`
      } else {
        note = missingTight > 0
          ? `${primaryPrefix}已优先靠近参考位置；当前方案还缺 ${missingTight} 处紧靠位置（不估计实际插孔容量）。`
          : `${primaryPrefix}靠近插座仅按图上参考位置优先；插孔是否空闲、是否通电与线长均未核实。`
      }
      if (this.askPowerCount) note = `到场进度变化后，还没坐好的人里有几位需要靠电源？${note ? ` ${note}` : ''}`
    }
    return {
      available: map.available,
      reason: map.reason,
      sourceNote: map.sourceNote,
      points,
      relationsByCell,
      demand: {
        mode: this.power.mode,
        count,
        side: this.power.side,
        assignment: this.power.assignment,
        askCount: this.askPowerCount,
      },
      matchedInPrimary: primaryMatched,
      missingTight,
      note,
      conflictNote,
      canConfirmPosition: this.sessionPowerPositionConsent,
      needsPositionConsent: this.questionState?.kind === 'ask_power',
    }
  }

  private pushPreferenceUndo(): void {
    this.preferenceUndoStack.push({
      prefs: { ...this.prefs },
      power: { ...this.power },
    })
    if (this.preferenceUndoStack.length > 12) this.preferenceUndoStack.shift()
  }

  private selectableSet(): Set<string> {
    const out = new Set<string>()
    if (!this.board) return out
    for (const cell of this.board.cells) {
      if (!isSelectable(cell)) continue
      if (this.avoidedCellIds.has(cell.id)) continue
      if (this.seatedCellIds.has(cell.id)) continue
      out.add(cell.id)
    }
    return out
  }

  private counts(): GuideView['counts'] {
    const cells = this.board?.cells ?? []
    const free = cells.filter((cell) => cell.displayState === 'FREE').length
    const available = cells.filter(isSelectable).length
    const pending = cells.filter(
      (cell) => cell.displayState === 'UNCONFIRMED' ||
        (cell.displayState === 'FREE' && typeof cell.restricted !== 'boolean'),
    ).length
    const selectable = this.selectableSet().size
    const need = this.needCount()
    return {
      free,
      available,
      pending,
      avoid: this.avoidedCellIds.size,
      seated: this.seatedCellIds.size,
      selectable,
      gap: Math.max(0, need - selectable),
    }
  }

  private planMeetsHardConstraints(plan: PlanRecord): boolean {
    if (!this.board) return false
    const cells = plan.cellIds.map((id) => this.board!.byId.get(id))
    if (cells.some((cell) => !cell)) return false
    if (this.prefs.regionLevel === 'hard' && this.prefs.region !== 'ANY') {
      if (!cells.every((cell) => regionMatches(this.prefs.region, cell!, this.board!))) return false
    }
    if (this.prefs.neighborBothEmpty && this.prefs.neighborLevel === 'hard') {
      if (!this.board.trustedAdjacency) {
        if (!this.prefs.allowNonAdjacent) return false
      } else if (plan.cellIds.length === 1 && !neighborInfo(this.board, plan.cellIds[0]!).bothEmpty) {
        return false
      }
    }
    if ((!this.prefs.allowSplit || this.prefs.splitForbidden) && plan.segmentCount > 1) return false
    if (this.power.mode !== 'off' && this.activePowerCount() > 0) {
      const powerConfig = this.powerSolveConfig()
      if (powerConfig) {
        const summary = powerSummaryFor(powerConfig, plan.cellIds)
        if (plan.powerRequired > 0 && summary.matched < plan.powerMatched) return false
        if (powerConfig.mode === 'hard' && summary.matched < powerConfig.requireCount) return false
      } else if (plan.powerMatched > 0 || this.power.mode === 'hard') {
        return false
      }
    }
    return true
  }

  private planStillValid(plan: PlanRecord | null): boolean {
    if (!plan || !this.board) return false
    if (plan.layoutVersion !== this.board.layoutVersion) return false
    const selectable = this.selectableSet()
    if (plan.cellIds.length !== this.needCount() || !plan.cellIds.every((id) => selectable.has(id))) return false
    if (!this.planMeetsHardConstraints(plan)) return false
    // 方案曾以“两侧邻座空闲”为依据时，邻座证据变化（未知/物占/有人）后必须复核失效。
    if (plan.neighborSatisfied && plan.cellIds.length === 1 && this.prefs.neighborBothEmpty) {
      const info = neighborInfo(this.board, plan.cellIds[0]!)
      if (!info.bothEmpty) return false
    }
    return true
  }

  private rebindPlan(plan: PlanRecord | null): PlanRecord | null {
    if (!plan || !this.board) return null
    const cells = plan.cellIds.map((id) => this.board!.byId.get(id))
    if (cells.some((cell) => !cell)) return null
    return {
      ...plan,
      seatKeys: cells.map((cell) => cell!.seatKey),
      layoutVersion: this.board.layoutVersion,
    }
  }

  private isSnapshotFresh(now: number): boolean {
    return this.latestCaptureMs !== null && Number.isFinite(this.latestCaptureMs) && now - this.latestCaptureMs <= 90_000
  }

  private clearNegotiationMemory(): void {
    this.splitDeclined = false
    this.crossRegionDeclined = false
    this.nonAdjacentDeclined = false
    this.compareWaitSignature = null
    this.adoptSplitWaitSignature = null
  }

  private constraintFingerprint(): string {
    return [
      this.prefs.region,
      this.prefs.regionLevel,
      this.prefs.neighborBothEmpty ? 1 : 0,
      this.prefs.neighborLevel,
      this.prefs.goalPriority,
      this.prefs.allowSplit ? 1 : this.prefs.splitForbidden ? -1 : 0,
      this.prefs.allowCrossRegion ? 1 : 0,
      this.prefs.allowNonAdjacent ? 1 : 0,
      this.groupSize,
      this.seatedCount,
      this.needCount(),
    ].join('|')
  }

  private compareFingerprint(): string {
    if (!this.planA || !this.planB) return ''
    return `${this.planA.signature}::${this.planB.signature}::${this.constraintFingerprint()}`
  }

  private adoptSplitFingerprint(): string {
    if (!this.primaryPlan) return ''
    return `${this.primaryPlan.signature}::${this.backupPlan?.signature ?? ''}::${this.constraintFingerprint()}`
  }

  private suspendForFreshness(reason: 'STALE' | 'NO_OBSERVATION', now: number): void {
    this.revision += 1
    if (this.adoptedPlan) this.anchorCellIds = [...this.adoptedPlan.cellIds]
    this.clearPlans()
    this.questionState = null
    this.suspendedReason = reason
    this.setState('SUSPENDED', now)
    this.explanation = reason === 'STALE'
      ? {
          title: '数据已超过 90 秒有效期',
          summary: '采集时间已超龄，已撤回方案；等待新的有效观测后恢复。',
          reasons: ['90 秒及以内仍有效，超过 90 秒立即失效'],
        }
      : {
          title: '暂无有效观测时间',
          summary: '当前快照缺少采集时间，无法确认座位是否新鲜；已撤回方案，等待新的有效观测。',
          reasons: [],
        }
    this.record('PERCEIVE', reason === 'STALE' ? '数据超龄，撤回方案' : '缺少有效观测时间', '等待新的有效观测。', 'warn', now)
  }

  private trimSeatedCells(): void {
    while (this.seatedCellIds.size > this.seatedCount) {
      const last = [...this.seatedCellIds].at(-1)
      if (!last) break
      this.seatedCellIds.delete(last)
    }
  }

  private clearComparison(): void {
    this.planA = null
    this.planB = null
    if (this.questionState?.kind === 'compare') this.questionState = null
  }

  private clearPlans(): void {
    this.clearWhatIf()
    this.lastVisiblePlans = []
    this.changedOrdinals.clear()
    this.proposals = { ...this.proposals, reseat: null, clarification: null }
    this.primaryPlan = null
    this.backupPlan = null
    this.clearComparison()
  }

  private clearTaskLocal(): void {
    this.avoidedCellIds.clear()
    this.seatedCellIds.clear()
    this.anchorCellIds = []
    this.nearCellId = null
    this.adoptedPlan = null
    this.clearPlans()
    this.questionState = null
    this.clearNegotiationMemory()
    this.powerCorrections.clear()
    this.proposals = emptyProposals()
    this.whatIf = null
    this.lastVisiblePlans = []
    this.lastPowerSide = null
    this.lastPowerPointId = null
    this.selectedCellId = null
    this.preferenceUndoStack = []
    this.memoryProposal = null
    this.askPowerCount = false
    this.sessionPowerPositionConsent = false
    this.pendingPowerText = null
    this.pendingPowerPatch = null
    this.clarification = null
  }

  private safeRecord(plan: SolvedPlan, now: number): PlanRecord {
    return { ...plan, revision: this.revision, layoutVersion: this.board?.layoutVersion ?? 0, createdAt: now }
  }

  private updateExplanationFromSolve(result: ReturnType<typeof solveGuide>): void {
    const need = this.needCount()
    const counts = this.counts()
    const regionText = regionLabel(this.prefs.region)
    if (result.kind === 'compare' && result.planA && result.planB) {
      const a = result.planA
      const b = result.planB
      const compareKind = result.compareKind ?? 'region_vs_neighbor'
      if (compareKind === 'region_vs_connect') {
        this.explanation = {
          title: `${regionText}没有${need}连座，其他区域有${need}连座`,
          summary: `${regionText}可以坐${a.segments.map((item) => item.length).join('+')}（${a.segmentCount} 段），但同一排坐不下 ${need} 人；${b.regionText}有 ${need} 个连座。更想留在${regionText}，还是坐在一起？`,
          reasons: [
            `方案 A：${regionText}，${a.segments.map((item) => item.length).join('+')}（采用即授权本次分排）`,
            `方案 B：${b.regionText}，同排连续 ${b.cellIds.length} 席（先预览，同意本次跨区后才采用）`,
            '两案来自同一份座位数据，确认前均不采用',
          ],
          compareNote: `地图来源：${this.board?.capabilityText ?? '等待数据'}`,
        }
        return
      }
      if (compareKind === 'power_vs_connect' || compareKind === 'power_vs_region') {
        const aLabel = compareKind === 'power_vs_region' ? `留在${regionText}` : '靠近电源优先'
        const bLabel = compareKind === 'power_vs_region' ? '靠近插座参考位置' : '优先坐在一起'
        const powerSummary = compareKind === 'power_vs_connect'
          ? `坐在一起时，${b.powerNote || '紧靠参考位置的人数较少'}；分 ${a.segmentCount} 段安排时，${a.powerNote || '可以覆盖两端参考位置'}。`
          : `方案 A（${aLabel}）：${a.powerNote || `${a.segmentCount > 1 ? `分 ${a.segmentCount} 段` : '同排连续'}，${a.cellIds.length} 席`}。方案 B（${bLabel}）：${b.powerNote || `${b.segmentCount > 1 ? `分 ${b.segmentCount} 段` : '同排连续'}，${b.cellIds.length} 席`}。`
        this.explanation = {
          title: compareKind === 'power_vs_region' ? `${regionText}与靠近插座不能同时满足` : '坐在一起，还是让需要的人靠近插座？',
          summary: `${powerSummary}两案来自同一份快照，确认前不采用；参考位置只表示图上关系，不承诺有两个空插孔。`,
          reasons: [
            `方案 A：${a.regionText}，${a.segments.map((item) => item.length).join('+')}，${a.powerNote || '未标注电源条件'}`,
            `方案 B：${b.regionText}，${b.segments.map((item) => item.length).join('+')}，${b.powerNote || '未标注电源条件'}`,
            '插座位置只是图上参考关系，是否空闲、通电与线长需到场确认',
          ],
          compareNote: `地图来源：${this.board?.capabilityText ?? '等待数据'}`,
        }
        return
      }
      const regionCount = this.board
        ? [...this.selectableSet()].filter((id) => regionMatches(this.prefs.region, this.board!.byId.get(id)!, this.board!)).length
        : 0
      const neighborCount = this.board
        ? [...this.selectableSet()].filter((id) => neighborInfo(this.board!, id).bothEmpty).length
        : 0
      const aZone = friendlyRegion(this.prefs.region)
      const bRegion = this.board ? this.board.byId.get(b.cellIds[0]!) : undefined
      const bLabel = bRegion && this.board ? friendlyRegion(dominantRegionOf(this.board, bRegion)) : b.regionText
      this.explanation = {
        title: `需要取舍：${aZone}还是邻座条件？`,
        summary: `${aZone}有 ${regionCount} 个可用空位，但都未满足“旁边没人”；${bLabel}有 ${neighborCount} 个满足两侧邻座空闲的位置。你更想留在${aZone}，还是更在意旁边没人？`,
        reasons: [
          `共确认可用 ${counts.available} 席，待确认 ${counts.pending} 席，本次需要 ${need} 席`,
          `方案 A：${aZone}，${a.neighborSummary}，${a.segmentCount === 1 ? '单座' : `${a.segmentCount} 段`}`,
          `方案 B：${b.regionText}，${b.neighborSummary}`,
          '地图同时标出 A、B 两种取舍；选择后按你的取舍重排，确认前不会采用',
        ],
        compareNote: `地图来源：${this.board?.capabilityText ?? '等待数据'}`,
      }
      return
    }
    if (result.kind === 'ask_cross_region') {
      this.explanation = {
        title: `${regionText}暂无可行方案，是否换区域？`,
        summary: `${regionText}当前没有满足条件的${need} 席方案，其他区域有可行位置。你可以同意改到附近合规座位，或保持等待。`,
        reasons: [
          `本次需要 ${need} 席，当前可选 ${counts.selectable} 席，待确认 ${counts.pending} 席`,
          `如果不想跨区，我会在${regionText}有新的可用座位时再评估，不会自行改变人数或区域`,
        ],
      }
      return
    }
    if (result.kind === 'ask_split') {
      this.explanation = {
        title: '需要确认是否允许分排',
        summary: `当前没有足够的同排连续座位；允许分排后可以安排为 ${result.primary ? segmentsLabel(result.primary) : `${need} 席`}。`,
        reasons: [
          `本次需要 ${need} 席，可选 ${counts.selectable} 席`,
          result.primary ? `分排方案：${result.primary.regionText}，${segmentsLabel(result.primary)}` : '',
          '只有你确认分排后才会采用；拒绝后不会在无关变化时重复询问',
        ].filter(Boolean),
      }
      return
    }
    if (result.kind === 'ask_non_adjacent') {
      this.explanation = {
        title: '普通坐标地图：暂不能确认相邻连座',
        summary: `当前地图缺少可信邻接模板；可以只按区域和图上相对位置找足 ${need} 席，但不保证同排相邻。是否继续？`,
        reasons: [
          `可选 ${counts.selectable} 席，待确认 ${counts.pending} 席`,
          '不会按屏幕像素距离或数组顺序猜相邻关系',
        ],
      }
      return
    }
    if (result.kind === 'plans' && result.primary) {
      const plan = result.primary
      if (!this.board?.trustedAdjacency && need > 1) {
        this.explanation = {
          title: `推荐方案：按区域安排 ${need} 席（不保证相邻）`,
          summary: `当前地图缺少可信邻接关系；已按你的同意只按区域和图上相对位置找足 ${need} 席，不保证同排相邻。`,
          reasons: [
            `可用 ${counts.available} 席，待确认 ${counts.pending} 席，本次需要 ${need} 席`,
            `方案位于${plan.regionText}，按区域与图上相对位置选择`,
            '邻接依据：普通坐标地图，不保证相邻；不会按像素距离或数组顺序猜连座',
          ],
          compareNote: result.backup ? `同时保留备选：${result.backup.regionText}。` : undefined,
          memoryNote: this.prefs.remember ? '下次沿用已确认的偏好，本轮修改仅本次有效' : undefined,
        }
        return
      }
      const powerTitle = plan.powerRequired > 0
        ? (plan.powerMatched >= plan.powerRequired ? '（靠近插座参考位置）' : `（还缺 ${plan.powerRequired - plan.powerMatched} 处紧靠位置）`)
        : ''
      const title = plan.segmentCount > 1
        ? `需要确认：分排方案 ${segmentsLabel(plan)}${powerTitle}`
        : need === 1
          ? `推荐方案：${plan.regionText}${plan.neighborSatisfied ? '（两侧邻座空闲）' : ''}${powerTitle}`
          : `推荐方案：同排连续 ${need} 席${powerTitle}`
      const summary = need === 1
        ? `首选位于${plan.regionText}，${plan.neighborSummary}。${result.backup ? `备选位于${result.backup.regionText}。` : '当前只有这一个合格位置。'}`
        : plan.segmentCount > 1
          ? `当前没有长度为 ${need} 的单排连续座，可分 ${plan.segmentCount} 段安排为 ${segmentsLabel(plan)}；确认前仅作为备选展示。`
          : `首选为同排连续 ${need} 席，位于${plan.regionText}，共 ${plan.segmentCount} 段。`
      const reasons: string[] = [
        `可用 ${counts.available} 席，待确认 ${counts.pending} 席，本次需要 ${need} 席`,
        `方案位于${plan.regionText}，${plan.segmentCount} 段${plan.overlap > 0 ? `，保留原方案 ${plan.overlap} 席` : ''}`,
        need === 1 ? `邻座判断：${plan.neighborSummary}` : `邻接依据：${this.board?.capabilityText ?? '等待数据'}`,
      ]
      if (plan.powerRequired > 0) {
        reasons.push(plan.powerNote)
        if (plan.powerNearCount > 0) reasons.push(`附近席 ${plan.powerNearCount} 席仅作次级参考，不当作第二个独立电源`)
        reasons.push('插座参考位置只表示图上相对关系，实际是否空闲、通电和线长需到场确认')
      }
      if (!plan.regionMatches && this.prefs.region !== 'ANY') {
        reasons.push(`已按你的同意跨出原偏好区域（${regionLabel(this.prefs.region)}），按图上距离优先选择附近合规位置`)
      }
      if (result.regionRelaxed && plan.regionMatches === false) {
        reasons.push('原偏好区域无解，已改在其他区域寻找')
      }
      if (plan.segmentCount > 1) reasons.push('分排方案需你确认后才采用')
      this.explanation = {
        title,
        summary,
        reasons,
        compareNote: result.backup
          ? `同时保留备选：${result.backup.regionText}（${result.backup.segmentCount} 段）。`
          : undefined,
        memoryNote: this.prefs.remember ? '下次沿用已确认的偏好，本轮修改仅本次有效' : undefined,
      }
      return
    }
    // wait
    const waitReason = result.waitReason
    if (waitReason === 'GAP_TOO_LARGE') {
      this.explanation = {
        title: `当前可用空位不足，还缺 ${Math.max(0, counts.gap)} 席`,
        summary: `本次需要 ${need} 席；当前可确认可用 ${counts.selectable} 席，待确认 ${counts.pending} 席，不能自行减少人数当作已完成。`,
        reasons: ['可以等待新数据、调整人数或偏好，或返回重新选择教室'],
      }
    } else if (waitReason === 'HARD_REGION_EMPTY') {
      this.explanation = {
        title: `${regionText}暂时没有可行方案`,
        summary: `你要求只能在${regionText}，该区域当前没有满足条件的 ${need} 席；不会自行跨区推荐或减小人数。`,
        reasons: ['可以修改区域优先级为“尽量”，或等待该区域出现新空位'],
      }
    } else if (waitReason === 'HARD_NEIGHBOR_EMPTY') {
      this.explanation = {
        title: '暂时没有满足硬性邻座条件的位置',
        summary: '你要求旁边必须没人，当前没有两侧邻座都确认空闲的可用座位；不会放宽硬条件。',
        reasons: ['可以改为“尽量旁边没人”，或等待新的观测'],
      }
    } else if (waitReason === 'HARD_POWER_EMPTY') {
      this.explanation = {
        title: '暂时没有满足“必须紧靠插座参考位置”的方案',
        summary: `你要求 ${this.activePowerCount()} 人必须紧靠参考位置，当前可选座位中无法满足；附近席不能冒充满足，也不会放宽硬条件。`,
        reasons: ['可以改为“尽量靠近插座”，或等待参考座位空出；插座位置只是图上参考，实际可用性需到场确认'],
      }
    } else if (waitReason === 'NO_POWER_DATA') {
      this.explanation = {
        title: '该教室暂无插座位置资料',
        summary: '当前布局没有已配置且匹配的插座参考位置；硬性要求必须紧靠参考位置时无法规划，也不会按图边缘或三等分猜测。',
        reasons: ['可以改为普通选座条件，或等待现场核对资料'],
      }
    } else if (waitReason === 'NEED_POWER_POSITION_CONSENT') {
      this.explanation = {
        title: '缺少实时插孔与通电数据',
        summary: '可以先按图上靠近插座的位置找，到场再确认吗？',
        reasons: ['图上参考位置只表示空间关系，不能证明插孔空闲、通电或线够长'],
      }
    } else if (waitReason === 'NEED_NEIGHBOR_RELAX') {
      this.explanation = {
        title: '缺少可信邻接模板，暂不能判断邻座',
        summary: '当前地图只提供坐标；如果“旁边没人”是硬条件，需要你同意只按区域寻找，或者改为尽量旁边没人。',
        reasons: ['不会把图上距离当作实际相邻或安静程度'],
      }
    } else if (waitReason === 'PENDING_CONFIRMATION') {
      this.explanation = {
        title: '仍有座位待确认',
        summary: `当前可确认可用 ${counts.selectable} 席，另有 ${counts.pending} 席暂未确认；等数据恢复后再评估。`,
        reasons: ['待确认不代表空闲，也不会被当作 0 席直接判定无解'],
      }
    } else if (this.power.mode !== 'off' && this.activePowerCount() > 0) {
      const powerCount = this.activePowerCount()
      const tightAvailable = this.currentPowerMap().available
        ? this.currentPowerMap().points
          .filter((point) => this.power.side === 'ANY' || point.side === this.power.side)
          .filter((point) => !this.powerCorrections.has(point.id))
          .filter((point) => this.selectableSet().has(point.frontCellId)).length
        : 0
      this.explanation = {
        title: '当前没有满足插座靠近条件的完整方案',
        summary: `本轮有 ${powerCount} 人希望靠近插座参考位置，当前可用的紧靠参考座 ${tightAvailable} 处，可选 ${counts.selectable} 席；不会编造插孔或放宽硬条件。`,
        reasons: [
          '可以选择等待新空位、改为“尽量靠近”、取消本轮充电条件，或调整同行人数/区域后再试',
          '参考位置只表示图上关系，不代表插孔空闲、通电或线够长',
        ],
      }
    } else {
      this.explanation = {
        title: '暂时没有合适的方案',
        summary: `本次需要 ${need} 席；当前可确认可用 ${counts.selectable} 席，等待座位或条件变化后重新评估。`,
        reasons: ['不会提出无效问题，也不会自行放宽权限、时效或安全限制'],
      }
    }
  }

  private recompute(cause: string, now = this.now()): void {
    if (!this.board) return
    if (['IDLE', 'SUSPENDED', 'LAYOUT_UNSUPPORTED', 'ENDED', 'SEATED'].includes(this.state)) return
    if (this.questionState?.kind === 'ask_power' && this.pendingPowerPatch) return
    const need = this.needCount()
    if (need === 0) {
      this.primaryPlan = null
      this.backupPlan = null
      this.clearComparison()
      this.questionState = null
      this.adoptedPlan = null
      this.setState('SEATED', now)
      this.explanation = {
        title: '全员已坐好，引导已结束',
        summary: '当前人数已全部确认坐好，选座引导结束；你仍可查看本人工单进度或发起有人要换座。',
        reasons: [],
      }
      this.record('ACT', '结束选座引导', '所需席数为 0，停止自动推荐与重排。', 'good', now)
      return
    }

    if (['config', 'group', 'seated', 'preference'].includes(cause)) {
      this.clearNegotiationMemory()
    }

    // 失效方案撤回并保全旧位置作为保留参考
    if (this.adoptedPlan && cause !== 'config') {
      const rebound = this.rebindPlan(this.adoptedPlan)
      if (rebound && this.planStillValid(rebound)) {
        this.adoptedPlan = rebound
        this.primaryPlan = rebound
        this.backupPlan = this.planStillValid(this.rebindPlan(this.backupPlan)) ? this.rebindPlan(this.backupPlan) : null
        this.clearComparison()
        this.questionState = null
        this.setState('ACTIVE', now)
        this.record('CHECK', '已采用方案仍然有效', `原方案 ${this.adoptedPlan.cellIds.length} 席仍满足当前条件，保持不变。`, 'neutral', now)
        return
      }
      this.anchorCellIds = [...this.adoptedPlan.cellIds]
      this.adoptedPlan = null
      this.record('CHECK', '已采用方案失效，已撤回', '已撤下不再合规的旧方案，并以原位置为保留参考重新求解。', 'warn', now)
    } else if (this.adoptedPlan && cause === 'config') {
      this.anchorCellIds = [...this.adoptedPlan.cellIds]
      this.adoptedPlan = null
    }

    if (this.primaryPlan && !this.planStillValid(this.rebindPlan(this.primaryPlan))) {
      this.primaryPlan = null
    }
    if (this.backupPlan && !this.planStillValid(this.rebindPlan(this.backupPlan))) {
      const old = this.backupPlan
      this.backupPlan = null
      if (this.state === 'COMPARING' || old) {
        this.record('CHECK', '备选方案已变化', '原备选不再满足当前座位状态，已从候选中移除。', 'warn', now)
      }
    }
    if (this.planA && !this.planStillValid(this.rebindPlan(this.planA))) this.planA = null
    if (this.planB && !this.planStillValid(this.rebindPlan(this.planB))) this.planB = null
    if (this.planA && this.planB) {
      // 比较阶段方案仍有效时按最新临时键重绑；若新快照已同时满足两项偏好，则退出比较直接重算首选。
      this.planA = this.rebindPlan(this.planA)
      this.planB = this.rebindPlan(this.planB)
      const bothSatisfied = this.prefs.region !== 'ANY' && this.prefs.neighborBothEmpty
        ? [...this.selectableSet()].some((id) => {
          const cell = this.board!.byId.get(id)!
          return regionMatches(this.prefs.region, cell, this.board!) && neighborInfo(this.board!, id).bothEmpty
        })
        : false
      if (!bothSatisfied) {
        this.setState('COMPARING', now)
        return
      }
    }
    this.clearComparison()

    if (['config', 'group', 'seated', 'preference'].includes(cause)) {
      this.questionState = null
    }

    const selectable = this.selectableSet()
    const counts = this.counts()
    if (this.avoidedCellIds.size > 0 && this.prefs.regionLevel === 'soft' && this.prefs.region !== 'ANY' && this.crossRegionDeclined) {
      // 学生已拒绝跨区：只在原区域内评估，等待新变化
      const regionIds = [...selectable].filter((id) => regionMatches(this.prefs.region, this.board!.byId.get(id)!, this.board!))
      if (regionIds.length === 0) {
        this.setState('WAITING', now)
        this.clearPlans()
        this.questionState = null
        this.explanation = {
          title: `${regionLabel(this.prefs.region)}暂时没有可用方案`,
          summary: `你已拒绝跨区，${regionLabel(this.prefs.region)}当前没有满足条件的座位；我会保持等待，不改变人数或区域。`,
          reasons: [`当前可选 ${counts.selectable} 席，待确认 ${counts.pending} 席`],
        }
        return
      }
    }

    const powerMap = this.currentPowerMap()
    let powerConfig = this.powerSolveConfig(powerMap)
    let powerExtraNote = ''
    const powerCount = this.activePowerCount()
    if (this.power.mode !== 'off' && powerCount > 0) {
      if (!powerMap.available) {
        if (this.power.mode === 'hard') {
          this.primaryPlan = null
          this.backupPlan = null
          this.clearComparison()
          this.questionState = null
          this.setState('WAITING', now)
          this.updateExplanationFromSolve({
            kind: 'wait', primary: null, backup: null, planA: null, planB: null,
            waitReason: 'NO_POWER_DATA', gap: 0, regionRelaxed: false,
          })
          this.lastVisiblePlans = []
          return
        }
        powerConfig = null
        powerExtraNote = '该教室暂无插座位置资料，已按普通条件给出方案。'
      } else if (!powerConfig) {
        if (this.power.mode === 'hard') {
          this.primaryPlan = null
          this.backupPlan = null
          this.clearComparison()
          this.questionState = null
          this.setState('WAITING', now)
          this.updateExplanationFromSolve({
            kind: 'wait', primary: null, backup: null, planA: null, planB: null,
            waitReason: 'HARD_POWER_EMPTY', gap: 0, regionRelaxed: false,
          })
          this.lastVisiblePlans = []
          return
        }
        powerExtraNote = '本轮参考点已被现场纠正或当前没有可用参考点，已按普通条件给出方案。'
      }
    }

    const result = solveGuide({
      board: this.board,
      selectable,
      pendingCount: counts.pending,
      need,
      preferences: this.prefs,
      anchors: this.anchorCellIds,
      nearCellId: this.nearCellId,
      power: powerConfig,
    })
    this.primaryPlan = result.primary ? this.safeRecord(result.primary, now) : null
    this.backupPlan = result.backup ? this.safeRecord(result.backup, now) : null
    this.planA = result.planA ? this.safeRecord(result.planA, now) : null
    this.planB = result.planB ? this.safeRecord(result.planB, now) : null
    this.updateExplanationFromSolve(result)
    if (powerExtraNote) {
      this.explanation = {
        ...this.explanation,
        summary: `${this.explanation.summary} ${powerExtraNote}`,
        reasons: [...this.explanation.reasons, powerExtraNote],
      }
    }

    const isAdoptSplitCase = result.kind === 'plans' && Boolean(result.primary) &&
      result.primary!.segmentCount > 1 && !this.adoptedPlan && this.board?.trustedAdjacency !== false
    if (result.kind !== 'compare') this.compareWaitSignature = null
    if (!isAdoptSplitCase) this.adoptSplitWaitSignature = null
    switch (result.kind) {
      case 'compare': {
        const fingerprint = this.compareFingerprint()
        if (this.compareWaitSignature && fingerprint === this.compareWaitSignature) {
          this.primaryPlan = null
          this.backupPlan = null
          this.planA = null
          this.planB = null
          this.questionState = null
          this.setState('WAITING', now)
          this.explanation = {
            title: '已选择等一等',
            summary: '已记住本轮取舍；候选、约束或可行性发生实质变化时再重新评估，不会在无关变化时重复追问。',
            reasons: [],
          }
          break
        }
        this.compareWaitSignature = null
        this.lastComparisonRevision = this.revision
        const compareKind = result.compareKind ?? 'region_vs_neighbor'
        if (compareKind === 'region_vs_connect') {
          const a = result.planA!
          const bLabel = result.planB && this.board ? friendlyRegion(dominantRegionOf(this.board, this.board.byId.get(result.planB.cellIds[0]!)!)) : '另一侧'
          this.questionState = {
            kind: 'compare',
            compareKind,
            options: [
              { id: 'choose_a', label: `采用${regionLabel(this.prefs.region)}分${a.segmentCount}排` },
              { id: 'choose_b', label: `先看${bLabel}连座` },
              { id: 'wait', label: '等一等' },
            ],
          }
        } else if (compareKind === 'power_vs_connect' || compareKind === 'power_vs_region') {
          this.questionState = {
            kind: 'compare',
            compareKind,
            options: [
              { id: 'choose_a', label: compareKind === 'power_vs_region' ? `留在${friendlyRegion(this.prefs.region)}` : '采用靠近电源方案' },
              { id: 'choose_b', label: compareKind === 'power_vs_region' ? '采用靠近插座方案' : '采用坐一起方案' },
              { id: 'wait', label: '等一等' },
            ],
          }
        } else {
          this.questionState = {
            kind: 'compare',
            options: [
              { id: 'choose_a', label: `留在${friendlyRegion(this.prefs.region)}` },
              {
                id: 'choose_b',
                label: `看看${result.planB && this.board ? friendlyRegion(dominantRegionOf(this.board, this.board.byId.get(result.planB.cellIds[0]!)!)) : result.planB?.regionText ?? '另一方案'}`,
              },
              { id: 'wait', label: '等一等' },
            ],
          }
        }
        this.setState('COMPARING', now)
        this.record('DECIDE', '两种偏好无法同时满足，提出取舍', this.explanation.summary, 'warn', now)
        break
      }
      case 'ask_cross_region':
        if (this.crossRegionDeclined) {
            this.primaryPlan = null
          this.backupPlan = null
          this.setState('WAITING', now)
          this.questionState = null
        } else {
          this.questionState = {
            kind: 'ask_cross_region',
            options: [
              { id: 'allow_cross_region', label: '可以改到其他区域' },
              { id: 'refuse_cross_region', label: '留在当前区域等待' },
            ],
          }
          this.primaryPlan = null
          this.backupPlan = null
          this.setState('NEGOTIATING', now)
          this.record('DECIDE', '偏好区域无解，询问是否跨区', this.explanation.summary, 'warn', now)
        }
        break
      case 'ask_split':
        if (this.splitDeclined) {
          this.primaryPlan = null
          this.backupPlan = null
          this.questionState = null
          this.setState('WAITING', now)
          this.explanation = {
            title: '已尊重“不拆分”选择',
            summary: '当前只有拆分方案；你会保持等待，无关座位变化不会重复询问。',
            reasons: [],
          }
        } else {
          this.questionState = {
            kind: 'ask_split',
            options: [
              { id: 'allow_split', label: '允许分排安排' },
              { id: 'wait', label: '暂不拆分，等一等' },
            ],
          }
          this.setState('NEGOTIATING', now)
          this.record('DECIDE', '需要确认是否允许分排', this.explanation.summary, 'warn', now)
        }
        break
      case 'ask_non_adjacent':
        if (this.nonAdjacentDeclined) {
          this.setState('WAITING', now)
          this.questionState = null
        } else {
          this.questionState = {
            kind: 'ask_non_adjacent',
            options: [
              { id: 'allow_non_adjacent', label: '按区域找足席位，不保证相邻' },
              { id: 'wait', label: '等一等' },
            ],
          }
          this.setState('NEGOTIATING', now)
          this.record('DECIDE', '普通地图缺少邻接模板，询问是否仅按区域安排', this.explanation.summary, 'warn', now)
        }
        break
      case 'plans':
        if (result.primary) {
          if (isAdoptSplitCase) {
            const fingerprint = this.adoptSplitFingerprint()
            if (this.adoptSplitWaitSignature && fingerprint === this.adoptSplitWaitSignature) {
              this.primaryPlan = null
              this.backupPlan = null
              this.questionState = null
              this.setState('WAITING', now)
              this.explanation = {
                title: '已选择等一等',
                summary: '已记住本轮选择；候选、约束或可行性发生实质变化时再重新评估，不会在无关变化时重复追问。',
                reasons: [],
              }
              break
            }
            this.adoptSplitWaitSignature = null
            this.questionState = {
              kind: 'adopt_split',
              options: [
                { id: 'adopt_split', label: '采用这个分排方案' },
                { id: 'wait', label: '等一等' },
              ],
            }
            this.setState('NEGOTIATING', now)
            this.record('DECIDE', `提出分排方案 ${segmentsLabel(result.primary)}`, this.explanation.summary, 'warn', now)
          } else {
            this.adoptSplitWaitSignature = null
            this.questionState = null
            this.setState('ACTIVE', now)
            this.record('DECIDE', result.primary.segmentCount > 1 ? `确认分排方案 ${segmentsLabel(result.primary)}` : `找到 ${need} 席方案`, this.explanation.summary, 'good', now)
          }
        } else {
          this.questionState = null
          this.setState('WAITING', now)
        }
        break
      case 'wait':
      default:
        this.questionState = null
        this.setState('WAITING', now)
        this.record('ACT', '暂时没有可行方案', this.explanation.summary, 'neutral', now)
        break
    }
    this.captureVisiblePlans(['snapshot', 'seats_changed', 'restriction', 'invalid'].includes(cause))
    const planForLog = this.planA ?? this.primaryPlan
    if (result.kind === 'compare' && this.planA && this.planB) {
      this.recordDecision(
        'CANDIDATE',
        '已比较',
        '给出两张取舍卡片',
        `${result.planA!.cellIds.length} 席 vs ${result.planB!.cellIds.length} 席；${this.explanation.title}`,
        'waiting',
        now,
        `cmp:${result.compareKind ?? 'r'}:${result.planA!.signature}:${result.planB!.signature}`,
      )
    } else if (planForLog) {
      this.recordDecision(
        'CANDIDATE',
        '已计算',
        this.state === 'NEGOTIATING' ? '方案待确认' : this.state === 'ACTIVE' ? '方案可用' : '方案等待',
        `${planForLog.regionText} · ${planForLog.segmentCount > 1 ? `分 ${planForLog.segmentCount} 段` : '同排连续'} · ${planForLog.cellIds.length} 席${planForLog.powerRequired > 0 ? ` · ${planForLog.powerNote}` : ''}`,
        this.state === 'ACTIVE' ? 'info' : 'waiting',
        now,
        `plan:${this.state}:${planForLog.signature}:${this.revision}`,
      )
    } else if (result.kind === 'wait') {
      this.recordDecision('RESULT', '等待', this.explanation.title, this.explanation.summary, 'waiting', now, `wait:${result.waitReason}:${this.revision}`)
    }
  }

  private captureVisiblePlans(fromObservation = false): void {
    const list: typeof this.lastVisiblePlans = []
    if (this.state === 'COMPARING' && this.planA && this.planB) {
      list.push({ signature: this.planA.signature, role: 'A', label: '方案 A', cellIds: [...this.planA.cellIds] })
      list.push({ signature: this.planB.signature, role: 'B', label: '方案 B', cellIds: [...this.planB.cellIds] })
    } else if (this.state === 'ACTIVE' || this.state === 'NEGOTIATING') {
      if (this.adoptedPlan) list.push({ signature: this.adoptedPlan.signature, role: 'PRIMARY', label: '已采用方案', cellIds: [...this.adoptedPlan.cellIds] })
      else if (this.primaryPlan) list.push({ signature: this.primaryPlan.signature, role: 'PRIMARY', label: '首选方案', cellIds: [...this.primaryPlan.cellIds] })
      if (this.backupPlan) list.push({ signature: this.backupPlan.signature, role: 'BACKUP', label: '备选方案', cellIds: [...this.backupPlan.cellIds] })
    }
    if (!fromObservation) this.changedOrdinals.clear()
    else this.lastVisiblePlans.forEach((previous, index) => {
      if (previous.signature !== list[index]?.signature) this.changedOrdinals.add(index)
    })
    this.lastVisiblePlans = list
  }

  onSnapshot(input: GuideSnapshotInput, now = this.now()): boolean {
    if (this.state === 'ENDED') return false
    this.clearWhatIf()
    this.lastSnapshotInput = { ...input, seats: input.seats.map((seat) => ({ ...seat })) }
    const previousVersion = this.lastBoundVersion
    let layoutChanged = previousVersion !== null && previousVersion !== input.layoutVersion
    this.revision += 1
    this.lastBoundVersion = input.layoutVersion
    this.latestCaptureTime = input.latestCaptureTime
    this.latestCaptureMs = input.latestCaptureTime ? Date.parse(input.latestCaptureTime) : null
    if (layoutChanged) this.clearTaskLocal()
    try {
      const board = bindGuideBoard(this.roomId, input, this.templates)
      // 重连时教室和版本号可能不变。几何变更后，旧避开项、引导与报修提案不得移到新图。
      if (!layoutChanged && this.lastTemplateSource !== undefined && board.templateSource !== this.lastTemplateSource) {
        this.clearTaskLocal()
        layoutChanged = true
      }
      this.lastTemplateSource = board.templateSource
      if (board.cells.length === 0) {
        this.board = null
        this.mappingError = null
        this.setState('IDLE', now)
        this.clearPlans()
        return true
      }
      if (this.latestCaptureMs === null || !Number.isFinite(this.latestCaptureMs)) {
        this.board = null
        this.mappingError = null
        this.suspendedReason = 'NO_OBSERVATION'
        this.clearPlans()
        this.setState('SUSPENDED', now)
        this.explanation = {
          title: '暂无有效观测时间',
          summary: '当前快照缺少采集时间，无法确认座位是否新鲜；已撤回方案，等待新的有效观测。',
          reasons: [],
        }
        return true
      }
      if (now - this.latestCaptureMs > 90_000) {
        this.board = board
        this.suspendedReason = 'STALE'
        this.clearPlans()
        this.setState('SUSPENDED', now)
        this.explanation = {
          title: '数据已超过 90 秒有效期',
          summary: '采集时间超过 90 秒，已撤回方案；等待新的有效快照后再恢复。',
          reasons: ['90 秒及以内仍有效，超过 90 秒立即失效'],
        }
        return true
      }
      this.board = board
      this.mappingError = null
      this.suspendedReason = null
      if (this.state === 'SEATED') {
        this.clearPlans()
        this.questionState = null
        return true
      }
      this.record('PERCEIVE', layoutChanged ? `重新绑定布局 v${input.layoutVersion}` : '收到有效座位快照', `${board.capabilityText}，共 ${board.cells.length} 座`, 'neutral', now)
      if (this.state === 'IDLE' || this.state === 'SUSPENDED') {
        this.lastComparisonRevision = null
        this.setState('ACTIVE', now)
      }
      this.recompute('snapshot', now)
      return true
    } catch (error) {
      this.mappingError = error instanceof Error ? error.message : '坐标或临时键校验失败'
      this.board = null
      this.clearPlans()
      this.adoptedPlan = null
      this.questionState = null
      this.setState('LAYOUT_UNSUPPORTED', now)
      this.explanation = {
        title: '当前座位数据无法完成安全规划',
        summary: `${this.mappingError}。普通座位图仍可查看；请刷新或重新选择教室。`,
        reasons: ['不会按坐标顺序或数组顺序猜测相邻关系'],
      }
      this.record('CHECK', '座位映射校验未通过', this.mappingError, 'danger', now)
      return false
    }
  }

  onSeatsChanged(input: GuideSnapshotInput, cause: 'state' | 'invalid' | 'restriction' = 'state', now = this.now()): boolean {
    if (this.state === 'ENDED') return false
    if (this.state === 'SUSPENDED' && this.suspendedReason === 'STREAM_LOST') return false
    if (!this.board || input.layoutVersion !== this.board.layoutVersion) return false
    this.clearWhatIf()
    this.lastSnapshotInput = { ...input, seats: input.seats.map((seat) => ({ ...seat })) }
    try {
      const board = bindGuideBoard(this.roomId, input, this.templates)
      if (board.templateSource !== this.board.templateSource) {
        this.clearTaskLocal()
        throw new Error('推送的座位布局已变化，请刷新座位图')
      }
      this.board = board
      this.latestCaptureTime = input.latestCaptureTime
      this.latestCaptureMs = input.latestCaptureTime ? Date.parse(input.latestCaptureTime) : null
      if (this.latestCaptureMs === null || !Number.isFinite(this.latestCaptureMs)) {
        this.revision += 1
        this.suspendedReason = 'NO_OBSERVATION'
        this.clearPlans()
        this.questionState = null
        this.setState('SUSPENDED', now)
        this.explanation = {
          title: '暂无有效观测时间',
          summary: '推送快照缺少采集时间，无法确认座位是否新鲜；已撤回方案，等待新的有效观测。',
          reasons: [],
        }
        return true
      }
      if (now - this.latestCaptureMs > 90_000) {
        this.revision += 1
        this.suspendedReason = 'STALE'
        this.clearPlans()
        this.questionState = null
        this.setState('SUSPENDED', now)
        this.explanation = {
          title: '数据已超过 90 秒有效期',
          summary: '推送的采集时间已超龄，已撤回方案并等待新数据。',
          reasons: [],
        }
        return true
      }
      this.revision += 1
      this.whatIf = null
      if (this.state === 'SEATED') {
        this.clearPlans()
        this.questionState = null
        this.suspendedReason = null
        return true
      }
      if (this.state === 'SUSPENDED') {
        this.suspendedReason = null
        this.setState('ACTIVE', now)
      }
      const before = this.state
      if (this.planA && this.planB) {
        this.planA = this.planStillValid(this.rebindPlan(this.planA)) ? this.rebindPlan(this.planA) : null
        this.planB = this.planStillValid(this.rebindPlan(this.planB)) ? this.rebindPlan(this.planB) : null
        if (!this.planA || !this.planB) {
          this.record('CHECK', '备选方案已变化', '比较阶段有方案不再可用，已按最新状态重新评估。', 'warn', now)
          this.clearComparison()
          this.lastComparisonRevision = null
        }
      }
      this.recompute(cause === 'state' ? 'seats_changed' : cause, now)
      if (before === 'COMPARING' && this.state === 'ACTIVE' && this.primaryPlan) {
        this.record('CHECK', '保留仍有效的方案', '原方案仍可用，已更新候选并请确认最新变化。', 'neutral', now)
      }
      return true
    } catch (error) {
      this.mappingError = error instanceof Error ? error.message : '推送数据校验失败'
      this.board = null
      this.clearPlans()
      this.questionState = null
      this.setState('LAYOUT_UNSUPPORTED', now)
      return false
    }
  }

  onStreamLost(now = this.now()): boolean {
    if (['ENDED', 'LAYOUT_UNSUPPORTED'].includes(this.state)) return false
    if (this.state === 'SUSPENDED' && this.suspendedReason === 'STREAM_LOST') return false
    this.revision += 1
    if (this.adoptedPlan) this.anchorCellIds = [...this.adoptedPlan.cellIds]
    this.clearPlans()
    this.questionState = null
    this.suspendedReason = 'STREAM_LOST'
    this.setState('SUSPENDED', now)
    this.explanation = {
      title: '实时连接中断，已撤回方案',
      summary: '连接恢复并重新取得有效快照后会重新评估；本次避开与已坐好信息会保留。',
      reasons: [],
    }
    this.record('PERCEIVE', '实时连接断开', '已撤回当前方案与比较卡片，等待重连。', 'warn', now)
    return true
  }

  onStale(now = this.now()): boolean {
    if (['IDLE', 'ENDED', 'SUSPENDED', 'LAYOUT_UNSUPPORTED'].includes(this.state)) return false
    if (this.latestCaptureMs === null || now - this.latestCaptureMs <= 90_000) return false
    this.revision += 1
    if (this.adoptedPlan) this.anchorCellIds = [...this.adoptedPlan.cellIds]
    this.clearPlans()
    this.questionState = null
    this.suspendedReason = 'STALE'
    this.setState('SUSPENDED', now)
    this.explanation = {
      title: '数据已超过 90 秒有效期',
      summary: '采集时间已超龄，已撤回方案；等待新的有效观测后恢复。',
      reasons: ['90 秒及以内仍有效，超过 90 秒立即失效'],
    }
    this.record('PERCEIVE', '数据超龄，撤回方案', '等待新的有效采集时间。', 'warn', now)
    return true
  }

  onLayoutChanged(newVersion: number, now = this.now()): boolean {
    if (this.state === 'ENDED') return false
    if (this.lastBoundVersion !== null && this.lastBoundVersion === newVersion) return false
    this.revision += 1
    this.clearTaskLocal()
    this.board = null
    this.lastBoundVersion = null
    this.lastTemplateSource = undefined
    this.latestCaptureTime = null
    this.latestCaptureMs = null
    this.suspendedReason = 'LAYOUT_RELOAD'
    this.setState('SUSPENDED', now)
    this.explanation = {
      title: `布局版本已更新为 v${newVersion}`,
      summary: '等待按新布局重新获取快照并校核几何映射。',
      reasons: [],
    }
    this.record('PERCEIVE', '收到布局换版通知', `布局更新为 v${newVersion}，等待重新绑定。`, 'warn', now)
    return true
  }

  onClosed(message: string, now = this.now()): void {
    this.revision += 1
    this.clearPlans()
    this.clearTaskLocal()
    this.board = null
    this.endedReason = 'ROOM_CLOSED'
    this.suspendedReason = null
    this.setState('ENDED', now)
    this.explanation = {
      title: '教室当前不可用，引导已结束',
      summary: `${message || '教室当前不可用'}；不会继续显示布局或推荐方案。`,
      reasons: [],
    }
    this.record('ACT', '教室不可用，任务结束', message || '教室当前不可用', 'danger', now)
  }

  cancelTask(now = this.now()): boolean {
    if (this.state === 'ENDED' || this.state === 'SEATED') return false
    this.revision += 1
    this.clearPlans()
    this.adoptedPlan = null
    this.questionState = null
    this.endedReason = 'CANCELLED'
    this.setState('ENDED', now)
    this.record('ACT', '结束本次引导', '保留普通座位图与报修功能。', 'neutral', now)
    return true
  }

  beginNewTask(now = this.now()): boolean {
    if (!['ENDED', 'SEATED'].includes(this.state)) return false
    this.revision += 1
    this.groupSize = 1
    this.seatedCount = 0
    this.clearTaskLocal()
    this.decisionLog = []
    this.decisionStep = 0
    this.lastDecisionKey = null
    this.lastSnapshotInput = null
    this.board = null
    this.lastComparisonRevision = null
    this.endedReason = null
    this.suspendedReason = null
    this.prefs = prefsFromMemory(this.memory)
    this.power = powerFromMemory(this.memory)
    this.setState('IDLE', now)
    this.explanation = {
      title: '等待有效座位数据',
      summary: '已开始新任务，收到本页快照后按新条件生成方案。',
      reasons: [],
    }
    this.record('ACT', '开始新任务', '已清空上次任务的本地方案与避开标记。', 'neutral', now)
    return true
  }

  applyPreferenceSuggestion(
    suggestion: GuidePreferenceSuggestion | {
      groupSize?: number
      seatedCount?: number
      gap?: number
      reseatCount?: number
      patch?: GuidePreferencePatch
      power?: { mode?: PowerMode; side?: PowerSide; count?: number; assignment?: PowerAssignment }
      clarification?: string | null
    },
    now = this.now(),
  ): GuideActionResult {
    const rawPatch = suggestion.patch ?? {}
    if (this.questionState?.kind === 'ask_power' && suggestion.power?.mode !== 'off' && rawPatch.powerMode !== 'off') {
      return { ok: false, reason: 'POWER_CONSENT_REQUIRED', message: '请先确认或取消充电需求' }
    }
    const rawPower = (suggestion as { power?: { mode?: PowerMode; side?: PowerSide; count?: number; assignment?: PowerAssignment } }).power
    const allowedPatchKeys: ReadonlyArray<keyof GuidePreferencePatch> = [
      'region', 'regionLevel', 'neighborBothEmpty', 'neighborLevel', 'goalPriority', 'allowSplit',
      'splitForbidden', 'allowCrossRegion', 'allowNonAdjacent', 'powerMode', 'powerSide', 'powerCount', 'powerAssignment',
    ]
    if (typeof rawPatch !== 'object' || rawPatch === null || Array.isArray(rawPatch)) {
      const message = '偏好建议格式无效，未应用任何修改'
      this.lastActionError = message
      return { ok: false, reason: 'INVALID_PATCH', message }
    }
    if (Object.keys(rawPatch).some((key) => !(allowedPatchKeys as readonly string[]).includes(key))) {
      const message = '偏好建议包含不允许的字段，未应用任何修改'
      this.lastActionError = message
      return { ok: false, reason: 'INVALID_PATCH', message }
    }
    if (rawPower !== undefined) {
      if (typeof rawPower !== 'object' || rawPower === null || Array.isArray(rawPower) ||
        Object.keys(rawPower).some((key) => !['mode', 'side', 'count', 'assignment'].includes(key))) {
        const message = '偏好建议中的用电条件格式无效，未应用任何修改'
        this.lastActionError = message
        return { ok: false, reason: 'INVALID_POWER', message }
      }
      if (rawPower.mode !== undefined && !['off', 'soft', 'hard'].includes(rawPower.mode)) {
        const message = '用电条件优先级无效，未应用任何修改'
        this.lastActionError = message
        return { ok: false, reason: 'INVALID_POWER', message }
      }
      if (rawPower.side !== undefined && !['ANY', 'LEFT', 'RIGHT'].includes(rawPower.side)) {
        const message = '插座端点方向无效，未应用任何修改'
        this.lastActionError = message
        return { ok: false, reason: 'INVALID_POWER', message }
      }
      if (rawPower.assignment !== undefined && !['ME', 'SPECIFIED', 'ALL', 'UNKNOWN'].includes(rawPower.assignment)) {
        const message = '用电人数归属无效，未应用任何修改'
        this.lastActionError = message
        return { ok: false, reason: 'INVALID_POWER', message }
      }
      if (rawPower.count !== undefined && (typeof rawPower.count !== 'number' || !Number.isInteger(rawPower.count) || rawPower.count < 0)) {
        const message = '需要靠近电源的人数必须为不小于 0 的整数'
        this.lastActionError = message
        return { ok: false, reason: 'INVALID_POWER_COUNT', message }
      }
    }
    if (rawPatch.powerMode !== undefined && !['off', 'soft', 'hard'].includes(rawPatch.powerMode)) {
      const message = '用电条件优先级无效，未应用任何修改'
      this.lastActionError = message
      return { ok: false, reason: 'INVALID_POWER', message }
    }
    if (rawPatch.powerSide !== undefined && !['ANY', 'LEFT', 'RIGHT'].includes(rawPatch.powerSide)) {
      const message = '插座端点方向无效，未应用任何修改'
      this.lastActionError = message
      return { ok: false, reason: 'INVALID_POWER', message }
    }
    if (rawPatch.powerCount !== undefined && (typeof rawPatch.powerCount !== 'number' || !Number.isInteger(rawPatch.powerCount) || rawPatch.powerCount < 0)) {
      const message = '需要靠近电源的人数必须为不小于 0 的整数'
      this.lastActionError = message
      return { ok: false, reason: 'INVALID_POWER_COUNT', message }
    }
    if (rawPatch.powerAssignment !== undefined && !['ME', 'SPECIFIED', 'ALL', 'UNKNOWN'].includes(rawPatch.powerAssignment)) {
      const message = '用电人数归属无效，未应用任何修改'
      this.lastActionError = message
      return { ok: false, reason: 'INVALID_POWER', message }
    }
    if (rawPatch.allowCrossRegion !== undefined && typeof rawPatch.allowCrossRegion !== 'boolean') {
      return { ok: false, reason: 'INVALID_PATCH', message: '跨区选项无效，未应用任何修改' }
    }
    if (rawPatch.allowNonAdjacent !== undefined && typeof rawPatch.allowNonAdjacent !== 'boolean') {
      return { ok: false, reason: 'INVALID_PATCH', message: '非相邻选项无效，未应用任何修改' }
    }
    if (rawPatch.region !== undefined && !isRegionPreference(rawPatch.region)) {
      const message = '偏好建议中的区域无效，未应用任何修改'
      this.lastActionError = message
      return { ok: false, reason: 'INVALID_REGION', message }
    }
    if (rawPatch.regionLevel !== undefined && rawPatch.regionLevel !== 'hard' && rawPatch.regionLevel !== 'soft') {
      const message = '偏好建议中的区域优先级无效，未应用任何修改'
      this.lastActionError = message
      return { ok: false, reason: 'INVALID_PATCH', message }
    }
    if (rawPatch.neighborLevel !== undefined && rawPatch.neighborLevel !== 'hard' && rawPatch.neighborLevel !== 'soft') {
      const message = '偏好建议中的邻座优先级无效，未应用任何修改'
      this.lastActionError = message
      return { ok: false, reason: 'INVALID_PATCH', message }
    }
    if (rawPatch.neighborBothEmpty !== undefined && typeof rawPatch.neighborBothEmpty !== 'boolean') {
      const message = '偏好建议中的邻座条件无效，未应用任何修改'
      this.lastActionError = message
      return { ok: false, reason: 'INVALID_PATCH', message }
    }
    if (rawPatch.goalPriority !== undefined && rawPatch.goalPriority !== 'keep' && rawPatch.goalPriority !== 'connect') {
      const message = '偏好建议中的取舍优先级无效，未应用任何修改'
      this.lastActionError = message
      return { ok: false, reason: 'INVALID_PATCH', message }
    }
    if ((rawPatch.allowSplit !== undefined && typeof rawPatch.allowSplit !== 'boolean') ||
        (rawPatch.splitForbidden !== undefined && (typeof rawPatch.splitForbidden !== 'boolean' || rawPatch.allowSplit !== !rawPatch.splitForbidden))) {
      const message = '偏好建议中的分排选项无效，未应用任何修改'
      this.lastActionError = message
      return { ok: false, reason: 'INVALID_PATCH', message }
    }

    const nextGroup = suggestion.groupSize ?? this.groupSize
    if (typeof nextGroup !== 'number' || !Number.isFinite(nextGroup) || !Number.isInteger(nextGroup) || nextGroup <= 0) {
      const message = '总人数必须为大于 0 的整数（不能为空、负数或小数）'
      this.lastActionError = message
      return { ok: false, reason: 'INVALID_GROUP_SIZE', message }
    }
    if (nextGroup > 1000) {
      const message = '人数过大，已拒绝分配求解资源'
      this.lastActionError = message
      return { ok: false, reason: 'GROUP_TOO_LARGE', message }
    }
    const capacity = this.board?.cells.length ?? 0
    if (this.board && nextGroup > capacity) {
      const message = `当前教室最多容纳 ${capacity} 人，不能设置为 ${nextGroup} 人`
      this.lastActionError = message
      return { ok: false, reason: 'CAPACITY_EXCEEDED', message }
    }

    const { reseatCount, gap } = suggestion
    if (reseatCount !== undefined) {
      if (typeof reseatCount !== 'number' || !Number.isFinite(reseatCount) || !Number.isInteger(reseatCount) || reseatCount <= 0) {
        const message = '换座人数必须为大于 0 的整数'
        this.lastActionError = message
        return { ok: false, reason: 'INVALID_RESEAT_COUNT', message }
      }
      if (reseatCount > nextGroup) {
        const message = `换座人数 ${reseatCount} 人不能大于同行总人数 ${nextGroup} 人`
        this.lastActionError = message
        return { ok: false, reason: 'INVALID_RESEAT_COUNT', message }
      }
    }
    if (gap !== undefined) {
      if (typeof gap !== 'number' || !Number.isFinite(gap) || !Number.isInteger(gap) || gap < 0) {
        const message = '剩余缺口必须为不小于 0 的整数'
        this.lastActionError = message
        return { ok: false, reason: 'INVALID_GAP', message }
      }
      if (gap > nextGroup) {
        const message = `剩余缺口 ${gap} 席大于同行总人数 ${nextGroup} 人，请核对后再更新`
        this.lastActionError = message
        return { ok: false, reason: 'SEATED_EXCEEDS_GROUP', message }
      }
    }
    if (reseatCount !== undefined && gap !== undefined && reseatCount !== gap) {
      const message = `换座人数 ${reseatCount} 人与剩余缺口 ${gap} 席不一致，请核对后再更新`
      this.lastActionError = message
      return { ok: false, reason: 'CONFLICTING_NUMBERS', message }
    }
    if (suggestion.seatedCount !== undefined) {
      if (typeof suggestion.seatedCount !== 'number' || !Number.isFinite(suggestion.seatedCount) || !Number.isInteger(suggestion.seatedCount) || suggestion.seatedCount < 0) {
        const message = '已坐好人数必须为不小于 0 的整数'
        this.lastActionError = message
        return { ok: false, reason: 'INVALID_SEATED_COUNT', message }
      }
      if (suggestion.seatedCount > nextGroup) {
        const message = `已坐好 ${suggestion.seatedCount} 人不能大于总人数 ${nextGroup} 人`
        this.lastActionError = message
        return { ok: false, reason: 'SEATED_EXCEEDS_GROUP', message }
      }
      if (gap !== undefined && nextGroup - suggestion.seatedCount !== gap) {
        const message = `已坐好 ${suggestion.seatedCount} 人加剩余 ${gap} 席不等于同行 ${nextGroup} 人，请核对后再更新`
        this.lastActionError = message
        return { ok: false, reason: 'CONFLICTING_NUMBERS', message }
      }
      if (reseatCount !== undefined && nextGroup - suggestion.seatedCount !== reseatCount) {
        const message = `已坐好 ${suggestion.seatedCount} 人与换座 ${reseatCount} 人和同行 ${nextGroup} 人不一致，请核对后再更新`
        this.lastActionError = message
        return { ok: false, reason: 'CONFLICTING_NUMBERS', message }
      }
    }

    if (reseatCount !== undefined && suggestion.groupSize === undefined && suggestion.seatedCount === undefined && (this.state === 'SEATED' || this.seatedCount === this.groupSize)) {
      const reseat = this.requestReseat(reseatCount, undefined, now)
      if (!reseat.ok) {
        this.lastActionError = reseat.message ?? '无法发起换座'
        return reseat
      }
      if (Object.keys(rawPatch).length > 0) {
        return this.applyPreferenceSuggestion({ patch: rawPatch, clarification: null }, now)
      }
      return { ok: true }
    }

    const nextSeated = suggestion.seatedCount !== undefined
      ? suggestion.seatedCount
      : reseatCount !== undefined
        ? Math.max(0, nextGroup - reseatCount)
        : gap !== undefined
          ? Math.max(0, nextGroup - gap)
          : this.seatedCount
    if (nextSeated > nextGroup) {
      const message = `已坐好 ${nextSeated} 人不能大于总人数 ${nextGroup} 人`
      this.lastActionError = message
      return { ok: false, reason: 'SEATED_EXCEEDS_GROUP', message }
    }
    const nextNeed = Math.max(0, nextGroup - nextSeated)
    const powerPatch = {
      ...(rawPatch.powerMode !== undefined ? { mode: rawPatch.powerMode } : {}),
      ...(rawPatch.powerSide !== undefined ? { side: rawPatch.powerSide } : {}),
      ...(rawPatch.powerCount !== undefined ? { count: rawPatch.powerCount } : {}),
      ...(rawPatch.powerAssignment !== undefined ? { assignment: rawPatch.powerAssignment } : {}),
      ...(rawPower ?? {}),
    }
    const nextPowerMode: PowerMode = powerPatch.mode ?? this.power.mode
    const nextPowerSide: PowerSide = powerPatch.side ?? this.power.side
    const nextPowerAssignment: PowerAssignment = powerPatch.assignment ?? this.power.assignment
    let nextPowerRequested = powerPatch.count ?? this.power.requested
    if (nextPowerAssignment === 'ME' && powerPatch.count === undefined) nextPowerRequested = Math.min(Math.max(1, nextPowerRequested), Math.max(nextNeed, 1))
    if (nextPowerAssignment === 'ALL') nextPowerRequested = nextNeed
    if (nextPowerMode === 'off') nextPowerRequested = 0
    const nextPowerCount = nextPowerMode === 'off' || nextNeed <= 0
      ? 0
      : nextPowerAssignment === 'ALL'
        ? nextNeed
        : Math.min(nextPowerRequested, nextNeed)
    if (nextPowerMode !== 'off' && nextNeed > 0 && powerPatch.count !== undefined && powerPatch.count > nextNeed) {
      const message = `需要靠近电源的 ${powerPatch.count} 人不能超过待安排的 ${nextNeed} 人`
      this.lastActionError = message
      return { ok: false, reason: 'POWER_COUNT_EXCEEDS_NEED', message }
    }
    if (powerPatch.count !== undefined && nextPowerMode === 'off' && powerPatch.count > 0) {
      const message = '已关闭本轮充电需求，不能同时设置需要靠近电源的人数'
      this.lastActionError = message
      return { ok: false, reason: 'INVALID_POWER', message }
    }
    if (this.state === 'SEATED' && nextGroup - nextSeated > 0 && this.board && !this.isSnapshotFresh(now)) {
      this.suspendForFreshness(this.latestCaptureMs === null || !Number.isFinite(this.latestCaptureMs) ? 'NO_OBSERVATION' : 'STALE', now)
      const message = this.suspendedReason === 'NO_OBSERVATION'
        ? '当前缺少有效观测时间，已撤回方案；请等待新的有效快照后再换座'
        : '当前观测已超过 90 秒有效期，已撤回方案；请等待新的有效快照后再换座'
      this.lastActionError = message
      return { ok: false, reason: 'STALE_DATA', message }
    }
    const changedGroup = nextGroup !== this.groupSize
    const changedSeated = nextSeated !== this.seatedCount
    const changedPrefs =
      (rawPatch.region !== undefined && rawPatch.region !== this.prefs.region) ||
      (rawPatch.regionLevel !== undefined && rawPatch.regionLevel !== this.prefs.regionLevel) ||
      (rawPatch.neighborBothEmpty !== undefined && rawPatch.neighborBothEmpty !== this.prefs.neighborBothEmpty) ||
      (rawPatch.neighborLevel !== undefined && rawPatch.neighborLevel !== this.prefs.neighborLevel) ||
      (rawPatch.goalPriority !== undefined && rawPatch.goalPriority !== this.prefs.goalPriority) ||
      (rawPatch.splitForbidden !== undefined && rawPatch.splitForbidden !== this.prefs.splitForbidden) ||
      (rawPatch.allowSplit !== undefined && rawPatch.allowSplit !== this.prefs.allowSplit) ||
      (rawPatch.allowCrossRegion !== undefined && rawPatch.allowCrossRegion !== this.prefs.allowCrossRegion) ||
      (rawPatch.allowNonAdjacent !== undefined && rawPatch.allowNonAdjacent !== this.prefs.allowNonAdjacent)
    const changedPower =
      nextPowerMode !== this.power.mode ||
      nextPowerSide !== this.power.side ||
      nextPowerAssignment !== this.power.assignment ||
      nextPowerRequested !== this.power.requested ||
      (nextPowerCount !== this.activePowerCount())
    if (powerPatch.count !== undefined && nextPowerRequested <= nextNeed) this.askPowerCount = false
    const cancelled = powerPatch.mode === 'off' && this.cancelPowerQuestion()
    if (!changedGroup && !changedSeated && !changedPrefs && !changedPower && !cancelled) {
      const clarify = typeof suggestion.clarification === 'string' ? suggestion.clarification.trim() : ''
      if (clarify) {
        this.lastActionError = clarify
        return { ok: false, reason: 'CLARIFICATION', message: clarify }
      }
      this.lastActionError = null
      return { ok: true }
    }
    if (changedPrefs || changedPower) this.pushPreferenceUndo()
    this.revision += 1
    if (changedGroup) {
      this.groupSize = nextGroup
      this.adoptedPlan = null
      this.anchorCellIds = []
    }
    if (changedSeated) {
      this.seatedCount = nextSeated
      this.trimSeatedCells()
      this.anchorCellIds = []
    }
    if (rawPatch.region !== undefined) this.prefs.region = rawPatch.region
    if (rawPatch.regionLevel !== undefined) this.prefs.regionLevel = rawPatch.regionLevel
    if (rawPatch.neighborBothEmpty !== undefined) this.prefs.neighborBothEmpty = rawPatch.neighborBothEmpty
    if (rawPatch.neighborLevel !== undefined) this.prefs.neighborLevel = rawPatch.neighborLevel
    if (rawPatch.goalPriority !== undefined) this.prefs.goalPriority = rawPatch.goalPriority
    if (rawPatch.allowSplit !== undefined) {
      this.prefs.allowSplit = rawPatch.allowSplit
      this.prefs.splitForbidden = rawPatch.splitForbidden ?? false
    }
    if (rawPatch.allowCrossRegion !== undefined) this.prefs.allowCrossRegion = rawPatch.allowCrossRegion
    if (rawPatch.allowNonAdjacent !== undefined) this.prefs.allowNonAdjacent = rawPatch.allowNonAdjacent
    if (changedPower) {
      this.power = {
        mode: nextPowerMode === 'off' ? 'off' : nextPowerMode,
        requested: nextPowerMode === 'off' ? 0 : nextPowerRequested,
        side: nextPowerSide,
        assignment: nextPowerAssignment,
        confirmedPosition: this.power.confirmedPosition,
      }
      if (nextPowerCount > 0) this.askPowerCount = false
      else if (this.askPowerCount && powerPatch.count !== undefined) this.askPowerCount = false
      if (nextPowerMode !== 'off' && nextPowerAssignment !== 'ALL' && nextPowerRequested > nextNeed && nextNeed > 0) {
        // 进度变化导致人数不足时询问剩余需求，不自动减少同行人数。
        this.askPowerCount = true
        this.power.requested = nextPowerRequested
      }
    } else {
      if (nextPowerAssignment === 'ALL') this.power.requested = nextNeed
      this.syncPowerForProgress()
      if (powerPatch.count !== undefined && nextPowerRequested <= nextNeed) this.askPowerCount = false
    }
    this.whatIf = null
    this.clearNegotiationMemory()
    this.lastActionError = null
    if ((changedPrefs || changedPower) && !this.prefs.remember) {
      const softChange = rawPatch.regionLevel !== 'hard' && rawPatch.powerMode !== 'hard'
      if (softChange) {
        this.softPreferenceSelections += 1
        if (this.softPreferenceSelections >= 2 && !this.memoryHintShown && !this.memoryProposal) {
          this.memoryHintShown = true
          this.memoryProposal = this.buildMemoryProposal('你已多次选择偏好。是否记住这些软偏好，作为下次任务的默认值？', now)
        }
      }
    }
    const people = `同行 ${this.groupSize} 人${this.seatedCount > 0 ? `、已坐好 ${this.seatedCount} 人` : ''}，还需 ${this.needCount()} 席`
    const regionText = `${regionLabel(this.prefs.region)}（${this.prefs.regionLevel === 'hard' ? '必须' : '尽量'}）`
    const neighborText = this.prefs.neighborBothEmpty
      ? `邻座：${this.prefs.neighborLevel === 'hard' ? '必须两侧空闲' : '尽量两侧空闲'}`
      : '邻座：不限'
    const powerText = this.power.mode === 'off'
      ? '充电：无'
      : `充电：${this.power.mode === 'hard' ? '必须紧靠参考位置' : '优先靠近参考位置'}，${this.activePowerCount()} 人，${this.power.side === 'ANY' ? '任意端' : this.power.side === 'LEFT' ? '左端' : '右端'}`
    this.record('PERCEIVE', '整理选座偏好', `${people}；区域：${regionText}；${neighborText}；${powerText}`, 'neutral', now)
    this.recordDecision('CONDITION', '已更新条件', '学生明确修改本轮条件', `${people}；${regionText}；${powerText}`, 'info', now)
    if (this.board && !['IDLE', 'SUSPENDED', 'LAYOUT_UNSUPPORTED', 'ENDED'].includes(this.state)) {
      if (this.state === 'SEATED') {
        if (this.needCount() > 0) {
          this.setState('ACTIVE', now)
          this.recompute('preference', now)
        }
      } else {
        this.setState('ACTIVE', now)
        this.recompute('preference', now)
      }
    }
    return { ok: true }
  }

  applyPreferenceText(text: string, now = this.now()): ParsedPreferenceText {
    const parsed = parsePreferenceText(text)
    if (!parsed.matched) {
      this.lastActionError = '没有识别到人数或区域偏好，请直接使用下方选项手动设置。'
      return parsed
    }
    if (parsed.clarification) {
      this.lastActionError = parsed.clarification
      return { ...parsed, matched: false }
    }
    if (this.hasV41Features(parsed) && !this.isSeatedProgressUpdate(parsed)) {
      const result = this.applyV41Parsed(parsed, text, now)
      if (!result.ok) {
        this.lastActionError = result.message ?? '当前指令无法完成'
        return { ...parsed, matched: false }
      }
      return parsed
    }
    const result = this.applyPreferenceSuggestion({
      ...(parsed.groupSize !== undefined ? { groupSize: parsed.groupSize } : {}),
      ...(parsed.seatedCount !== undefined ? { seatedCount: parsed.seatedCount } : {}),
      ...(parsed.gap !== undefined ? { gap: parsed.gap } : {}),
      ...(parsed.reseatCount !== undefined ? { reseatCount: parsed.reseatCount } : {}),
      patch: parsed.patch,
      clarification: null,
    }, now)
    if (!result.ok) {
      this.lastActionError = result.message ?? '选座条件无效'
      return { ...parsed, matched: false }
    }
    return parsed
  }

  // 试算、撤回、确认和现场处置有明确的操作语义，不能降成模型偏好补丁。
  shouldHandleLocally(text: string): boolean {
    if (this.questionState?.kind === 'ask_power') return true
    const parsed = parsePreferenceText(text)
    if (this.isSeatedProgressUpdate(parsed)) return false
    return this.hasV41Features(parsed) || !!parsed.clarification || parsed.patch.splitForbidden !== undefined
  }

  private isSeatedProgressUpdate(parsed: ParsedPreferenceText): boolean {
    // 已全员落座后，单独报告换座人数是已有的进度操作。复合指令仍需独立确认。
    return this.state === 'SEATED' && parsed.reseatCount !== undefined && !parsed.repairRequest &&
      !parsed.powerFault && !parsed.correction && !parsed.whatIf && !parsed.anotherSide && !parsed.noRepair &&
      !parsed.power && !parsed.keepPeers && !parsed.onlyMe && !parsed.rememberRequest && !this.selectedCellId
  }

  private hasV41Features(parsed: ParsedPreferenceText): boolean {
    return Boolean(
      parsed.power || parsed.powerConsentNeeded || parsed.powerConsent !== undefined || parsed.powerFault || parsed.correction ||
      parsed.whatIf || parsed.revertPreview || parsed.undoPreference || parsed.reseatRequest || parsed.repairRequest ||
      parsed.noRepair || parsed.keepPeers || parsed.onlyMe || parsed.ordinal !== undefined || parsed.referSide ||
      parsed.useLast || parsed.anotherSide || parsed.justLikeThat || parsed.explicitEdit || parsed.rememberRequest ||
      parsed.reseatScope || parsed.faultSide || parsed.powerFault,
    )
  }

  private powerPatchOf(parsed: ParsedPreferenceText): { mode?: PowerMode; side?: PowerSide; count?: number; assignment?: PowerAssignment } | undefined {
    if (!parsed.power) return undefined
    return { ...parsed.power }
  }

  private applyV41Parsed(parsed: ParsedPreferenceText, text: string, now: number): GuideActionResult {
    const actions: string[] = []
    if (parsed.revertPreview) {
      this.clearWhatIf()
      this.clarification = null
      return { ok: true, message: '已关闭试算预览并复核当前方案' }
    }
    if (parsed.justLikeThat) {
      return { ok: true, message: '已保持当前选择；报修仍需单独点击“确认并上报”，不会因这句话提交。' }
    }
    if (parsed.undoPreference) {
      const result = this.undoLastPreference(now)
      if (result.ok) actions.push('undo_preference')
      return result
    }
    if (parsed.ordinal !== undefined || parsed.useLast || parsed.referSide) {
      const result = this.resolveFollowUp(parsed, now)
      if (result.ok) actions.push('follow_up')
      return { ok: result.ok, reason: result.ok ? undefined : 'FOLLOW_UP_FAILED', message: result.message }
    }
    if (parsed.powerConsent !== undefined) {
      if (this.questionState?.kind !== 'ask_power') {
        return { ok: false, reason: 'NO_QUESTION', message: '当前没有待确认的充电需求' }
      }
      return this.answerQuestion(parsed.powerConsent ? 'allow_power_position' : 'wait', this.revision, now)
    }
    if (parsed.rememberRequest) {
      const parsedForMemory = this.parsedForMemoryRequest(parsed)
      const preview = this.previewPrefsForParsed(parsedForMemory)
      const previous = this.prefs
      const previousPower = this.power
      this.prefs = { ...this.prefs, ...preview.prefs }
      this.power = { ...this.power, ...preview.power }
      this.memoryProposal = this.buildMemoryProposal('你要求以后沿用；请确认逐项变化后才会保存为下次默认。', now)
      this.prefs = previous
      this.power = previousPower
      this.recordDecision('TEMP', '待确认', '记住偏好前先展示逐项变化', this.memoryProposal.changes.join('；'), 'waiting', now)
      return { ok: true, message: '已展示将保存的偏好变化，请确认后生效' }
    }
    if (parsed.whatIf) {
      return this.applyWhatIfParsed(parsed, text, now)
    }
    if (parsed.powerConsentNeeded && !this.sessionPowerPositionConsent) {
      // 新要求尚未确认。撤下旧候选、试算和序号，保留已经采用的记录与独立的报修草稿。
      this.revision += 1
      this.clearPlans()
      this.pendingPowerPatch = this.powerPatchOf(parsed) ?? null
      this.pendingPowerText = parsed
      this.questionState = {
        kind: 'ask_power',
        options: [
          { id: 'allow_power_position', label: '可以先按图上位置找' },
          { id: 'wait', label: '暂不按位置找' },
        ],
      }
      this.setState('NEGOTIATING', now)
      this.explanation = {
        title: '缺少实时插孔与通电数据',
        summary: '现在无法确认插孔是否空闲、是否通电；可以先按图上靠近插座的位置找，到场再确认吗？',
        reasons: ['图上参考位置只表示空间位置关系，不证明有空插孔或有电'],
      }
      this.record('DECIDE', '缺少实时电源数据，询问是否按图上位置继续', this.explanation.summary, 'warn', now)
      return { ok: true, message: '请确认是否先按图上靠近插座的位置找' }
    }

    if (parsed.noRepair) {
      this.proposals = { ...this.proposals, repair: null, clarification: null }
      actions.push('no_repair')
    }
    if (parsed.correction) {
      const ok = this.applyPointCorrection(parsed.correction, {
        side: parsed.correctionSide ?? (parsed.anotherSide ? undefined : undefined),
        cellId: undefined,
      }, now)
      if (!ok) return { ok: false, reason: 'CORRECTION_UNRESOLVED', message: this.clarification ?? '无法确定要纠正的插座端' }
      actions.push('correction')
    }

    const hasPreferences = Object.keys(parsed.patch).length > 0 || parsed.power !== undefined ||
      parsed.groupSize !== undefined || parsed.seatedCount !== undefined || parsed.gap !== undefined ||
      (parsed.reseatCount !== undefined && !parsed.reseatRequest)
    if (hasPreferences) {
      const patch = { ...parsed.patch }
      const result = this.applyPreferenceSuggestion({
        ...(parsed.groupSize !== undefined ? { groupSize: parsed.groupSize } : {}),
        ...(parsed.seatedCount !== undefined ? { seatedCount: parsed.seatedCount } : {}),
        ...(parsed.gap !== undefined ? { gap: parsed.gap } : {}),
        ...(parsed.reseatCount !== undefined && !parsed.reseatRequest ? { reseatCount: parsed.reseatCount } : {}),
        patch,
        ...(parsed.power ? { power: parsed.power } : {}),
        clarification: null,
      }, now)
      if (!result.ok) return result
      if (parsed.explicitEdit) actions.push('explicit_edit')
      if (parsed.power) actions.push('power_updated')
    }

    const wantsRepair = !parsed.noRepair && (parsed.repairRequest || parsed.powerFault)
    const negatedReseat = /别帮我换|别给我换|不用换|不要换|只报修|只上报/.test(text) && !parsed.reseatRequest
    if (negatedReseat) this.proposals = { ...this.proposals, reseat: null, clarification: null }
    const wantsReseat = !negatedReseat && (Boolean(parsed.reseatRequest) || (parsed.anotherSide && (parsed.powerFault || parsed.correction || this.proposals.reseat !== null)))
    if (parsed.noRepair && parsed.reseatRequest) {
      this.proposals = { ...this.proposals, repair: null }
    }

    let proposedSide: PowerSide | null = null
    if (parsed.anotherSide && !parsed.ordinal) {
      const rawSide = parsed.faultSide ?? parsed.correctionSide
      const baseSide: 'LEFT' | 'RIGHT' | null = rawSide === 'LEFT' || rawSide === 'RIGHT' ? rawSide : this.lastPowerSide
      if (!baseSide) {
        this.clarification = '你指的是哪一端的另一头？请先点选一个插座参考点或说明左端/右端。'
        this.proposals = { ...this.proposals, clarification: this.clarification }
      } else {
        const targetSide = baseSide === 'LEFT' ? 'RIGHT' : 'LEFT'
        if (wantsReseat) {
          proposedSide = targetSide
        } else {
          this.pushPreferenceUndo()
          this.power = this.powerAtSide(targetSide)
          this.lastPowerSide = targetSide
          this.lastPowerPointId = this.currentPowerMap().points.find((point) => point.side === targetSide)?.id ?? null
          this.revision += 1
          this.clearWhatIf()
          if (this.board) this.recompute('preference', now)
          actions.push('another_side')
        }
      }
    }

    if (wantsRepair) {
      const repair = this.buildRepairProposal(parsed, text)
      this.proposals = { ...this.proposals, repair, clarification: repair ? null : '请说明原座或设施出了什么问题，例如“灯不亮”。' }
      actions.push('repair_proposal')
    }
    if (wantsReseat) {
      if (this.proposals.reseat && !parsed.keepPeers && !parsed.onlyMe && !parsed.reseatRequest && !parsed.anotherSide) {
        // 复用现有提案
      } else {
        if (parsed.anotherSide && !proposedSide) {
          this.proposals = { ...this.proposals, reseat: null, clarification: this.clarification }
        } else if (this.needScopeClarification(parsed)) {
          this.clarification = '只换你的位置，还是整组重新安排？'
          this.proposals = { ...this.proposals, clarification: this.clarification }
          actions.push('ask_reseat_scope')
        } else {
          const proposal = this.buildReseatProposal(parsed, proposedSide, now)
          this.proposals = { ...this.proposals, reseat: proposal, clarification: wantsRepair && !this.proposals.repair ? this.proposals.clarification : null }
          this.revision += 1
          actions.push('reseat_proposal')
        }
      }
    }
    if (parsed.noRepair && parsed.repairRequest === undefined && !wantsRepair && !wantsReseat) {
      this.clarification = null
    }
    if (!wantsRepair && !this.proposals.reseat && !this.proposals.repair && !this.clarification) {
      this.proposals = { ...this.proposals, clarification: null }
    }
    if (this.proposals.clarification) {
      return { ok: false, reason: 'CLARIFICATION', message: this.proposals.clarification }
    }
    if (wantsReseat && !this.proposals.reseat && !this.proposals.clarification) {
      return { ok: false, reason: 'NO_RESEAT_PROPOSAL', message: '当前无法生成换座提案，请核对条件或原座' }
    }
    if (actions.includes('reseat_proposal') || actions.includes('ask_reseat_scope')) {
      this.recordDecision('DECISION', '待确认', '拆分为可独立确认的操作', `换座提案${this.proposals.reseat ? '已生成' : '待补条件'}${this.proposals.repair ? '；原座/设施报修草稿已准备' : ''}`, 'waiting', now)
    }
    return { ok: true }
  }

  private powerNoteText(): string {
    const count = this.activePowerCount()
    if (this.power.mode === 'off' || count <= 0) return '本轮不使用充电条件'
    return `${this.power.mode === 'hard' ? '必须紧靠' : '优先靠近'}参考位置 ${count} 人（${this.power.side === 'ANY' ? '任意端' : this.power.side === 'LEFT' ? '左端' : '右端'}），位置待现场确认`
  }

  private previewPrefsForParsed(parsed: ParsedPreferenceText): { prefs: GuidePreferences; power: PowerDemandState } {
    const prefs: GuidePreferences = { ...this.prefs }
    if (parsed.patch.region !== undefined) prefs.region = parsed.patch.region
    if (parsed.patch.regionLevel !== undefined) prefs.regionLevel = parsed.patch.regionLevel
    if (parsed.patch.neighborBothEmpty !== undefined) prefs.neighborBothEmpty = parsed.patch.neighborBothEmpty
    if (parsed.patch.neighborLevel !== undefined) prefs.neighborLevel = parsed.patch.neighborLevel
    if (parsed.patch.goalPriority !== undefined) prefs.goalPriority = parsed.patch.goalPriority
    if (parsed.patch.allowSplit !== undefined) {
      prefs.allowSplit = parsed.patch.allowSplit
      prefs.splitForbidden = parsed.patch.splitForbidden ?? false
    }
    if (parsed.patch.allowCrossRegion !== undefined) prefs.allowCrossRegion = parsed.patch.allowCrossRegion
    if (parsed.patch.allowNonAdjacent !== undefined) prefs.allowNonAdjacent = parsed.patch.allowNonAdjacent
    const power: PowerDemandState = { ...this.power }
    if (parsed.power) {
      const nextMode = parsed.power.mode ?? (this.power.mode === 'off' ? 'soft' : this.power.mode)
      power.mode = nextMode
      power.side = parsed.power.side ?? this.power.side
      power.assignment = parsed.power.assignment ?? (this.power.mode === 'off' ? 'ME' : this.power.assignment)
      if (nextMode === 'off') power.requested = 0
      else if (parsed.power.assignment === 'ALL') power.requested = Math.max(1, this.needCount())
      else if (parsed.power.count !== undefined) power.requested = parsed.power.count
      else if (power.requested <= 0) power.requested = 1
    }
    return { prefs, power }
  }

  private parsedForMemoryRequest(parsed: ParsedPreferenceText): ParsedPreferenceText {
    return {
      ...parsed,
      groupSize: undefined,
      seatedCount: undefined,
      gap: undefined,
      reseatCount: undefined,
    }
  }

  private simulateVariant(overrides: SimulationOptions): GuideView | null {
    return this.simulateAgent(overrides)?.getView() ?? null
  }

  private simulateAgent(
    overrides: SimulationOptions,
  ): SeatGuideAgent | null {
    const input = this.lastSnapshotInput
    if (!input) return null
    const now = overrides.now ?? this.now()
    const temp = new SeatGuideAgent({
      roomId: this.roomId,
      date: this.date,
      slot: this.slot,
      now: () => now,
      templates: this.templates,
      memory: defaultGuideMemory(),
    })
    temp.prefs = { ...this.prefs, ...(overrides.prefs ?? {}), remember: false }
    const powerState: PowerDemandState = { ...this.power, ...(overrides.power ?? {}) }
    if (powerState.mode === 'off') powerState.requested = 0
    temp.power = powerState
    temp.powerCorrections = new Map([...this.powerCorrections].map(([key, value]) => [key, { ...value }]))
    temp.groupSize = overrides.groupSize ?? this.groupSize
    temp.seatedCount = Math.max(0, Math.min(temp.groupSize, overrides.seatedCount ?? this.seatedCount))
    temp.facilityConfigs = this.facilityConfigs
    temp.anchorCellIds = [...this.anchorCellIds]
    temp.avoidedCellIds = new Set([...this.avoidedCellIds, ...(overrides.extraAvoid ?? [])])
    temp.seatedCellIds = new Set(this.seatedCellIds)
    temp.lastBoundVersion = this.lastBoundVersion
    temp.nearCellId = overrides.nearCellId !== undefined ? overrides.nearCellId : this.nearCellId
    temp.onSnapshot(input, now)
    return temp
  }

  private clearWhatIf(): void {
    this.whatIf = null
  }

  private applyWhatIfParsed(parsed: ParsedPreferenceText, text: string, now: number): GuideActionResult {
    if (!this.board) return { ok: false, reason: 'NO_DATA', message: '当前没有有效座位数据，无法试算' }
    this.clearWhatIf()
    if (['SUSPENDED', 'ENDED', 'IDLE', 'LAYOUT_UNSUPPORTED'].includes(this.state)) {
      return { ok: false, reason: 'NOT_READY', message: '请在有效的选座任务中试算。' }
    }
    const preview = this.previewPrefsForParsed(parsed)
    const nextGroup = parsed.groupSize ?? this.groupSize
    if (parsed.groupSize !== undefined && parsed.groupSize <= 0) {
      return { ok: false, reason: 'CLARIFICATION', message: '试算人数必须为大于 0 的整数' }
    }
    if (this.seatedCount > nextGroup) {
      return { ok: false, reason: 'CLARIFICATION', message: `当前已坐好 ${this.seatedCount} 人，不能试算只剩 ${nextGroup} 人；请先核对人数。` }
    }
    let nextSeated = this.seatedCount
    if (parsed.seatedCount !== undefined) nextSeated = parsed.seatedCount
    if (parsed.gap !== undefined) nextSeated = nextGroup - parsed.gap
    if (parsed.reseatCount !== undefined) nextSeated = nextGroup - parsed.reseatCount
    if (nextSeated < 0 || nextSeated > nextGroup) {
      return { ok: false, reason: 'CLARIFICATION', message: '试算的已坐人数与总人数矛盾，请先核对。' }
    }
    if (preview.power.mode !== 'off' && preview.power.assignment !== 'ALL' && preview.power.requested > nextGroup - nextSeated) {
      return { ok: false, reason: 'CLARIFICATION', message: '试算的充电人数超过待安排人数，请核对还有几人需要充电。' }
    }
    if (typeof this.latestCaptureMs !== 'number' || now - this.latestCaptureMs > 90_000) {
      return { ok: false, reason: 'STALE_DATA', message: '当前观测已过期，不能试算；请等待新快照。' }
    }
    const tempView = this.simulateVariant({
      prefs: preview.prefs,
      power: preview.power,
      groupSize: nextGroup,
      seatedCount: nextSeated,
      now,
    })
    if (!tempView) return { ok: false, reason: 'NO_DATA', message: '当前没有有效座位数据，无法试算' }
    const changes: string[] = []
    if (nextGroup !== this.groupSize) changes.push(`同行人数 ${this.groupSize} → ${nextGroup} 人`)
    if (nextSeated !== this.seatedCount) changes.push(`已坐好 ${this.seatedCount} → ${nextSeated} 人，待安排 ${nextGroup - nextSeated} 席`)
    if (parsed.patch.region !== undefined && parsed.patch.region !== this.prefs.region) changes.push(`区域 ${regionLabel(this.prefs.region)} → ${regionLabel(parsed.patch.region)}`)
    if (parsed.patch.regionLevel !== undefined && parsed.patch.regionLevel !== this.prefs.regionLevel) changes.push(`区域优先级 → ${parsed.patch.regionLevel === 'hard' ? '必须' : '尽量'}`)
    if (parsed.patch.goalPriority !== undefined && parsed.patch.goalPriority !== this.prefs.goalPriority) changes.push(`取舍 → ${parsed.patch.goalPriority === 'keep' ? '优先保留' : '优先同排连座'}`)
    if (parsed.patch.allowSplit !== undefined && parsed.patch.allowSplit !== this.prefs.allowSplit) changes.push(`分排 → ${parsed.patch.allowSplit ? '允许' : '不允许'}`)
    if (preview.power.mode !== this.power.mode) changes.push(`充电需求 → ${preview.power.mode === 'off' ? '不需要' : preview.power.mode === 'hard' ? '必须紧靠' : '优先靠近'}`)
    if (preview.power.side !== this.power.side) changes.push(`插座端 → ${preview.power.side === 'ANY' ? '任意端' : preview.power.side === 'LEFT' ? '左端' : '右端'}`)
    if (preview.power.requested !== this.power.requested && preview.power.mode !== 'off') changes.push(`需要靠近电源 → ${preview.power.requested} 人`)
    if (changes.length === 0) changes.push('条件与原任务相同，仅核对当前方案')
    const comparison = tempView.comparison
    const plans: GuidePlanView[] = comparison ? comparison.plans : [tempView.primary, tempView.backup].filter((item): item is GuidePlanView => Boolean(item))
    const baseline = this.adoptedPlan
      ? `当前已采用 ${this.adoptedPlan.cellIds.length} 席（${this.adoptedPlan.regionText}）`
      : this.primaryPlan
        ? `当前首选 ${this.primaryPlan.cellIds.length} 席（${this.primaryPlan.regionText}）`
        : '当前没有已采用或首选方案'
    const conditionsPatch: GuideActionPatch = {
      ...(parsed.groupSize !== undefined ? { groupSize: parsed.groupSize } : {}),
      ...(parsed.seatedCount !== undefined ? { seatedCount: parsed.seatedCount } : {}),
      ...(parsed.gap !== undefined ? { gap: parsed.gap } : {}),
      ...(Object.keys(parsed.patch).length > 0 ? { preferences: { ...parsed.patch } } : {}),
      ...(parsed.power ? { power: { ...parsed.power } } : {}),
    }
    const adoptable = Boolean(tempView.primary && !comparison && (tempView.state === 'ACTIVE' || tempView.state === 'NEGOTIATING'))
    this.previewRevision = this.revision
    this.whatIf = {
      active: true,
      label: `试算：${text}`,
      changes,
      baseline,
      state: tempView.state,
      stateLabel: tempView.stateLabel,
      explanation: tempView.explanation.title,
      summary: tempView.explanation.summary,
      reasons: [...tempView.explanation.reasons],
      primary: tempView.primary,
      backup: tempView.backup,
      comparison,
      plans,
      conditionsPatch,
      adoptable,
      adoptLabel: '采用试算方案',
      conflict: comparison ? tempView.explanation.title : null,
      baselineSignature: this.adoptedPlan?.signature ?? this.primaryPlan?.signature ?? null,
      createdAt: now,
    }
    this.recordDecision('TEMP', '试算过', '只读副本试算，不改当前任务', `${changes.join('；')} → ${tempView.explanation.title}`, 'temp', now)
    return { ok: true, message: `已试算：${tempView.explanation.title}（未改动当前任务）` }
  }

  private planViewToRecord(view: GuidePlanView, now: number): PlanRecord | null {
    const board = this.board
    if (!board) return null
    const cells = view.cellIds.map((id) => board.byId.get(id))
    if (cells.some((cell) => !cell)) return null
    const summary = powerSummaryFor(this.powerSolveConfig(), view.cellIds)
    const retained = view.retainedCellIds.filter((id) => view.cellIds.includes(id))
    return {
      signature: view.signature,
      cellIds: [...view.cellIds],
      seatKeys: cells.map((cell) => cell!.seatKey),
      segments: view.segments.map((segment) => ({ ...segment, cellIds: [...segment.cellIds] })),
      segmentCount: view.segmentCount,
      regionMatches: view.regionMatches,
      regionText: view.regionText,
      neighborSatisfied: view.neighborSatisfied,
      neighborSummary: view.neighborSummary,
      overlap: retained.length,
      retainedCellIds: retained,
      distance: view.distance,
      powerMatched: summary.matched,
      powerRequired: summary.required,
      powerTightCellIds: summary.tightCellIds,
      powerTightSides: summary.tightSides,
      powerNearCount: summary.nearCount,
      powerNote: summary.note,
      powerSeatCellIds: [...summary.tightCellIds],
      revision: this.revision + 1,
      layoutVersion: board.layoutVersion,
      createdAt: now,
    }
  }

  private adoptCellsFromPreview(view: GuidePlanView, now: number): GuideActionResult {
    if (!this.board) return { ok: false, reason: 'NO_DATA', message: '当前没有有效座位数据' }
    if (!this.isSnapshotFresh(now)) {
      this.suspendForFreshness(this.latestCaptureMs === null || !Number.isFinite(this.latestCaptureMs) ? 'NO_OBSERVATION' : 'STALE', now)
      return { ok: false, reason: 'STALE_DATA', message: '当前观测已过期，已撤回方案，请等待新快照' }
    }
    const record = this.planViewToRecord(view, now)
    if (!record || !this.planStillValid(record)) {
      this.record('CHECK', '拒绝采用失效的试算方案', '座位或条件已变化，旧方案不再满足当前状态。', 'warn', now)
      return { ok: false, reason: 'INVALID_PLAN', message: '试算方案已不满足当前座位状态，请重新查看最新方案' }
    }
    this.revision += 1
    const fresh: PlanRecord = { ...record, revision: this.revision, createdAt: now }
    this.adoptedPlan = fresh
    this.primaryPlan = fresh
    this.backupPlan = null
    this.clearComparison()
    this.questionState = null
    this.clearWhatIf()
    this.setState('ACTIVE', now)
    this.explanation = {
      title: '已采用方案',
      summary: `已采用${fresh.regionText}的 ${fresh.cellIds.length} 席方案${fresh.segmentCount > 1 ? `（${segmentsLabel(fresh)}）` : ''}。确认不会预留座位，状态变化时会重新复核。`,
      reasons: [
        `本次需要 ${this.needCount()} 席，当前已采用 ${fresh.cellIds.length} 席`,
        ...(fresh.powerRequired > 0 ? [fresh.powerNote] : []),
        '确认仅表示采用当前方案，不预留座位',
      ],
    }
    this.record('ACT', '采用方案', this.explanation.summary, 'good', now)
    this.recordDecision('DECISION', '已采用', '采用预览方案', this.explanation.summary, 'adopted', now)
    this.captureVisiblePlans()
    return { ok: true }
  }

  private applyConditionsPatch(patch: GuideActionPatch, now: number): GuideActionResult {
    const preferences = patch.preferences ?? {}
    if (
      patch.groupSize === undefined && patch.seatedCount === undefined && patch.gap === undefined &&
      Object.keys(preferences).length === 0 && patch.power === undefined
    ) {
      return { ok: true }
    }
    return this.applyPreferenceSuggestion({
      ...(patch.groupSize !== undefined ? { groupSize: patch.groupSize } : {}),
      ...(patch.seatedCount !== undefined ? { seatedCount: patch.seatedCount } : {}),
      ...(patch.gap !== undefined ? { gap: patch.gap } : {}),
      patch: preferences,
      ...(patch.power ? { power: patch.power } : {}),
      clarification: null,
    }, now)
  }

  applyWhatIf(adoptPlan = false, now = this.now()): GuideActionResult {
    if (this.questionState?.kind === 'ask_power') {
      return { ok: false, reason: 'POWER_CONSENT_REQUIRED', message: '请先确认是否按图上插座位置找座' }
    }
    const preview = this.whatIf
    if (!preview) return { ok: false, reason: 'NO_PREVIEW', message: '当前没有试算预览' }
    if (!this.board) return { ok: false, reason: 'NO_DATA', message: '当前没有有效座位数据' }
    if (!this.isSnapshotFresh(now)) {
      this.suspendForFreshness(this.latestCaptureMs === null || !Number.isFinite(this.latestCaptureMs) ? 'NO_OBSERVATION' : 'STALE', now)
      this.clearWhatIf()
      return { ok: false, reason: 'STALE_DATA', message: '当前观测已过期，试算已关闭' }
    }
    if (this.previewRevision !== this.revision || ['SUSPENDED', 'ENDED', 'IDLE', 'LAYOUT_UNSUPPORTED'].includes(this.state)) {
      this.clearWhatIf()
      return { ok: false, reason: 'INVALID_PLAN', message: '任务或座位已更新，请重新试算。' }
    }
    const targetPlan = preview.primary
    if (adoptPlan) {
      if (!targetPlan) return { ok: false, reason: 'NO_PLAN', message: '试算中没有可采用的单一方案' }
      if (!preview.adoptable) return { ok: false, reason: 'NOT_ADOPTABLE', message: '试算结果包含多个取舍，请先修改条件或关闭预览后选择' }
      const patch = preview.conditionsPatch
      const applyPrefs = { ...(patch.preferences ?? {}) }
      if (targetPlan.segmentCount > 1) applyPrefs.allowSplit = true
      // 在隔离副本中按拟议条件校验，失败不改变正式偏好、避开或到场进度。
      const candidate = this.simulateAgent({ now })
      const conditions = { ...patch, preferences: applyPrefs }
      const proposed = candidate?.applyConditionsPatch(conditions, now)
      const record = candidate?.planViewToRecord(targetPlan, now)
      if (!candidate || !proposed?.ok || !record || !candidate.planStillValid(record) || record.powerMatched < targetPlan.powerMatched) {
        return { ok: false, reason: 'INVALID_PLAN', message: '条件或匹配席位已变化，请重新试算。' }
      }
      const conditionResult = this.applyConditionsPatch(conditions, now)
      if (!conditionResult.ok) return conditionResult
      const adoptResult = this.adoptCellsFromPreview(targetPlan, now)
      if (!adoptResult.ok) return adoptResult
      this.whatIf = null
      return { ok: true, message: '已按试算条件采用方案' }
    }
    const conditionResult = this.applyConditionsPatch(preview.conditionsPatch, now)
    if (!conditionResult.ok) return conditionResult
    this.clearWhatIf()
    return { ok: true, message: '已按试算条件修改当前任务' }
  }

  closeWhatIf(): void {
    this.clearWhatIf()
  }

  private previewComparisonPlan(plan: PlanRecord, label: string, conditionsPatch: GuideActionPatch, adoptLabel: string, now: number): void {
    const view = planToView(plan, 'B', 'comparison')
    if (!view) return
    this.previewRevision = this.revision
    this.whatIf = {
      active: true,
      label,
      changes: [plan.segmentCount > 1 ? `分 ${plan.segmentCount} 段：${segmentsLabel(plan)}` : `同排连续 ${plan.cellIds.length} 席`, `位于${plan.regionText}`],
      baseline: this.primaryPlan ? `当前首选 ${this.primaryPlan.regionText} ${segmentsLabel(this.primaryPlan)}` : '尚未采用方案',
      state: 'ACTIVE',
      stateLabel: '试算预览',
      explanation: `预览：${label}`,
      summary: `先查看 ${plan.regionText} 的 ${plan.cellIds.length} 席方案；确认前不会改变当前偏好或采用方案。`,
      reasons: [
        ...(plan.powerRequired > 0 ? [plan.powerNote] : []),
        plan.segmentCount > 1 ? '采用即授权本次分排' : '同排连续',
      ],
      primary: view,
      backup: null,
      comparison: null,
      plans: [view],
      conditionsPatch,
      adoptable: true,
      adoptLabel,
      conflict: null,
      baselineSignature: this.primaryPlan?.signature ?? null,
      createdAt: now,
    }
  }

  private undoLastPreference(now: number): GuideActionResult {
    const prev = this.preferenceUndoStack.pop()
    if (!prev) return { ok: false, reason: 'NO_UNDO', message: '当前没有可撤回的本轮偏好修改' }
    this.revision += 1
    this.prefs = { ...prev.prefs }
    this.power = { ...prev.power }
    this.whatIf = null
    this.clearNegotiationMemory()
    this.lastActionError = null
    this.record('ACT', '撤回最近一次偏好修改', '已恢复上一组本轮偏好，不恢复旧座位、已坐人数、工单或平台限制。', 'neutral', now)
    this.recordDecision('DECISION', '已撤回', '撤回最近一次本轮偏好修改', '使用最新座位快照重新求解', 'info', now)
    if (this.board && !['IDLE', 'SUSPENDED', 'LAYOUT_UNSUPPORTED', 'ENDED', 'SEATED'].includes(this.state)) {
      this.setState('ACTIVE', now)
      this.recompute('undo_preference', now)
    } else if (this.board && this.state === 'SEATED' && this.preferenceUndoStack.length >= 0) {
      this.recompute('undo_preference', now)
    }
    return { ok: true, message: '已撤回最近一次偏好修改' }
  }

  private currentFollowUpList(): Array<{ role: 'A' | 'B' | 'PRIMARY' | 'BACKUP'; signature: string; label: string }> {
    if (this.state === 'COMPARING' && this.planA && this.planB) {
      return [
        { role: 'A', signature: this.planA.signature, label: '方案 A' },
        { role: 'B', signature: this.planB.signature, label: '方案 B' },
      ]
    }
    const list: Array<{ role: 'PRIMARY' | 'BACKUP'; signature: string; label: string }> = []
    const primary = this.adoptedPlan ?? this.primaryPlan
    if (primary) list.push({ role: 'PRIMARY', signature: primary.signature, label: '第一个方案' })
    if (this.backupPlan && this.backupPlan.signature !== primary?.signature) list.push({ role: 'BACKUP', signature: this.backupPlan.signature, label: '第二个方案' })
    return list
  }

  private resolveFollowUp(parsed: ParsedPreferenceText, now: number): { ok: boolean; message: string } {
    if (['IDLE', 'SUSPENDED', 'ENDED', 'SEATED', 'LAYOUT_UNSUPPORTED'].includes(this.state)) {
      return { ok: false, message: '当前没有可采用的方案，请先取得最新座位信息。' }
    }
    if (parsed.useLast) {
      if (this.whatIf?.active && this.whatIf.adoptable) {
        const result = this.applyWhatIf(true, now)
        return { ok: result.ok, message: result.message ?? (result.ok ? '已采用刚才预览的方案' : '刚才预览的方案已失效') }
      }
      return { ok: false, message: '刚才的方案已经失效，已按最新座位重新展示候选。' }
    }
    if (parsed.referSide) {
      const side = parsed.referSide
      const matches = [this.planA, this.planB].filter((plan) => plan && plan.cellIds.every((id) => {
        const cell = this.board?.byId.get(id)
        return !!cell && regionMatches(side, cell, this.board!)
      }))
      if (this.state === 'COMPARING' && matches.length !== 1) {
        return { ok: false, message: '无法按方位唯一确定方案，请点选方案卡片。' }
      }
      const matchPlan = matches[0]
      if (this.state === 'COMPARING' && matchPlan) {
        if (this.compareKindOfQuestion() === 'region_vs_connect' && matchPlan === this.planB) {
          this.previewComparisonPlan(matchPlan, '先看另一侧连座', { preferences: { allowCrossRegion: true, allowSplit: true } }, '同意本次跨区并采用', now)
          return { ok: true, message: `已预览${matchPlan.regionText}方案，确认后才采用` }
        }
        const role = matchPlan === this.planA ? 'A' : 'B'
        const result = this.adoptByRole(role, now)
        return { ok: result.ok, message: result.message ?? (result.ok ? '已选择对应方案' : '该方案已失效') }
      }
      if (this.currentPowerMap().available) {
        const result = this.updatePreferences({ powerSide: side }, now)
        return { ok: result.ok, message: result.ok ? `已按${side === 'LEFT' ? '左端' : '右端'}参考点查找` : (result.message ?? '无法按该侧查找') }
      }
      return { ok: false, message: '当前没有可对应的方案或插座参考点，请先选择。' }
    }
    const index = (parsed.ordinal ?? 1) - 1
    const visible = this.currentFollowUpList()
    if (index < 0 || index >= visible.length) {
      this.recompute('follow_up', now)
      return { ok: false, message: `第 ${parsed.ordinal} 个方案已不满足最新座位状态或已不存在，已重新展示最新选项。` }
    }
    if (this.changedOrdinals.delete(index)) {
      return { ok: false, message: '座位更新后这个序号对应的方案已变化，请核对最新卡片后再选。' }
    }
    const chosen = visible[index]!
    if (chosen.role === 'A' || chosen.role === 'B') {
      const record = chosen.role === 'A' ? this.planA : this.planB
      if (!record || !this.planStillValid(this.rebindPlan(record))) {
        this.recompute('follow_up', now)
        return { ok: false, message: '该方案已不满足最新座位状态，已撤下并重新展示选项。' }
      }
      if (this.compareKindOfQuestion() === 'region_vs_connect' && chosen.role === 'B') {
        this.previewComparisonPlan(record, '先看另一侧连座', { preferences: { allowCrossRegion: true, allowSplit: true } }, '同意本次跨区并采用', now)
        this.recordDecision('DECISION', '待确认', `选择第 ${parsed.ordinal} 个方案`, '仅预览，跨区采用需另行确认', 'waiting', now)
        return { ok: true, message: '已先预览另一侧连座方案；跨区采用需再点确认。' }
      }
      const result = this.adoptByRole(chosen.role, now)
      return { ok: result.ok, message: result.message ?? (result.ok ? `已采用第 ${parsed.ordinal} 个可见方案` : '该方案已失效') }
    }
    const result = this.adoptByRole(chosen.role, now)
    return { ok: result.ok, message: result.message ?? (result.ok ? `已采用第 ${parsed.ordinal} 个可见方案` : '该方案已失效') }
  }

  private adoptByRole(role: 'A' | 'B' | 'PRIMARY' | 'BACKUP', now: number): GuideActionResult {
    return this.adoptPlan(role, undefined, now)
  }

  private compareKindOfQuestion(): string | undefined {
    return this.questionState?.kind === 'compare' ? this.questionState.compareKind : undefined
  }

  private planRecordFromCellIds(cellIds: string[], now: number): PlanRecord | null {
    if (!this.board) return null
    const sorted = [...cellIds].sort((a, b) => {
      const ca = this.board!.byId.get(a)
      const cb = this.board!.byId.get(b)
      if (!ca || !cb) return a.localeCompare(b)
      return ca.row - cb.row || ca.col - cb.col
    })
    const result = solveGuide({
      board: this.board,
      selectable: new Set(sorted),
      pendingCount: 0,
      need: sorted.length,
      preferences: { ...this.prefs, region: 'ANY', regionLevel: 'soft', allowSplit: true },
      anchors: this.anchorCellIds,
      nearCellId: this.nearCellId,
      power: this.powerSolveConfig(),
    })
    const base = result.primary ?? result.planA ?? result.planB
    if (!base) {
      // 单个方案也可能因 power 条件返回 wait：直接用单座规则合成并附加电源摘要。
      if (sorted.length !== 1) return null
      const cell = this.board.byId.get(sorted[0]!)
      if (!cell) return null
      const fallback = solveGuide({
        board: this.board,
        selectable: new Set(sorted),
        pendingCount: 0,
        need: 1,
        preferences: { ...this.prefs, region: 'ANY', regionLevel: 'soft', allowSplit: true, neighborBothEmpty: false },
        anchors: this.anchorCellIds,
        nearCellId: this.nearCellId,
        power: null,
      })
      if (!fallback.primary || fallback.primary.cellIds.join('|') !== sorted.join('|')) return null
      return this.safeRecord({ ...fallback.primary, cellIds: sorted }, now)
    }
    if (base.cellIds.join('|') !== sorted.join('|')) return null
    return this.safeRecord({ ...base, cellIds: sorted }, now)
  }

  private needScopeClarification(parsed: ParsedPreferenceText): boolean {
    if (!parsed.reseatRequest) return false
    if (parsed.reseatScope || parsed.onlyMe || parsed.keepPeers || parsed.reseatCount !== undefined) return false
    if (this.needCount() <= 1) return false
    return this.needCount() > 1 && this.seatedCellIds.size === 0
  }

  noteSelectedCell(cellId: string | null): void {
    this.selectedCellId = cellId
  }

  notePowerPointClick(pointId: string): boolean {
    const map = this.currentPowerMap()
    const point = map.points.find((item) => item.id === pointId)
    if (!point) return false
    this.lastPowerPointId = point.id
    this.lastPowerSide = point.side
    return true
  }

  private resolvePowerPoint(side?: PowerSide, pointId?: string | null): ResolvedPowerMap['points'][number] | null {
    const map = this.currentPowerMap()
    if (!map.available) return null
    if (pointId) {
      const direct = map.points.find((point) => point.id === pointId)
      if (direct) return direct
    }
    if (side && side !== 'ANY') return map.points.find((point) => point.side === side) ?? null
    if (this.lastPowerPointId) {
      const last = map.points.find((point) => point.id === this.lastPowerPointId)
      if (last) return last
    }
    if (this.lastPowerSide) {
      const bySide = map.points.find((point) => point.side === this.lastPowerSide)
      if (bySide) return bySide
    }
    return map.points.length === 1 ? map.points[0]! : null
  }

  private applyPointCorrection(kind: PowerCorrectionKind, opts: { side?: PowerSide; cellId?: string }, now: number): boolean {
    const map = this.currentPowerMap()
    if (!map.available) {
      this.clarification = '该教室暂无插座位置资料，不能按点位纠正；普通选座仍可用'
      this.proposals = { ...this.proposals, clarification: this.clarification }
      return false
    }
    const point = this.resolvePowerPoint(opts.side)
    if (!point) {
      this.clarification = '请先点选左端或右端的插座参考点，再说明现场情况'
      this.proposals = { ...this.proposals, clarification: this.clarification }
      return false
    }
    const cellId = opts.cellId ?? this.selectedCellId ?? point.frontCellId
    this.powerCorrections.set(point.id, kind === 'CABLE_SHORT' ? { kind, cellId } : { kind })
    this.lastPowerPointId = point.id
    this.lastPowerSide = point.side
    this.whatIf = null
    this.clarification = null
    this.revision += 1
    this.record('PERCEIVE', `本轮现场插座纠正：${powerCorrectionLabel(kind) ?? '现场纠正'}`, '仅影响当前任务该参考点的电源匹配，不改共享配置、四态、限制或平台工单。', 'warn', now)
    this.recordDecision('ACTION', '已记录现场纠正', `${point.label}：${powerCorrectionLabel(kind) ?? '现场纠正'}`, '只调整本轮匹配，不写长期记录；可撤销', 'info', now)
    if (this.board && !['IDLE', 'SUSPENDED', 'LAYOUT_UNSUPPORTED', 'ENDED'].includes(this.state)) {
      if (this.state === 'SEATED') this.setState('ACTIVE', now)
      this.recompute('preference', now)
    }
    return true
  }

  undoPointCorrection(pointId?: string, now = this.now()): GuideActionResult {
    let target = pointId ?? this.lastPowerPointId
    if (!target && this.powerCorrections.size === 1) target = [...this.powerCorrections.keys()][0] ?? null
    if (!target || !this.powerCorrections.has(target)) {
      return { ok: false, reason: 'NO_CORRECTION', message: '当前没有可撤销的现场点位纠正' }
    }
    this.powerCorrections.delete(target)
    this.whatIf = null
    this.clarification = null
    this.revision += 1
    this.record('ACT', '撤销现场插座纠正', '已按最新快照重新检查该参考点。', 'neutral', now)
    this.recordDecision('ACTION', '已撤销纠正', '撤销本轮点位纠正', '按最新快照重新检查', 'info', now)
    if (this.board && !['IDLE', 'SUSPENDED', 'LAYOUT_UNSUPPORTED', 'ENDED'].includes(this.state)) {
      this.recompute('preference', now)
    }
    return { ok: true }
  }

  private buildRepairProposal(parsed: ParsedPreferenceText, text: string): RepairProposalView | null {
    const understanding = parseIssueText(text)
    const isPower = !!parsed.powerFault || (understanding.type === 'FACILITY' && /插座|插口|电源|充电口/.test(understanding.description ?? ''))
    if (!isPower && (!understanding.description || (understanding.type !== 'FACILITY' && understanding.type !== 'DAMAGED'))) {
      return this.proposals.repair?.submitted ? null : this.proposals.repair
    }
    const proposalId = ++this.repairSequence
    const map = this.currentPowerMap()
    if (isPower) {
      const sideCandidate = parsed.faultSide && parsed.faultSide !== 'ANY' ? parsed.faultSide : undefined
      const point = map.available ? this.resolvePowerPoint(sideCandidate ?? undefined) : null
      const side = point?.side ?? (sideCandidate === 'LEFT' || sideCandidate === 'RIGHT' ? sideCandidate : null)
      const faultWord = /松|脱落/.test(text) ? '松动' : /不通电|没电|断电|无电/.test(text) ? '不通电' : /坏|损坏|故障/.test(text) ? '损坏' : '异常'
      let locationText = ''
      if (point && point.label === '中间座区后墙左端') locationText = '中间座区最后一排左端后墙插座'
      else if (point && point.label === '中间座区后墙右端') locationText = '中间座区最后一排右端后墙插座'
      else if (point) locationText = `${point.label}插座`
      else if (side === 'LEFT') locationText = '后墙左端插座'
      else if (side === 'RIGHT') locationText = '后墙右端插座'
      else locationText = '后墙插座'
      const description = `${locationText}${faultWord}，请检修`
      const referenceCellId = point?.frontCellId ?? this.selectedCellId ?? null
      const board = this.board
      const referenceCell = referenceCellId && board ? board.byId.get(referenceCellId) : undefined
      const referenceSeatKey = referenceCell?.seatKey ?? null
      const referenceLabel = referenceCell && board ? `${cellZoneText(board, referenceCell)} · 第${referenceCell.row}排第${referenceCell.col}列` : null
      return {
        kind: 'repair',
        proposalId,
        type: 'FACILITY',
        description,
        faultPointId: point?.id ?? null,
        faultPointLabel: point?.label ?? (side === 'LEFT' ? '后墙左端' : side === 'RIGHT' ? '后墙右端' : null),
        faultSide: side,
        referenceCellId,
        referenceSeatKey,
        referenceLabel,
        requiresReference: !referenceCellId,
        note: `报修对象为后墙插座，座位只用于定位${map.status !== 'VERIFIED' ? '；插座位置为常见位置，待现场确认' : ''}${!referenceCellId ? '；请先点选一个合法座位作为定位参照' : ''}`,
        submitted: false,
        receiptTicketNo: null,
      }
    }
    const referenceCellId = this.selectedCellId
    const board = this.board
    const referenceCell = referenceCellId && board ? board.byId.get(referenceCellId) : undefined
    return {
      kind: 'repair',
      proposalId,
      type: understanding.type === 'FACILITY' ? 'FACILITY' : 'DAMAGED',
      description: understanding.description!,
      faultPointId: null,
      faultPointLabel: null,
      faultSide: null,
      referenceCellId: referenceCellId ?? null,
      referenceSeatKey: referenceCell?.seatKey ?? null,
      referenceLabel: referenceCell && board ? `${cellZoneText(board, referenceCell)} · 第${referenceCell.row}排第${referenceCell.col}列` : null,
      requiresReference: !referenceCellId,
      note: `${!referenceCellId ? '请先点选原座再确认报修对象；' : ''}${understanding.type === 'FACILITY' ? '座位仅用于定位设施' : '报修对象为原座位'}，草稿可编辑，提交前不会签发或建单。`,
      submitted: false,
      receiptTicketNo: null,
    }
  }

  private powerAtSide(side: PowerSide): PowerDemandState {
    return {
      ...this.power,
      mode: this.power.mode === 'off' ? 'soft' : this.power.mode,
      side,
      requested: this.power.mode === 'off' ? 1 : Math.max(1, this.power.requested),
      assignment: this.power.mode === 'off' ? 'ME' : this.power.assignment,
      confirmedPosition: true,
    }
  }

  private buildReseatProposal(parsed: ParsedPreferenceText, targetSide: PowerSide | null, now: number): ReseatProposalView {
    const group = this.groupSize
    const need = this.needCount()
    let fill = 1
    if (parsed.reseatCount !== undefined) fill = parsed.reseatCount
    else if (this.state === 'SEATED' || this.seatedCount >= group) fill = 1
    else if (need === 1) fill = 1
    else if (parsed.onlyMe || parsed.keepPeers) fill = 1
    else if (parsed.reseatScope === 'GROUP') fill = Math.max(1, need)
    fill = Math.max(1, Math.min(group, fill))
    // 已坐人数只认用户确认。缺口仍大于换座数时，先追问同伴进度。
    const needsProgress = fill < need
    const preserved = Math.min(this.seatedCount, group - fill)
    const effectiveAvoid = this.selectedCellId ?? this.proposals.repair?.referenceCellId ?? null
    const tempView = needsProgress ? null : this.simulateVariant({
      groupSize: group,
      seatedCount: preserved,
      extraAvoid: effectiveAvoid ? [effectiveAvoid] : [],
      nearCellId: effectiveAvoid ?? this.nearCellId,
      prefs: { allowCrossRegion: true, allowSplit: !this.prefs.splitForbidden },
      power: targetSide ? this.powerAtSide(targetSide) : undefined,
      now,
    })
    const planSource = tempView
      ? tempView.primary ?? tempView.comparison?.plans[0] ?? tempView.adopted ?? null
      : null
    let plan: GuideProposalPlanView | null = planSource && planSource.cellCount === fill
      ? {
          signature: planSource.signature,
          cellIds: [...planSource.cellIds],
          seatKeys: [...planSource.seatKeys],
          segmentCount: planSource.segmentCount,
          cellCount: planSource.cellCount,
          regionText: planSource.regionText,
          powerMatched: planSource.powerMatched,
          powerRequired: planSource.powerRequired,
          powerNote: planSource.powerNote,
          revision: this.revision,
        }
      : null
    let invalidReason: string | null = null
    if (needsProgress) {
      invalidReason = '还有多位同伴未确认落座，请先更新已坐好人数，再提出换座。'
    } else if (!plan) {
      invalidReason = tempView && ['SUSPENDED', 'LAYOUT_UNSUPPORTED'].includes(tempView.state)
        ? tempView.explanation.title
        : tempView && tempView.state === 'WAITING'
          ? `${tempView.explanation.title}${tempView.explanation.summary ? `：${tempView.explanation.summary}` : ''}`
          : '当前没有可行的换座方案（可能需要跨区、分排或等待新的空位）'
    }
    const region = this.prefs.region
    const requiresCrossRegion = Boolean(plan && region !== 'ANY' && this.board && plan.cellIds.some((id) => {
      const cell = this.board!.byId.get(id)
      return cell ? !regionMatches(region, cell, this.board!) : true
    }))
    let separatedFromPeers = false
    if (plan && this.seatedCellIds.size > 0 && this.board?.trustedAdjacency) {
      const nearPeers = new Set<string>()
      for (const id of this.seatedCellIds) {
        const adj = this.board.adjacency.get(id)
        if (adj?.left) nearPeers.add(adj.left)
        if (adj?.right) nearPeers.add(adj.right)
      }
      if (plan.cellIds.length > 0 && !plan.cellIds.some((id) => this.seatedCellIds.has(id) || nearPeers.has(id))) separatedFromPeers = true
    }
    const requiresSplit = Boolean(plan && (plan.segmentCount > 1 || separatedFromPeers))
    if (requiresSplit && this.prefs.splitForbidden) {
      invalidReason = '本次要求不能拆分，当前没有与同伴连座的替换席。'
      plan = null
    }
    const powerNote = plan?.powerNote || ''
    const parts = [`仅换 ${fill} 席`, needsProgress ? '同伴进度待确认' : preserved > 0 ? `保留 ${preserved} 人` : '整组重新安排']
    if (requiresCrossRegion) parts.push('需同意本次跨区')
    if (requiresSplit) parts.push(separatedFromPeers ? '与保留同伴分开，需同意分排' : '需同意分排')
    if (powerNote) parts.push(powerNote)
    if (invalidReason) parts.push(invalidReason)
    void now
    return {
      kind: 'reseat',
      targetSide,
      originalSeated: this.seatedCount,
      count: fill,
      preservedSeats: preserved,
      fillSeats: fill,
      requiresCrossRegion,
      requiresSplit,
      powerNote,
      description: parts.join('；'),
      plan,
      invalidReason,
      avoidCellId: effectiveAvoid,
    }
  }

  acceptReseatProposal(now = this.now()): GuideActionResult {
    const proposal = this.proposals.reseat
    if (!proposal) return { ok: false, reason: 'NO_PROPOSAL', message: '当前没有待确认的换座提案' }
    if (this.state === 'ENDED' || this.state === 'SUSPENDED' || this.state === 'LAYOUT_UNSUPPORTED' || !this.board) {
      return { ok: false, reason: 'NOT_READY', message: '当前状态无法采用换座提案，请等待有效快照' }
    }
    if (!this.isSnapshotFresh(now)) {
      this.suspendForFreshness(this.latestCaptureMs === null || !Number.isFinite(this.latestCaptureMs) ? 'NO_OBSERVATION' : 'STALE', now)
      return { ok: false, reason: 'STALE_DATA', message: '当前观测已超过 90 秒有效期或缺少有效采集时间，已撤回方案' }
    }
    if (proposal.invalidReason || !proposal.plan) {
      this.recordDecision('RESULT', '失败', '换座提案不可用', proposal.invalidReason ?? '没有可行换座方案', 'rejected', now)
      return { ok: false, reason: 'NO_PLAN', message: proposal.invalidReason ?? '当前没有可行换座方案；报修草稿仍保留' }
    }
    const targetCells = proposal.plan.cellIds
    const trial = this.simulateAgent({
      seatedCount: proposal.preservedSeats,
      extraAvoid: proposal.avoidCellId ? [proposal.avoidCellId] : [],
      nearCellId: proposal.avoidCellId ?? this.nearCellId,
      prefs: {
        allowCrossRegion: this.prefs.allowCrossRegion || proposal.requiresCrossRegion,
        allowSplit: !this.prefs.splitForbidden && (this.prefs.allowSplit || proposal.requiresSplit),
      },
      power: proposal.targetSide ? this.powerAtSide(proposal.targetSide) : undefined,
      now,
    })
    const base = trial?.planRecordFromCellIds(targetCells, now)
    const changed = this.seatedCount !== proposal.originalSeated || this.groupSize !== proposal.preservedSeats + proposal.count
    const unapprovedCross = this.prefs.region !== 'ANY' && !trial?.prefs.allowCrossRegion &&
      targetCells.some((id) => {
        const cell = this.board!.byId.get(id)
        return !cell || !regionMatches(this.prefs.region, cell, this.board!)
      })
    if (!trial || !base || changed || unapprovedCross || (proposal.requiresSplit && this.prefs.splitForbidden) ||
        !trial.planStillValid(base) || base.powerMatched < proposal.plan.powerMatched || base.powerRequired !== proposal.plan.powerRequired) {
      const message = '席位、用电匹配或同行条件已变化，请重新提出换座。'
      this.proposals = { ...this.proposals, reseat: { ...proposal, plan: null, invalidReason: message } }
      this.recordDecision('RESULT', '失败', '换座提案已失效', message, 'rejected', now)
      return { ok: false, reason: 'INVALID_PLAN', message }
    }
    this.proposals = { ...this.proposals, reseat: null, clarification: null }
    this.prefs.allowCrossRegion = trial.prefs.allowCrossRegion
    this.prefs.allowSplit = trial.prefs.allowSplit
    if (proposal.targetSide) {
      this.power = { ...trial.power }
      this.lastPowerSide = proposal.targetSide === 'ANY' ? null : proposal.targetSide
      this.lastPowerPointId = this.currentPowerMap().points.find((point) => point.side === proposal.targetSide)?.id ?? null
    }
    this.avoidedCellIds = trial.avoidedCellIds
    this.nearCellId = trial.nearCellId
    this.seatedCount = proposal.preservedSeats
    if (proposal.avoidCellId) this.seatedCellIds.delete(proposal.avoidCellId)
    this.trimSeatedCells()
    this.endedReason = null
    this.clearNegotiationMemory()
    this.revision += 1
    const fresh: PlanRecord = { ...base, revision: this.revision, createdAt: now }
    this.adoptedPlan = fresh
    this.primaryPlan = fresh
    this.backupPlan = null
    this.clearComparison()
    this.questionState = null
    this.clearWhatIf()
    this.setState('ACTIVE', now)
    this.explanation = {
      title: '已采用换座提案',
      summary: `已为 ${fresh.cellIds.length} 席安排${fresh.regionText}位置${proposal.preservedSeats > 0 ? `，保留其余 ${proposal.preservedSeats} 人不动` : ''}。仅更新本地引导，不占座、不改平台状态。`,
      reasons: [
        `本次补位 ${proposal.fillSeats} 席，保留 ${proposal.preservedSeats} 人`,
        ...(proposal.powerNote ? [proposal.powerNote] : []),
        '换座与报修相互独立；报修仍需单独点击“确认并上报”',
      ],
    }
    this.record('ACT', '采用换座提案', this.explanation.summary, 'good', now)
    this.recordDecision('DECISION', '已采用', '接受换座提案', this.explanation.summary, 'adopted', now)
    this.captureVisiblePlans()
    return { ok: true }
  }

  dismissReseatProposal(now = this.now()): boolean {
    if (!this.proposals.reseat) return false
    this.proposals = { ...this.proposals, reseat: null, clarification: null }
    this.recordDecision('DECISION', '已拒绝', '不采用换座提案', '保留其他提案与当前方案', 'rejected', now)
    return true
  }

  dismissRepairProposal(now = this.now()): boolean {
    if (!this.proposals.repair) return false
    const submitted = this.proposals.repair.submitted
    this.proposals = { ...this.proposals, repair: null, clarification: null }
    if (submitted) this.recordDecision('DECISION', '已收起', '收起本次上报记录', '可在本人反馈中查询后续进展', 'info', now)
    else this.recordDecision('DECISION', '已拒绝', '不整理报修草稿', '不签发、不建单', 'rejected', now)
    return true
  }

  markRepairProposalSubmitted(now = this.now()): void {
    if (!this.proposals.repair) return
    this.proposals = { ...this.proposals, repair: { ...this.proposals.repair, submitted: true } }
    this.recordDecision('ACTION', '已发送、结果待核实', '已在报修面板独立确认并提交', '请求由 RepairSession 管理；不因换座改绑', 'sent_unverified', now)
  }

  markRepairProposalReceipt(ticketNo: string, now = this.now()): void {
    if (!this.proposals.repair) return
    this.proposals = { ...this.proposals, repair: { ...this.proposals.repair, submitted: true, receiptTicketNo: ticketNo } }
    this.recordDecision('RESULT', '已收到回执', '本人上报记录已更新', `工单回执 ${ticketNo.slice(0, 6)}… 已收到`, 'receipt', now)
  }

  notifyRepairPending(now = this.now()): void {
    this.recordDecision('RESULT', '结果待核实', '上报请求超时或回执未确认', '保留原键，可先查本人记录再决定重试', 'sent_unverified', now)
  }

  private cancelPowerQuestion(): boolean {
    this.sessionPowerPositionConsent = false
    if (this.questionState?.kind !== 'ask_power') return false
    this.questionState = null
    this.pendingPowerPatch = null
    this.pendingPowerText = null
    return true
  }

  updatePreferences(patch: GuidePreferencePatch, now = this.now()): GuideActionResult {
    if (patch.region !== undefined && !isRegionPreference(patch.region)) {
      return { ok: false, reason: 'INVALID_REGION', message: '无效的区域偏好' }
    }
    const powerLike = patch.powerMode !== undefined || patch.powerSide !== undefined || patch.powerCount !== undefined || patch.powerAssignment !== undefined
    const countPatch = patch.powerCount !== undefined
      ? Number.isInteger(patch.powerCount) && patch.powerCount >= 0 ? patch.powerCount : -1
      : undefined
    if (countPatch !== undefined && countPatch < 0) {
      this.lastActionError = '需要靠近电源的人数必须为不小于 0 的整数'
      return { ok: false, reason: 'INVALID_POWER_COUNT', message: this.lastActionError }
    }
    if (countPatch !== undefined && countPatch > this.needCount()) {
      this.lastActionError = `需要靠近电源的 ${countPatch} 人不能超过待安排的 ${this.needCount()} 人`
      return { ok: false, reason: 'POWER_COUNT_EXCEEDS_NEED', message: this.lastActionError }
    }
    const nextPowerMode = patch.powerMode ?? (countPatch === 0 ? 'off' : this.power.mode)
    if (patch.powerMode === 'off' || countPatch === 0) this.cancelPowerQuestion()
    const nextPowerRequested = patch.powerMode === 'off' ? 0 : countPatch ?? (patch.powerAssignment === 'ALL' ? this.needCount() : this.power.requested)
    const changed = patch.region !== undefined || patch.regionLevel !== undefined || patch.neighborBothEmpty !== undefined ||
      patch.neighborLevel !== undefined || patch.goalPriority !== undefined || patch.allowSplit !== undefined ||
      patch.allowCrossRegion !== undefined || patch.allowNonAdjacent !== undefined || powerLike
    if (changed) this.pushPreferenceUndo()
    this.revision += 1
    if (patch.region !== undefined) this.prefs.region = patch.region
    if (patch.regionLevel !== undefined) this.prefs.regionLevel = patch.regionLevel
    if (patch.neighborBothEmpty !== undefined) this.prefs.neighborBothEmpty = patch.neighborBothEmpty
    if (patch.neighborLevel !== undefined) this.prefs.neighborLevel = patch.neighborLevel
    if (patch.goalPriority !== undefined) this.prefs.goalPriority = patch.goalPriority
    if (patch.allowSplit !== undefined) {
      this.prefs.allowSplit = patch.allowSplit
      this.prefs.splitForbidden = patch.splitForbidden ?? false
    }
    if (patch.allowCrossRegion !== undefined) this.prefs.allowCrossRegion = patch.allowCrossRegion
    if (patch.allowNonAdjacent !== undefined) this.prefs.allowNonAdjacent = patch.allowNonAdjacent
    if (patch.remember === false) this.prefs.remember = false
    if (powerLike) {
      this.power = {
        mode: nextPowerMode === 'off' ? 'off' : nextPowerMode,
        requested: nextPowerMode === 'off' ? 0 : nextPowerRequested,
        side: patch.powerSide ?? this.power.side,
        assignment: patch.powerAssignment ?? (patch.powerMode === 'off' ? 'SPECIFIED' : this.power.assignment),
        confirmedPosition: this.power.confirmedPosition,
      }
      if (patch.powerMode !== undefined && patch.powerMode !== 'off' && this.power.assignment === 'SPECIFIED' && this.power.requested === 0) {
        this.power.assignment = 'ME'
        this.power.requested = 1
      }
      if (patch.powerAssignment === 'ALL') this.power.requested = this.needCount()
      if (this.power.mode !== 'off' && this.power.assignment !== 'ALL' && this.power.requested > this.needCount() && this.needCount() > 0) {
        this.askPowerCount = true
      } else if (patch.powerCount !== undefined || this.power.mode === 'off') {
        this.askPowerCount = false
      } else if (!this.askPowerCount) {
        this.syncPowerForProgress()
      }
    }
    this.whatIf = null
    this.clearNegotiationMemory()
    this.lastActionError = null
    if (patch.remember === true) this.requestMemoryReview(now)
    if (patch.remember === false) {
      this.memoryProposal = null
      this.memory = { ...defaultGuideMemory(), updatedAt: iso(now) }
      this.emitMemory()
    }
    if (this.board && ['ACTIVE', 'COMPARING', 'NEGOTIATING', 'WAITING'].includes(this.state)) {
      this.setState('ACTIVE', now)
      this.recompute('preference', now)
    }
    return { ok: true }
  }

  private buildMemoryProposal(reason: string, now = this.now()): MemoryProposalView {
    const current = this.memory
    const next = {
      region: this.prefs.region,
      regionLevel: this.prefs.regionLevel,
      neighborBothEmpty: this.prefs.neighborBothEmpty,
      goalPriority: this.prefs.goalPriority,
      powerNear: this.power.mode !== 'off',
    }
    const changes: string[] = []
    if (current.region !== next.region || current.regionLevel !== next.regionLevel) {
      changes.push(`区域：${regionLabel(current.region)}（${current.regionLevel === 'hard' ? '必须' : '尽量'}）→ ${regionLabel(next.region)}（${next.regionLevel === 'hard' ? '必须' : '尽量'}）`)
    }
    if (current.neighborBothEmpty !== next.neighborBothEmpty) changes.push(`邻座：${current.neighborBothEmpty ? '希望旁边没人' : '不限'}→ ${next.neighborBothEmpty ? '希望旁边没人' : '不限'}`)
    if (current.goalPriority !== next.goalPriority) changes.push(`取舍：${current.goalPriority === 'keep' ? '优先保留原位置' : '优先同排连座'}→ ${next.goalPriority === 'keep' ? '优先保留原位置' : '优先同排连座'}`)
    if (Boolean(current.powerNear) !== next.powerNear) changes.push(`插座：${current.powerNear ? '通常优先靠近插座' : '不默认靠近插座'}→ ${next.powerNear ? '通常优先靠近插座' : '不默认靠近插座'}`)
    if (changes.length === 0) changes.push(`保持当前软偏好（${regionLabel(next.region)}、${next.neighborBothEmpty ? '旁边没人' : '邻座不限'}、${next.powerNear ? '通常优先靠近插座' : '不默认靠近插座'}）`)
    void now
    return { changes, next, reason }
  }

  confirmMemoryProposal(now = this.now()): GuideActionResult {
    if (!this.memoryProposal) return { ok: false, reason: 'NO_PROPOSAL', message: '当前没有待确认的记忆变更' }
    const next = this.memoryProposal.next
    this.memory = {
      version: 1,
      remember: true,
      region: next.region,
      regionLevel: next.regionLevel,
      neighborBothEmpty: next.neighborBothEmpty,
      goalPriority: next.goalPriority,
      powerNear: Boolean(next.powerNear),
      updatedAt: iso(now),
    }
    this.prefs.remember = true
    this.memoryProposal = null
    this.emitMemory()
    this.record('MEMORY', '确认保存偏好记忆', '仅保存软偏好；不含人数、方位、故障、试算或临时避开。', 'good', now)
    this.recordDecision('DECISION', '已确认记忆', '保存下次默认软偏好', this.memoryProposal ? '' : '已按确认内容保存', 'adopted', now)
    this.syncAgentAfterMemory()
    return { ok: true }
  }

  rejectMemoryProposal(now = this.now()): GuideActionResult {
    if (!this.memoryProposal) return { ok: false, reason: 'NO_PROPOSAL', message: '当前没有待确认的记忆变更' }
    this.memoryProposal = null
    this.record('MEMORY', '暂不记住偏好', '仅本次任务有效，后续不再重复提示。', 'neutral', now)
    return { ok: true }
  }

  private syncAgentAfterMemory(): void {
    if (this.board && ['ACTIVE', 'COMPARING', 'NEGOTIATING', 'WAITING'].includes(this.state)) {
      this.recompute('snapshot', this.now())
    }
  }

  setRegion(region: RegionPreference, level: 'hard' | 'soft' = this.prefs.regionLevel, now = this.now()): GuideActionResult {
    return this.updatePreferences({ region, regionLevel: level }, now)
  }

  setNeighborPreference(enabled: boolean, level: 'hard' | 'soft' = 'soft', now = this.now()): GuideActionResult {
    return this.updatePreferences({ neighborBothEmpty: enabled, neighborLevel: level }, now)
  }

  setGoalPriority(priority: 'keep' | 'connect', now = this.now()): GuideActionResult {
    return this.updatePreferences({ goalPriority: priority }, now)
  }

  setKeepPeers(enabled: boolean, now = this.now()): boolean {
    const result = this.updatePreferences({ goalPriority: enabled ? 'keep' : 'connect' }, now)
    return result.ok
  }

  requestMemoryReview(now = this.now()): void {
    this.memoryProposal = this.buildMemoryProposal('核对后点击“确认记住”，仅保存下次默认偏好。', now)
  }

  setRemember(enabled: boolean, now = this.now()): GuideActionResult {
    return this.updatePreferences({ remember: enabled }, now)
  }

  resetMemory(now = this.now()): void {
    const wasRemember = this.prefs.remember
    this.memory = defaultGuideMemory()
    this.memoryProposal = null
    this.prefs = { ...this.prefs, remember: false }
    this.emitMemory()
    if (!wasRemember) {
      this.prefs = { ...this.prefs, region: 'ANY', regionLevel: 'soft', neighborBothEmpty: false, neighborLevel: 'soft', goalPriority: 'connect' }
    }
    this.record('MEMORY', '清除偏好记忆', '仅影响后续任务默认偏好，当前任务可继续手动修改。', 'neutral', now)
  }

  setGroupSize(value: number, now = this.now()): GuideActionResult {
    if (typeof value !== 'number' || !Number.isFinite(value) || !Number.isInteger(value) || value <= 0) {
      const message = '总人数必须为大于 0 的整数（不能为空、负数或小数）'
      this.lastActionError = message
      return { ok: false, reason: 'INVALID_GROUP_SIZE', message }
    }
    if (value > 1000) {
      const message = '人数过大，已拒绝分配求解资源'
      this.lastActionError = message
      return { ok: false, reason: 'GROUP_TOO_LARGE', message }
    }
    const capacity = this.board?.cells.length ?? 0
    if (this.board && value > capacity) {
      const message = `当前教室最多容纳 ${capacity} 人，不能设置为 ${value} 人`
      this.lastActionError = message
      return { ok: false, reason: 'CAPACITY_EXCEEDED', message }
    }
    if (this.seatedCount > value) {
      const message = `已坐好 ${this.seatedCount} 人不能大于总人数 ${value} 人`
      this.lastActionError = message
      return { ok: false, reason: 'SEATED_EXCEEDS_GROUP', message }
    }
    if (value === this.groupSize) return { ok: true }
    this.groupSize = value
    this.revision += 1
    this.lastActionError = null
    this.adoptedPlan = null
    this.anchorCellIds = []
    this.whatIf = null
    this.syncPowerForProgress()
    this.record('PERCEIVE', '设置同行人数', `同行总人数设为 ${value} 人，本轮还需 ${this.needCount()} 席`, 'neutral', now)
    if (this.board && !['IDLE', 'SUSPENDED', 'ENDED', 'SEATED'].includes(this.state)) {
      this.setState('ACTIVE', now)
      this.recompute('group', now)
    }
    return { ok: true }
  }

  setSeatedCount(value: number, now = this.now()): GuideActionResult {
    if (typeof value !== 'number' || !Number.isFinite(value) || !Number.isInteger(value) || value < 0) {
      const message = '已坐好人数必须为不小于 0 的整数'
      this.lastActionError = message
      return { ok: false, reason: 'INVALID_SEATED_COUNT', message }
    }
    if (value > this.groupSize) {
      const message = `已坐好人数不能大于总人数 ${this.groupSize} 人`
      this.lastActionError = message
      return { ok: false, reason: 'SEATED_EXCEEDS_GROUP', message }
    }
    if (value === this.seatedCount) return { ok: true }
    this.seatedCount = value
    this.trimSeatedCells()
    this.revision += 1
    this.lastActionError = null
    this.anchorCellIds = []
    this.whatIf = null
    this.syncPowerForProgress()
    this.record('PERCEIVE', '更新到场进度', `已坐好 ${value} 人，剩余缺口 ${this.needCount()} 席`, 'neutral', now)
    if (this.board && !['IDLE', 'SUSPENDED', 'ENDED'].includes(this.state)) {
      if (this.needCount() === 0) {
        this.setState('ACTIVE', now)
        this.recompute('seated', now)
      } else {
        if (this.state === 'SEATED') this.setState('ACTIVE', now)
        this.setState('ACTIVE', now)
        this.recompute('seated', now)
      }
    }
    return { ok: true }
  }

  markSeated(cellId: string, now = this.now()): GuideActionResult {
    if (!this.board?.byId.has(cellId)) return { ok: false, reason: 'UNKNOWN_CELL', message: '座位不在当前页面' }
    if (this.seatedCellIds.has(cellId)) return { ok: true }
    this.seatedCellIds.add(cellId)
    const nextCount = Math.min(this.groupSize, Math.max(this.seatedCount, this.seatedCellIds.size))
    this.seatedCount = nextCount
    this.revision += 1
    this.record('ACT', '标记已坐好位置', '该位置仅作参考，不会再次分配给同行者。', 'neutral', now)
    if (this.state === 'SEATED') this.setState('ACTIVE', now)
    if (this.board && !['IDLE', 'SUSPENDED', 'ENDED'].includes(this.state)) this.recompute('seated', now)
    return { ok: true }
  }

  unmarkSeated(cellId: string, now = this.now()): boolean {
    if (!this.seatedCellIds.has(cellId)) return false
    this.seatedCellIds.delete(cellId)
    this.revision += 1
    if (this.seatedCount > this.seatedCellIds.size) this.seatedCount = this.seatedCellIds.size
    this.record('ACT', '取消已坐标记', '已移除本地已坐参考标记。', 'neutral', now)
    if (this.board && !['IDLE', 'SUSPENDED', 'ENDED'].includes(this.state)) {
      if (this.state === 'SEATED' && this.needCount() > 0) this.setState('ACTIVE', now)
      this.recompute('seated', now)
    }
    return true
  }

  finishSeated(now = this.now()): GuideActionResult {
    this.seatedCount = this.groupSize
    if (this.adoptedPlan) {
      for (const id of this.adoptedPlan.cellIds) this.seatedCellIds.add(id)
    } else if (this.primaryPlan) {
      for (const id of this.primaryPlan.cellIds) this.seatedCellIds.add(id)
    }
    this.revision += 1
    this.adoptedPlan = null
    this.clearPlans()
    this.questionState = null
    this.setState('SEATED', now)
    this.endedReason = 'SEATED'
    this.explanation = {
      title: '全员已坐好，引导已结束',
      summary: '已结束选座引导；仍可查看本人工单进度，或点击“有人要换座”重新开始补位。',
      reasons: [],
    }
    this.record('ACT', '已坐下，结束引导', '停止自动推荐，报修与工单进度仍可用。', 'good', now)
    return { ok: true }
  }

  requestReseat(count = 1, cellId?: string, now = this.now()): GuideActionResult {
    if (!Number.isInteger(count) || count <= 0 || count > this.groupSize) {
      return { ok: false, reason: 'INVALID_RESEAT_COUNT', message: '换座人数无效' }
    }
    if (this.state === 'ENDED') {
      const message = this.endedReason === 'ROOM_CLOSED' ? '教室当前不可用，无法换座' : '本次引导已结束，请重新开始任务'
      this.lastActionError = message
      return { ok: false, reason: 'TASK_ENDED', message }
    }
    if (this.state === 'LAYOUT_UNSUPPORTED') {
      const message = this.mappingError ?? '当前布局无法规划，请刷新后重试'
      this.lastActionError = message
      return { ok: false, reason: 'LAYOUT_UNSUPPORTED', message }
    }
    if (this.state === 'SUSPENDED') {
      const message = this.suspendedReason === 'STALE' || this.suspendedReason === 'NO_OBSERVATION'
        ? '当前观测已失效，已撤回方案；请等待新的有效快照后再换座'
        : '实时连接或布局尚未恢复；请等待新的有效快照后再换座'
      this.lastActionError = message
      return { ok: false, reason: 'NOT_READY', message }
    }
    if (!this.board) {
      const message = '尚未取得有效座位数据，请等待刷新后再换座'
      this.lastActionError = message
      return { ok: false, reason: 'NO_DATA', message }
    }
    if (!this.isSnapshotFresh(now)) {
      this.suspendForFreshness(this.latestCaptureMs === null || !Number.isFinite(this.latestCaptureMs) ? 'NO_OBSERVATION' : 'STALE', now)
      const message = this.suspendedReason === 'NO_OBSERVATION'
        ? '当前缺少有效观测时间，已撤回方案；请等待新的有效快照后再换座'
        : '当前观测已超过 90 秒有效期，已撤回方案；请等待新的有效快照后再换座'
      this.lastActionError = message
      return { ok: false, reason: 'STALE_DATA', message }
    }
    for (let i = 0; i < count; i += 1) {
      if (cellId && this.seatedCellIds.has(cellId)) {
        this.seatedCellIds.delete(cellId)
        cellId = undefined
      } else if (this.seatedCellIds.size > 0) {
        const last = [...this.seatedCellIds].at(-1)
        if (last) this.seatedCellIds.delete(last)
      }
    }
    this.seatedCount = Math.max(0, Math.min(this.seatedCount, this.groupSize - count))
    this.trimSeatedCells()
    this.revision += 1
    this.endedReason = null
    this.whatIf = null
    this.proposals = { ...this.proposals, reseat: null, clarification: null }
    this.syncPowerForProgress()
    this.clearNegotiationMemory()
    this.setState('ACTIVE', now)
    this.record('ACT', `有人要换座，重新确认缺口`, `本轮需要重新安排 ${this.needCount()} 席，不重复扣减已坐人数。`, 'neutral', now)
    this.recompute('seated', now)
    return { ok: true }
  }

  avoidSeat(cellId: string, now = this.now()): boolean {
    if (!this.board?.byId.has(cellId) || this.avoidedCellIds.has(cellId)) return false
    if (!['ACTIVE', 'COMPARING', 'NEGOTIATING', 'WAITING'].includes(this.state)) return false
    this.avoidedCellIds.add(cellId)
    this.nearCellId = cellId
    this.revision += 1
    this.whatIf = null
    this.record('PERCEIVE', '本次避开该座位', '仅加入本次任务避开集合，不影响四态、平台锁与工单，也不写入长期记忆。', 'warn', now)
    if (this.state === 'COMPARING') {
      this.setState('ACTIVE', now)
    }
    if (!['SUSPENDED', 'LAYOUT_UNSUPPORTED', 'ENDED', 'SEATED'].includes(this.state)) this.recompute('avoid', now)
    return true
  }

  unavoidSeat(cellId: string, now = this.now()): boolean {
    if (!this.avoidedCellIds.has(cellId)) return false
    this.avoidedCellIds.delete(cellId)
    if (this.nearCellId === cellId) this.nearCellId = null
    this.revision += 1
    this.whatIf = null
    this.record('PERCEIVE', '撤销本次避开', '仅移除本地避开标记，不撤销工单，也不解除平台限制。', 'neutral', now)
    if (this.board && ['ACTIVE', 'COMPARING', 'NEGOTIATING', 'WAITING'].includes(this.state)) this.recompute('unavoid', now)
    return true
  }

  adoptPlan(role: 'PRIMARY' | 'BACKUP' | 'A' | 'B', expectedRevision?: number, now = this.now()): GuideActionResult {
    if (expectedRevision !== undefined && expectedRevision !== this.revision) {
      this.lastActionError = '方案已更新，请确认最新方案后再选择，旧卡片不会自动采用'
      this.record('CHECK', '拒绝采用过期方案', '页面数据已变化，旧卡片对应修订号已过期。', 'warn', now)
      return { ok: false, reason: 'STALE_PLAN', message: this.lastActionError }
    }
    if (this.state === 'SUSPENDED' || this.state === 'LAYOUT_UNSUPPORTED' || this.state === 'ENDED') {
      const message = this.state === 'SUSPENDED'
        ? '当前数据已撤回，请等待新的有效快照后再采用方案'
        : '当前状态无法采用方案'
      this.lastActionError = message
      return { ok: false, reason: 'NOT_READY', message }
    }
    if (!this.board) {
      this.lastActionError = '当前没有有效座位数据'
      return { ok: false, reason: 'NO_PLAN', message: this.lastActionError }
    }
    if (!this.isSnapshotFresh(now)) {
      this.suspendForFreshness(this.latestCaptureMs === null || !Number.isFinite(this.latestCaptureMs) ? 'NO_OBSERVATION' : 'STALE', now)
      this.lastActionError = '当前观测已超过 90 秒有效期或缺少有效采集时间，已撤回方案，请等待新的有效快照'
      return { ok: false, reason: 'STALE_DATA', message: this.lastActionError }
    }
    if (this.questionState?.kind === 'ask_power') {
      return { ok: false, reason: 'POWER_CONSENT_REQUIRED', message: '请先确认是否按图上插座位置找座' }
    }
    if ((role === 'A' || role === 'B') && this.state !== 'COMPARING') {
      return { ok: false, reason: 'NO_PLAN', message: '当前不在方案比较阶段' }
    }
    const chosenRecord = role === 'A' ? this.planA : role === 'B' ? this.planB : role === 'PRIMARY' ? this.primaryPlan : this.backupPlan
    if (!chosenRecord) return { ok: false, reason: 'NO_PLAN', message: '没有可采用的方案' }
    const rebound = this.rebindPlan(chosenRecord)
    if (!rebound || !this.planStillValid(rebound)) {
      this.lastActionError = '该方案已不满足当前座位状态，已重新评估'
      this.record('CHECK', '拒绝采用失效方案', '方案中的座位已不可用或被避开。', 'warn', now)
      this.clearComparison()
      if (this.board) this.recompute('accept_failed', now)
      return { ok: false, reason: 'INVALID_PLAN', message: this.lastActionError }
    }
    if (role === 'A' || role === 'B') {
      const chosenRegion = this.board ? dominantRegionOf(this.board, this.board.byId.get(rebound.cellIds[0]!)!) : this.prefs.region
      const isMultiCompare = this.needCount() > 1 || rebound.cellIds.length > 1
      if (isMultiCompare) {
        const chosenInsideRegion = this.prefs.region === 'ANY' || !this.board
          ? true
          : rebound.cellIds.every((id) => {
              const cell = this.board!.byId.get(id)
              return Boolean(cell && regionMatches(this.prefs.region, cell, this.board!))
            })
        if (!chosenInsideRegion && this.prefs.region !== 'ANY' && this.prefs.regionLevel === 'soft') {
          this.prefs.allowCrossRegion = true
        }
        if (rebound.segmentCount > 1) this.prefs.allowSplit = true
      } else {
        this.prefs.region = role === 'A' ? this.prefs.region : chosenRegion
        this.prefs.regionLevel = 'soft'
        this.prefs.neighborBothEmpty = role === 'B'
        this.prefs.neighborLevel = 'soft'
      }
      this.clearNegotiationMemory()
      this.clearComparison()
      this.clearWhatIf()
      this.revision += 1
      const fresh: PlanRecord = { ...rebound, revision: this.revision, createdAt: now }
      this.adoptedPlan = fresh
      this.primaryPlan = fresh
      let other: SolvedPlan | null = null
      if (!isMultiCompare) {
        const result = solveGuide({
          board: this.board!,
          selectable: this.selectableSet(),
          pendingCount: this.counts().pending,
          need: this.needCount(),
          preferences: this.prefs,
          anchors: fresh.cellIds,
          nearCellId: this.nearCellId,
        })
        other = result.primary && result.primary.signature !== fresh.signature
          ? result.primary
          : result.backup && result.backup.signature !== fresh.signature
            ? result.backup
            : null
      }
      this.backupPlan = other ? this.safeRecord(other, now) : null
      this.setState('ACTIVE', now)
      this.questionState = null
      this.explanation = {
        title: isMultiCompare
          ? `已采用${friendlyRegion(chosenRegion)}的 ${fresh.cellIds.length} 席方案`
          : `已选择${role === 'A' ? `留在${friendlyRegion(this.prefs.region)}` : '另一项取舍'}`,
        summary: isMultiCompare
          ? `已采用${fresh.regionText}的 ${fresh.segmentCount > 1 ? segmentsLabel(fresh) : `同排连续 ${fresh.cellIds.length} 席`}方案。确认不会预留座位，状态或限制变化时会重新复核。`
          : `已采用${friendlyRegion(chosenRegion)}方案，${this.backupPlan ? `并保留同区域备选 ${friendlyRegion(chosenRegion)} 位置。` : '当前没有额外备选。'}`,
        reasons: [
          `本次需要 ${this.needCount()} 席，已确认采用 ${fresh.cellIds.length} 席`,
          ...(fresh.powerRequired > 0 ? [fresh.powerNote] : []),
          '确认仅表示采用当前方案，不预留座位；状态变化时会先复核并撤回失效方案',
        ],
      }
      this.record('ACT', '采用取舍方案', this.explanation.summary, 'good', now)
      this.recordDecision('DECISION', '已采用', '采用取舍卡片方案', this.explanation.summary, 'adopted', now)
      this.captureVisiblePlans()
      return { ok: true }
    }
    this.revision += 1
    const fresh: PlanRecord = { ...rebound, revision: this.revision, createdAt: now }
    this.adoptedPlan = fresh
    this.primaryPlan = fresh
    if (role === 'PRIMARY' && this.backupPlan && this.backupPlan.signature === fresh.signature) this.backupPlan = null
    if (role === 'BACKUP') this.backupPlan = null
    this.questionState = null
    this.clearWhatIf()
    this.setState('ACTIVE', now)
    this.explanation = {
      title: '已采用方案',
      summary: `已采用位于${fresh.regionText}的 ${fresh.cellIds.length} 席方案${fresh.segmentCount > 1 ? `（${segmentsLabel(fresh)}）` : ''}。确认不会预留座位，状态或限制变化时会重新复核。`,
      reasons: [
        `本次需要 ${this.needCount()} 席，当前已采用 ${fresh.cellIds.length} 席`,
        fresh.segmentCount > 1 ? '你已确认分排方案；如条件允许，后续仍优先同排连续段' : '方案满足区域与邻座条件',
        ...(fresh.powerRequired > 0 ? [fresh.powerNote] : []),
      ],
    }
    this.record('ACT', '采用方案', this.explanation.summary, 'good', now)
    this.recordDecision('DECISION', '已采用', role === 'BACKUP' ? '采用备选方案' : '采用首选方案', this.explanation.summary, 'adopted', now)
    this.captureVisiblePlans()
    return { ok: true }
  }

  answerQuestion(optionId: GuideQuestionOptionId, expectedRevision?: number, now = this.now()): GuideActionResult {
    if (expectedRevision !== undefined && expectedRevision !== this.revision) {
      this.lastActionError = '方案已更新，请确认最新内容后再选择'
      this.record('CHECK', '拒绝过期的选择', '问题对应修订号已变化。', 'warn', now)
      return { ok: false, reason: 'STALE_PLAN', message: this.lastActionError }
    }
    const question = this.questionState
    if (!question) return { ok: false, reason: 'NO_QUESTION', message: '当前没有需要回答的问题' }
    if (!question.options.some((item) => item.id === optionId)) {
      return { ok: false, reason: 'INVALID_OPTION', message: '当前问题不支持该选项' }
    }
    if (optionId === 'choose_a') return this.adoptPlan('A', expectedRevision, now)
    if (optionId === 'choose_b') {
      if (question.kind === 'compare' && question.compareKind === 'region_vs_connect' && this.planB) {
        this.previewComparisonPlan(this.planB, '先看另一侧连座', { preferences: { allowCrossRegion: true, allowSplit: true } }, '同意本次跨区并采用', now)
        this.recordDecision('DECISION', '待确认', '先看另一侧连座', '仅预览，尚未采用；同意本次跨区后才生效', 'waiting', now)
        return { ok: true }
      }
      if (question.kind === 'compare' && question.compareKind === 'power_vs_region' && this.planB && !this.prefs.allowCrossRegion) {
        this.prefs.allowCrossRegion = true
      }
      return this.adoptPlan('B', expectedRevision, now)
    }
    if (optionId === 'wait') {
      if (question.kind === 'compare') this.compareWaitSignature = this.compareFingerprint()
      if (question.kind === 'adopt_split') this.adoptSplitWaitSignature = this.adoptSplitFingerprint()
      if (question.kind === 'ask_split') this.splitDeclined = true
      if (question.kind === 'ask_cross_region') this.crossRegionDeclined = true
      if (question.kind === 'ask_non_adjacent') this.nonAdjacentDeclined = true
      if (question.kind === 'ask_power') {
        this.questionState = null
        this.pendingPowerPatch = null
        this.pendingPowerText = null
        this.setState('WAITING', now)
        this.explanation = {
          title: '尚未按插座位置安排',
          summary: '没有实时插孔与通电数据时，不会声称一定能充上电；请重新选择普通条件或等待。',
          reasons: ['插座参考位置只表示空间关系，到场确认后才能使用'],
        }
        this.record('ACT', '暂不按插座位置继续', '未设置本轮充电条件。', 'neutral', now)
        return { ok: true }
      }
      this.questionState = null
      this.clearComparison()
      this.primaryPlan = null
      this.backupPlan = null
      if (this.planA || this.planB) {
        // 保留比较阶段仍有效的首选侧？按规则等待时只展示等待，不采用任何方案
        this.clearComparison()
      }
      this.setState('WAITING', now)
      this.explanation = {
        title: '已选择等一等',
        summary: '我会继续监测；出现可行变化时再评估，不会在无关变化时重复追问。',
        reasons: [],
      }
      this.record('ACT', '学生选择等待', '保持等待，不采用未确认方案。', 'neutral', now)
      return { ok: true }
    }
    if (optionId === 'allow_power_position') {
      const pending = this.pendingPowerText
      this.questionState = null
      this.pendingPowerPatch = null
      this.pendingPowerText = null
      this.revision += 1
      let result: GuideActionResult = { ok: true }
      if (pending) {
        result = this.applyPreferenceSuggestion({
          ...(pending.groupSize !== undefined ? { groupSize: pending.groupSize } : {}),
          ...(pending.seatedCount !== undefined ? { seatedCount: pending.seatedCount } : {}),
          ...(pending.gap !== undefined ? { gap: pending.gap } : {}),
          ...(pending.reseatCount !== undefined ? { reseatCount: pending.reseatCount } : {}),
          patch: { ...pending.patch },
          ...(pending.power ? { power: pending.power } : {}),
          clarification: null,
        }, now)
      } else if (this.board) {
        this.setState('ACTIVE', now)
        this.recompute('config', now)
      }
      if (result.ok) {
        this.sessionPowerPositionConsent = true
        this.record('ACT', '同意先按图上位置找', '按靠近插座参考位置的条件继续；到场确认插孔是否可用。', 'neutral', now)
        this.recordDecision('DECISION', '已同意', '先按图上靠近插座的位置找', this.powerNoteText(), 'adopted', now)
      }
      return result
    }
    if (optionId === 'adopt_cross_region') {
      if (this.whatIf?.active) return this.applyWhatIf(true, now)
      return this.adoptPlan('B', expectedRevision, now)
    }
    if (optionId === 'back_to_compare') {
      this.clearWhatIf()
      return { ok: true }
    }
    if (optionId === 'apply_preview') return this.applyWhatIf(false, now)
    if (optionId === 'adopt_preview') return this.applyWhatIf(true, now)
    if (optionId === 'discard_preview') {
      this.clearWhatIf()
      return { ok: true }
    }
    if (optionId === 'allow_cross_region') {
      this.questionState = null
      this.clearNegotiationMemory()
      this.prefs.allowCrossRegion = true
      this.revision += 1
      this.record('ACT', '同意跨区域寻找', '正在其他区域按图上相对距离选择附近合规座位。', 'neutral', now)
      if (this.board) {
        this.setState('ACTIVE', now)
        this.recompute('config', now)
      }
      return { ok: true }
    }
    if (optionId === 'refuse_cross_region') {
      this.questionState = null
      this.crossRegionDeclined = true
      this.primaryPlan = null
      this.backupPlan = null
      this.setState('WAITING', now)
      this.explanation = {
        title: `继续留在${regionLabel(this.prefs.region)}等待`,
        summary: '已尊重不跨区选择；当前区域出现可用座位前保持等待，不会改变人数或区域。',
        reasons: [],
      }
      this.record('ACT', '拒绝跨区', '保持原区域等待，不重复询问。', 'neutral', now)
      return { ok: true }
    }
    if (optionId === 'allow_split') {
      this.questionState = null
      this.clearNegotiationMemory()
      this.prefs.allowSplit = true
      this.revision += 1
      this.record('ACT', '允许分排', '按分排条件重新评估，采用前仍需确认。', 'neutral', now)
      if (this.board) this.recompute('config', now)
      return { ok: true }
    }
    if (optionId === 'adopt_split') {
      return this.adoptPlan('PRIMARY', expectedRevision, now)
    }
    if (optionId === 'allow_non_adjacent') {
      this.questionState = null
      this.clearNegotiationMemory()
      this.prefs.allowNonAdjacent = true
      this.revision += 1
      this.record('ACT', '同意仅按区域安排', '普通地图不保证相邻，只按区域与相对位置找足缺口。', 'neutral', now)
      if (this.board) this.recompute('config', now)
      return { ok: true }
    }
    return { ok: false, reason: 'INVALID_OPTION' }
  }

  acceptPlan(role: 'PRIMARY' | 'BACKUP' | 'A' | 'B' = 'PRIMARY', expectedRevision?: number, now = this.now()): GuideActionResult {
    return this.adoptPlan(role, expectedRevision, now)
  }

  cellIdForSeatKey(seatKey: string): string | null {
    return this.board?.bySeatKey.get(seatKey)?.id ?? null
  }

  // 按整排物理座位计数，过道不占号。没有校准模板时只给区域和地图定位。
  seatOrderInRow(seatKey: string): number | null {
    const board = this.board
    const seat = board?.bySeatKey.get(seatKey)
    if (!board?.trustedAdjacency || !seat) return null
    return 1 + board.cells.filter(cell => cell.row === seat.row && cell.col < seat.col).length
  }

  zoneTextForSeatKey(seatKey: string): string | null {
    if (!this.board) return null
    const cell = this.board.bySeatKey.get(seatKey)
    return cell ? cellZoneText(this.board, cell) : null
  }

  isKnownCell(cellId: string): boolean {
    return Boolean(this.board?.byId.has(cellId))
  }

  private questionOptions(): GuideQuestionOption[] | null {
    return this.questionState ? this.questionState.options : null
  }

  private planWindow(): { primary: GuidePlanView | null; backup: GuidePlanView | null; comparison: GuideComparisonView | null } {
    if (this.questionState?.kind === 'ask_power') return { primary: null, backup: null, comparison: null }
    if (this.state === 'COMPARING' && this.planA && this.planB) {
      const compareKind = (this.questionState as { compareKind?: GuideComparisonView['kind'] } | null)?.compareKind ?? 'region_vs_neighbor'
      const comparison: GuideComparisonView = {
        kind: compareKind,
        question: this.explanation.summary,
        options: this.questionOptions() ?? [],
        plans: [
          planToView(this.planA, 'A', 'comparison')!,
          planToView(this.planB, 'B', 'comparison')!,
        ],
        revision: this.revision,
      }
      return { primary: null, backup: null, comparison }
    }
    if (this.state === 'ACTIVE' || this.state === 'NEGOTIATING') {
      const primary = this.adoptedPlan
        ? planToView(this.adoptedPlan, 'ADOPTED', 'accepted')
        : planToView(this.primaryPlan, this.state === 'NEGOTIATING' && this.primaryPlan?.segmentCount !== undefined && this.questionState?.kind === 'adopt_split' ? 'PENDING' : 'PRIMARY', this.questionState?.kind === 'adopt_split' ? 'pending' : 'recommended')
      const backup = planToView(this.backupPlan, 'BACKUP', 'backup')
      return { primary, backup, comparison: null }
    }
    return { primary: null, backup: null, comparison: null }
  }

  correctPowerPoint(kind: PowerCorrectionKind, opts: { side?: PowerSide; pointId?: string; cellId?: string } = {}, now = this.now()): boolean {
    if (opts.pointId) {
      const point = this.currentPowerMap().points.find((item) => item.id === opts.pointId)
      if (point) {
        this.lastPowerPointId = point.id
        this.lastPowerSide = point.side
      }
    }
    const side = opts.side ?? (opts.pointId ? undefined : undefined)
    return this.applyPointCorrection(kind, { side, cellId: opts.cellId }, now)
  }

  // 只接受学生明确选中的定位座。换座、普通点选和现场纠正均不会自动改绑。
  confirmRepairReference(cellId: string, proposalId: number, now = this.now()): GuideActionResult {
    const proposal = this.proposals.repair
    const cell = this.board?.byId.get(cellId)
    if (!proposal || proposal.proposalId !== proposalId || proposal.submitted ||
        (proposal.type !== 'FACILITY' && !proposal.requiresReference)) {
      return { ok: false, reason: 'INVALID_PROPOSAL', message: '草稿已变化，请核对当前报修对象。' }
    }
    if (!this.board || !cell || this.selectedCellId !== cellId || !isSelectable(cell) ||
        !this.isSnapshotFresh(now) || ['IDLE', 'ENDED', 'SUSPENDED', 'LAYOUT_UNSUPPORTED'].includes(this.state)) {
      return { ok: false, reason: 'INVALID_REFERENCE', message: '请根据最新座位图点选可反馈的原座或设施附近座位。' }
    }
    const referenceLabel = `${cellZoneText(this.board, cell)} · 第${cell.row}排第${cell.col}列`
    this.proposals = {
      ...this.proposals,
      repair: {
        ...proposal,
        proposalId: ++this.repairSequence,
        referenceCellId: cellId,
        referenceSeatKey: cell.seatKey,
        referenceLabel,
        requiresReference: false,
        note: proposal.type === 'FACILITY' ? '定位座由你核对，设施故障描述保持不变。' : '已确认原座，提交前请核对草稿。',
      },
    }
    this.recordDecision('ACTION', '待确认', '已核对报修定位', referenceLabel, 'waiting', now)
    return { ok: true }
  }

  proposePowerRepair(pointId: string, faultWord = '松动', now = this.now()): GuideActionResult {
    const point = this.currentPowerMap().points.find((item) => item.id === pointId)
    if (!point) return { ok: false, reason: 'UNKNOWN_POINT', message: '当前教室没有该插座参考点' }
    this.lastPowerPointId = point.id
    this.lastPowerSide = point.side
    const fakeParsed: ParsedPreferenceText = { patch: {}, matched: true, rest: '', powerFault: true, faultSide: point.side, repairRequest: true }
    const proposal = this.buildRepairProposal(fakeParsed, `插座${faultWord}`)
    if (!proposal) return { ok: false, reason: 'CLARIFICATION', message: '请说明插座故障。' }
    this.proposals = { ...this.proposals, repair: proposal }
    this.recordDecision('ACTION', '待确认', '整理插座设施报修草稿', proposal.description, 'waiting', now)
    return { ok: true }
  }

  previewPatchWhatIf(patch: GuideActionPatch, label = '试试这个条件', now = this.now()): GuideActionResult {
    if (!this.board) return { ok: false, reason: 'NO_DATA', message: '当前没有有效座位数据' }
    if (!this.isSnapshotFresh(now)) return { ok: false, reason: 'STALE_DATA', message: '当前观测已过期，无法试算' }
    const prefsPatch = patch.preferences ?? {}
    const nextPrefs: Partial<GuidePreferences> = {}
    if (prefsPatch.region !== undefined) nextPrefs.region = prefsPatch.region
    if (prefsPatch.regionLevel !== undefined) nextPrefs.regionLevel = prefsPatch.regionLevel
    if (prefsPatch.neighborBothEmpty !== undefined) nextPrefs.neighborBothEmpty = prefsPatch.neighborBothEmpty
    if (prefsPatch.neighborLevel !== undefined) nextPrefs.neighborLevel = prefsPatch.neighborLevel
    if (prefsPatch.goalPriority !== undefined) nextPrefs.goalPriority = prefsPatch.goalPriority
    if (prefsPatch.allowSplit !== undefined) {
      nextPrefs.allowSplit = prefsPatch.allowSplit
      nextPrefs.splitForbidden = prefsPatch.splitForbidden ?? false
    }
    if (prefsPatch.allowCrossRegion !== undefined) nextPrefs.allowCrossRegion = prefsPatch.allowCrossRegion
    if (prefsPatch.allowNonAdjacent !== undefined) nextPrefs.allowNonAdjacent = prefsPatch.allowNonAdjacent
    const nextPower: Partial<PowerDemandState> = {}
    if (prefsPatch.powerMode !== undefined) {
      nextPower.mode = prefsPatch.powerMode
      if (prefsPatch.powerMode === 'off') nextPower.requested = 0
      else if (this.power.requested <= 0) nextPower.requested = 1
    }
    if (prefsPatch.powerSide !== undefined) nextPower.side = prefsPatch.powerSide
    if (prefsPatch.powerCount !== undefined) nextPower.requested = prefsPatch.powerCount
    if (prefsPatch.powerAssignment !== undefined) nextPower.assignment = prefsPatch.powerAssignment
    if (patch.power?.mode !== undefined) {
      nextPower.mode = patch.power.mode
      if (patch.power.mode === 'off') nextPower.requested = 0
      else if (this.power.requested <= 0) nextPower.requested = 1
    }
    if (patch.power?.side !== undefined) nextPower.side = patch.power.side
    if (patch.power?.count !== undefined) nextPower.requested = patch.power.count
    if (patch.power?.assignment !== undefined) nextPower.assignment = patch.power.assignment
    const nextGroup = patch.groupSize ?? this.groupSize
    const nextSeated = patch.seatedCount ?? (patch.gap !== undefined ? nextGroup - patch.gap : this.seatedCount)
    if (this.seatedCount > nextGroup || nextSeated < 0 || nextSeated > nextGroup) {
      return { ok: false, reason: 'CLARIFICATION', message: '试算条件与当前已坐人数矛盾，请先核对人数。' }
    }
    const tempView = this.simulateVariant({
      prefs: nextPrefs,
      power: nextPower,
      groupSize: nextGroup,
      seatedCount: nextSeated,
      now,
    })
    if (!tempView) return { ok: false, reason: 'NO_DATA', message: '当前无法试算' }
    const comparison = tempView.comparison
    const plans = comparison ? comparison.plans : [tempView.primary, tempView.backup].filter((item): item is GuidePlanView => Boolean(item))
    const changes: string[] = []
    if (prefsPatch.region !== undefined && prefsPatch.region !== this.prefs.region) changes.push(`区域 ${regionLabel(this.prefs.region)} → ${regionLabel(prefsPatch.region)}`)
    if (prefsPatch.regionLevel !== undefined && prefsPatch.regionLevel !== this.prefs.regionLevel) changes.push(`区域优先级 → ${prefsPatch.regionLevel === 'hard' ? '必须' : '尽量'}`)
    if (prefsPatch.allowSplit !== undefined && prefsPatch.allowSplit !== this.prefs.allowSplit) changes.push(`分排 → ${prefsPatch.allowSplit ? '允许' : '不允许'}`)
    if (prefsPatch.neighborBothEmpty !== undefined && prefsPatch.neighborBothEmpty !== this.prefs.neighborBothEmpty) changes.push(`邻座 → ${prefsPatch.neighborBothEmpty ? '旁边没人' : '不限'}`)
    if (prefsPatch.neighborLevel !== undefined && prefsPatch.neighborLevel !== this.prefs.neighborLevel) changes.push(`邻座优先级 → ${prefsPatch.neighborLevel === 'hard' ? '必须' : '尽量'}`)
    if (prefsPatch.goalPriority !== undefined && prefsPatch.goalPriority !== this.prefs.goalPriority) changes.push(`取舍 → ${prefsPatch.goalPriority === 'keep' ? '优先保留' : '优先同排连座'}`)
    if (nextPower.mode !== undefined && nextPower.mode !== this.power.mode) changes.push(`充电需求 → ${nextPower.mode === 'off' ? '不需要' : nextPower.mode === 'hard' ? '必须紧靠' : '优先靠近'}`)
    if (nextPower.side !== undefined && nextPower.side !== this.power.side) changes.push(`插座端 → ${nextPower.side === 'ANY' ? '任意端' : nextPower.side === 'LEFT' ? '左端' : '右端'}`)
    if (changes.length === 0) changes.push(label)
    this.previewRevision = this.revision
    this.whatIf = {
      active: true,
      label: `试算：${label}`,
      changes,
      baseline: this.adoptedPlan ? `当前已采用 ${this.adoptedPlan.cellIds.length} 席（${this.adoptedPlan.regionText}）` : '当前尚未采用方案',
      state: tempView.state,
      stateLabel: tempView.stateLabel,
      explanation: tempView.explanation.title,
      summary: tempView.explanation.summary,
      reasons: [...tempView.explanation.reasons],
      primary: tempView.primary,
      backup: tempView.backup,
      comparison,
      plans,
      conditionsPatch: patch,
      adoptable: Boolean(tempView.primary && !comparison && ['ACTIVE', 'NEGOTIATING'].includes(tempView.state)),
      adoptLabel: '采用试算方案',
      conflict: comparison ? tempView.explanation.title : null,
      baselineSignature: this.adoptedPlan?.signature ?? this.primaryPlan?.signature ?? null,
      createdAt: now,
    }
    this.recordDecision('TEMP', '试算过', `试算：${label}`, `${changes.join('；')} → ${tempView.explanation.title}`, 'temp', now)
    return { ok: true, message: '已生成只读试算预览，当前任务未改动' }
  }

  explainSeat(cellId: string, now = this.now()): GuideSeatExplainView | null {
    if (!this.board?.byId.has(cellId)) return null
    const board = this.board
    const cell = board.byId.get(cellId)!
    const checks: GuideSeatExplainView['checks'] = []
    const push = (code: string, title: string, detail: string, status: GuideSeatExplainView['checks'][number]['status']) => {
      checks.push({ order: checks.length + 1, code, title, detail, status })
    }
    const map = this.currentPowerMap()
    const relation = map.available ? map.relations.get(cellId) : undefined
    const relationText = !map.available
      ? '该教室暂无插座位置资料'
      : relation?.label ?? '不在插座参考位置'
    const finish = (conclusion: string, nextStep: string | null, suggestion: GuideSeatExplainSuggestion | null): GuideSeatExplainView => ({
      cellId,
      seatKey: cell.seatKey,
      label: `第${cell.row}排第${cell.col}列`,
      available: !checks.some((item) => item.status === 'block'),
      revision: this.revision,
      checks,
      conclusion,
      nextStep,
      suggestion,
      relation: relationText,
    })
    if (!this.isSnapshotFresh(now) || ['SUSPENDED', 'IDLE'].includes(this.state)) {
      push('FRESHNESS', '数据时效', this.latestCaptureMs === null ? '当前缺少有效观测时间，无法确认此座状态。' : now - this.latestCaptureMs > 90_000 ? '当前观测已超过 90 秒有效期，已撤回方案，不能据此判断此座。' : '等待本页有效快照。', 'block')
      return finish(checks[0]!.detail, '等待新的有效座位快照后再查看。', null)
    }
    push('FRESHNESS', '数据时效', '当前快照在 90 秒有效期内。', 'pass')

    if (cell.displayState === 'OCCUPIED') {
      push('FOUR_STATE', '四态与限制', '这里当前有人（四态为有人）。无法仅凭推送判断是否为同伴，也不会猜测人员身份。', 'block')
      return finish('这里是空座以外状态：当前有人，不会进入候选。', '请选择绿色空座，或等待新的有效观测。', null)
    }
    if (cell.displayState === 'RESERVED_BY_ITEM') {
      push('FOUR_STATE', '四态与限制', '这里当前有物品占座，不进入候选。', 'block')
      return finish('这里被物品占用，不会进入候选。', '请选择绿色空座；若现场与图上不符可走原座反馈。', null)
    }
    if (cell.displayState === 'UNCONFIRMED') {
      push('FOUR_STATE', '四态与限制', '这里的状态暂未确认，待新观测后再判断。', 'block')
      return finish('这里状态未确认，暂不能推荐。', '等待新的有效观测。', null)
    }
    if (cell.displayState === 'FREE' && cell.restricted === true) {
      push('FOUR_STATE', '四态与限制', '平台已暂停推荐此座（受限）。助手不会修改平台限制。', 'block')
      return finish('这里已被平台暂停推荐，不会进入候选。', '请选择未受限空座。', null)
    }
    if (cell.displayState === 'FREE' && cell.restricted === undefined) {
      push('FOUR_STATE', '四态与限制', '限制信息还没确认，按未知处理，不假设可用。', 'block')
      return finish('限制信息还没确认，暂不能推荐。', '等待限制信息确认后再查看。', null)
    }
    push('FOUR_STATE', '四态与限制', '空座且未受限，可作为候选。', 'pass')

    if (this.avoidedCellIds.has(cellId)) {
      push('AVOIDED', '本次避开', '你已在本轮主动避开这个座位；只影响当前任务，可撤销。', 'block')
      return finish('这里是空座，但已加入你本轮的个人避开集合。', '可在已选座位条点击“撤销避开”重新纳入。', null)
    }
    if (this.seatedCellIds.has(cellId) || (this.seatedCount > 0 && this.adoptedPlan?.cellIds.includes(cellId) && this.isMarkedSeatedCell(cellId))) {
      push('SEATED_REF', '已坐/保留', '这里已标记为已坐好的同伴位置，不再参与补位分配。', 'block')
      return finish('这里已标记为已坐好/保留位置，不会再次分配。', '如需调整请取消已坐标记或重新安排到场人数。', null)
    }
    push('PERSONAL', '个人避开与已坐保留', '未加入个人避开，也不是已坐标记位置。', 'pass')

    const hardRegion = this.prefs.regionLevel === 'hard' && this.prefs.region !== 'ANY'
    if (hardRegion && !regionMatches(this.prefs.region, cell, board)) {
      push('HARD_REGION', '硬性区域条件', `你要求只能坐${regionLabel(this.prefs.region)}，这里位于${cellZoneText(board, cell)}。硬条件不会自动放宽。`, 'block')
      const suggestion = this.findExplainSuggestion(cellId, { preferences: { regionLevel: 'soft' } }, '把区域改为“尽量”后看看')
      return finish(`这里是空座，但在${cellZoneText(board, cell)}，不在你限定的${regionLabel(this.prefs.region)}。`, suggestion ? '可点“试试这个条件”预览；不会直接放宽硬条件。' : '请选择偏好区域内的空座或调整条件。', suggestion)
    }
    if (hardRegion) push('HARD_REGION', '硬性区域条件', `位于${regionLabel(this.prefs.region)}内，满足硬性区域要求。`, 'pass')

    const neighborActive = this.prefs.neighborBothEmpty && board.trustedAdjacency
    const info = neighborInfo(board, cellId)
    if (this.prefs.neighborBothEmpty && !board.trustedAdjacency && this.prefs.neighborLevel === 'hard' && !this.prefs.allowNonAdjacent) {
      push('HARD_NEIGHBOR', '硬性邻座条件', '当前地图缺少可信邻接模板，无法确认两侧邻座；硬性要求不会假装满足。', 'block')
      const suggestion = this.findExplainSuggestion(cellId, { preferences: { neighborBothEmpty: false } }, '取消“旁边没人”后看看')
      return finish('当前地图无法确认邻座是否空闲，硬性邻座条件未能满足。', suggestion ? '可点“试试这个条件”预览。' : '可调整邻座条件或等待可信模板。', suggestion)
    }
    if (this.prefs.neighborBothEmpty && this.prefs.neighborLevel === 'hard' && !info.bothEmpty) {
      push('HARD_NEIGHBOR', '硬性邻座条件', `你要求旁边必须没人；这里${info.summary}。`, 'block')
      const suggestion = this.findExplainSuggestion(cellId, { preferences: { neighborLevel: 'soft' } }, '把邻座改为“尽量”后看看')
      return finish(`这里是空座，但${info.summary}，不满足“必须旁边没人”。`, suggestion ? '可点“试试这个条件”预览；不会自动放宽硬条件。' : '请选择两侧邻座都空闲的座位。', suggestion)
    }
    if (neighborActive) {
      push('NEIGHBOR', '邻座证据', info.bothEmpty ? '左右两侧邻座均确认空闲。' : `邻座情况：${info.summary}。`, info.bothEmpty ? 'pass' : 'warn')
    } else if (board.trustedAdjacency) {
      push('NEIGHBOR', '邻座证据', info.summary, 'pass')
    } else {
      push('NEIGHBOR', '邻座证据', '普通坐标地图不能确认邻座关系。', 'warn')
    }

    const need = this.needCount()
    if (need > 1 && board.trustedAdjacency) {
      const run = this.contiguousRunOf(cellId)
      if (run < need && !this.prefs.allowSplit) {
        push('HARD_CONNECT', '人数与连座硬条件', `你们还需要 ${need} 个位置，这里是空座，但这一排最多只能连续坐 ${run} 人，且当前不允许分排。`, 'block')
        const suggestion = this.findExplainSuggestion(cellId, { preferences: { allowSplit: true } }, '允许分排后看看')
        return finish(`这里是空座，但这排最多只能连坐 ${run} 人。你们还需要 ${need} 个位置，要看看分排方案吗？`, suggestion ? '可点“试试这个条件”预览分排方案。' : '可在任务卡允许分排后再查看。', suggestion)
      }
      if (run < need) {
        push('CONNECT', '人数与连座', `同一排最多连续 ${run} 人，少于需要的 ${need} 人；分排允许时仍可能入选。`, 'warn')
      } else {
        push('CONNECT', '人数与连座', `同一排连续空座足够 ${need} 人。`, 'pass')
      }
    }

    if (this.power.mode !== 'off' && this.activePowerCount() > 0) {
      const powerCount = this.activePowerCount()
      if (!map.available) {
        push('POWER', '插座参考位置', '该教室暂无插座位置资料，不推断任何座位靠电源。', this.power.mode === 'hard' ? 'block' : 'warn')
        if (this.power.mode === 'hard') {
          return finish('没有插座位置资料，无法满足“必须紧靠参考位置”。', '可重新选择普通条件。', null)
        }
      } else if (this.power.mode === 'hard' && this.currentPlanRecords().some((plan) =>
        plan.cellIds.includes(cellId) && !plan.powerTightCellIds.includes(cellId) && plan.powerMatched >= powerCount)) {
        push('POWER', '同伴席', '同一方案中的其他席位已满足紧靠人数，这一席可供同行同学使用。', 'pass')
      } else if (this.power.mode === 'hard' && (!relation || relation.relation !== 'tight')) {
        push('POWER_HARD', '硬性靠近电源条件', `你要求 ${powerCount} 人必须紧靠参考位置；这里是${relationText}，附近席不能冒充满足。`, 'block')
        const suggestion = this.findExplainSuggestion(cellId, { preferences: { powerMode: 'soft' } }, '把靠近插座改为“尽量”后看看')
        return finish(`这里不在参考位置正前方（${relationText}），不满足“必须紧靠”。`, suggestion ? '可点“试试这个条件”预览；不会自动放宽。' : '请选择参考位置正前方的空座。', suggestion)
      } else {
        push('POWER', '插座参考位置', `${relationText}。插座位置来自演示配置，仅表示图上关系，实际是否空闲、通电和线长需到场确认。`, relation?.relation === 'tight' ? 'pass' : 'warn')
      }
    }

    const visiblePlans = this.currentPlanRecords()
    const planIncludes = visiblePlans.some((plan) => plan.cellIds.includes(cellId))
    if (!planIncludes) {
      const softRegion = this.prefs.region !== 'ANY' && this.prefs.regionLevel === 'soft' && !regionMatches(this.prefs.region, cell, board)
      if (softRegion) {
        push('SOFT_REGION', '软偏好与排序', `当前更偏好${regionLabel(this.prefs.region)}，这里位于${cellZoneText(board, cell)}，同条件下排序靠后。`, 'warn')
        const suggestion = this.findExplainSuggestion(cellId, { preferences: { region: 'ANY' } }, '把区域改为“不限”后看看')
        return finish(`这里是可用空座，但不符合当前优先的${regionLabel(this.prefs.region)}区域，排在偏好区域候选之后。`, suggestion ? '可点“试试这个条件”预览。' : '可调整区域偏好后查看。', suggestion)
      }
      if (this.prefs.neighborBothEmpty && this.prefs.neighborLevel === 'soft' && !info.bothEmpty) {
        push('SOFT_NEIGHBOR', '软偏好与排序', `你希望旁边没人，但这里${info.summary}，排序靠后。`, 'warn')
        const suggestion = this.findExplainSuggestion(cellId, { preferences: { neighborBothEmpty: false } }, '取消“旁边没人”后看看')
        return finish('这里是可用空座，但邻座条件不如当前优先方案。', suggestion ? '可点“试试这个条件”预览。' : '可调整邻座偏好后查看。', suggestion)
      }
      if (this.power.mode === 'soft' && this.activePowerCount() > 0 && relation?.relation !== 'tight') {
        push('SOFT_POWER', '软偏好与排序', `当前优先靠近插座参考位置；这里是${relationText}，排序在紧靠参考位置的候选之后。`, 'warn')
        const patch: GuideActionPatch = relation?.pointSide
          ? { preferences: { powerSide: relation.pointSide } }
          : { preferences: { powerMode: 'off' } }
        const suggestion = this.findExplainSuggestion(cellId, patch, relation?.pointSide ? `改为优先靠近${relation.pointSide === 'LEFT' ? '左端' : '右端'}后看看` : '本轮不考虑充电后看看')
        return finish(`这里是可用空座，但${relationText}，未紧靠当前优先的插座参考位置。`, suggestion ? '可点“试试这个条件”预览。' : '可调整插座偏好后查看。', suggestion)
      }
      push('ORDER', '软偏好与排序', '当前可用性、硬条件和主要软偏好未阻挡此座；它在多人组合或同分排序中排在了当前候选之后。', 'warn')
      const suggestion = this.findExplainSuggestion(cellId, { preferences: { goalPriority: 'keep' } }, '改为优先保留原位置后看看')
        ?? this.findExplainSuggestion(cellId, { preferences: { allowSplit: true } }, '允许分排后看看')
      return finish('这里是空座，但没有进入当前优先方案：相同条件下，组合连座/区域/图上距离的排序更靠前。', suggestion ? '可点“试试这个条件”预览。' : '可直接单选此座（改变人数）或调整条件。', suggestion)
    }
    return finish('这个座位满足当前条件，已出现在当前候选方案中。', '可在地图上定位查看，采用前仍会复核时效与状态。', null)
  }

  private isMarkedSeatedCell(cellId: string): boolean {
    return this.seatedCellIds.has(cellId)
  }

  private contiguousRunOf(cellId: string): number {
    const board = this.board
    if (!board?.trustedAdjacency) return 1
    const selectable = this.selectableSet()
    if (!selectable.has(cellId)) return 1
    const cell = board.byId.get(cellId)!
    let count = 1
    let left = board.adjacency.get(cellId)?.left
    let guard = 0
    while (left && selectable.has(left) && guard < 200) {
      const next = board.byId.get(left)
      if (!next || next.row !== cell.row) break
      count += 1
      left = board.adjacency.get(left)?.left
      guard += 1
    }
    let right = board.adjacency.get(cellId)?.right
    guard = 0
    while (right && selectable.has(right) && guard < 200) {
      const next = board.byId.get(right)
      if (!next || next.row !== cell.row) break
      count += 1
      right = board.adjacency.get(right)?.right
      guard += 1
    }
    return count
  }

  private currentPlanRecords(): PlanRecord[] {
    const list: Array<PlanRecord | null> = [this.adoptedPlan, this.primaryPlan, this.backupPlan, this.planA, this.planB]
    return list.filter((item): item is PlanRecord => Boolean(item))
  }

  private findExplainSuggestion(cellId: string, patch: GuideActionPatch, label: string): GuideSeatExplainSuggestion | null {
    if (!this.board) return null
    const prefsPatch = patch.preferences ?? {}
    const nextPrefs: Partial<GuidePreferences> = {}
    if (prefsPatch.region !== undefined) nextPrefs.region = prefsPatch.region
    if (prefsPatch.regionLevel !== undefined) nextPrefs.regionLevel = prefsPatch.regionLevel
    if (prefsPatch.neighborBothEmpty !== undefined) nextPrefs.neighborBothEmpty = prefsPatch.neighborBothEmpty
    if (prefsPatch.neighborLevel !== undefined) nextPrefs.neighborLevel = prefsPatch.neighborLevel
    if (prefsPatch.goalPriority !== undefined) nextPrefs.goalPriority = prefsPatch.goalPriority
    if (prefsPatch.allowSplit !== undefined) {
      nextPrefs.allowSplit = prefsPatch.allowSplit
      nextPrefs.splitForbidden = prefsPatch.splitForbidden ?? false
    }
    if (prefsPatch.allowCrossRegion !== undefined) nextPrefs.allowCrossRegion = prefsPatch.allowCrossRegion
    if (prefsPatch.allowNonAdjacent !== undefined) nextPrefs.allowNonAdjacent = prefsPatch.allowNonAdjacent
    const nextPower: Partial<PowerDemandState> = {}
    if (prefsPatch.powerMode !== undefined) {
      nextPower.mode = prefsPatch.powerMode === 'off' ? 'off' : prefsPatch.powerMode
      if (prefsPatch.powerMode === 'off') nextPower.requested = 0
      else if (this.power.requested <= 0) nextPower.requested = 1
    }
    if (prefsPatch.powerSide !== undefined) nextPower.side = prefsPatch.powerSide
    if (patch.power?.mode !== undefined) {
      nextPower.mode = patch.power.mode
      if (patch.power.mode === 'off') nextPower.requested = 0
      else if (this.power.requested <= 0) nextPower.requested = 1
    }
    if (patch.power?.side !== undefined) nextPower.side = patch.power.side
    if (patch.power?.count !== undefined) nextPower.requested = patch.power.count
    if (patch.power?.assignment !== undefined) nextPower.assignment = patch.power.assignment
    const temp = this.simulateVariant({ prefs: nextPrefs, power: nextPower, now: this.now() })
    if (!temp) return null
    const plans: Array<GuidePlanView | null> = [
      temp.primary,
      temp.backup,
      temp.comparison?.plans[0] ?? null,
      temp.comparison?.plans[1] ?? null,
    ]
    const exact = plans.find((plan) => plan?.cellIds.includes(cellId))
    const hit = exact ?? plans.find((plan): plan is GuidePlanView => Boolean(plan && plan.cellCount > 0))
    if (!hit) return null
    const nextPatch: GuideActionPatch = {
      preferences: { ...prefsPatch },
      ...(patch.power ? { power: { ...patch.power } } : {}),
    }
    return {
      label: `试试这个条件：${label}`,
      description: exact
        ? `${label}后，该座进入候选：${hit.regionText} · ${hit.segmentCount > 1 ? `分 ${hit.segmentCount} 段` : '同排连续'} · ${hit.cellCount} 席`
        : `${label}后已有可行方案（${hit.regionText} · ${hit.cellCount} 席），但优先位置不一定是此座`,
      patch: nextPatch,
      previewPlanSummary: hit.signature,
    }
  }

  getView(): GuideView {
    const meta = STATE_META[this.state]
    const counts = this.counts()
    const { primary, backup, comparison } = this.planWindow()
    const need = this.needCount()
    const stateDetail = (() => {
      switch (this.state) {
        case 'IDLE': return '等待本页有效快照'
        case 'ACTIVE': return this.adoptedPlan ? '已采用方案，持续监测中' : `已按 ${this.groupSize} 人同行、还需 ${need} 席生成方案`
        case 'COMPARING': return '两种偏好无法同时满足，等待你取舍'
        case 'NEGOTIATING': return this.questionState?.kind === 'adopt_split'
          ? '分排方案等待确认'
          : this.questionState?.kind === 'ask_power'
            ? '缺少实时电源数据，等待确认是否按图上位置'
            : '需要你确认后继续'
        case 'WAITING': return this.crossRegionDeclined ? '尊重不跨区选择，持续监测中' : '持续监测，条件满足时自动评估'
        case 'SUSPENDED': return this.suspendedReason === 'STALE' ? '数据超龄，等待新快照' : this.suspendedReason === 'STREAM_LOST' ? '实时连接断开，等待重连' : '等待重新绑定'
        case 'LAYOUT_UNSUPPORTED': return this.mappingError ?? '当前座位数据无法规划'
        case 'SEATED': return '全员已坐好，引导已结束'
        case 'ENDED': return this.endedReason === 'ROOM_CLOSED' ? '教室当前不可用' : '本次引导已结束'
      }
    })()
    const memory = this.getMemory()
    const powerView = this.buildPowerView(this.adoptedPlan?.powerMatched ?? this.primaryPlan?.powerMatched ?? 0)
    if (this.state === 'COMPARING' && this.questionState?.kind === 'compare' && this.explanation.title) {
      powerView.conflictNote = this.explanation.title
    }
    const solverSnapshot = getSolverStats()
    return {
      state: this.state,
      stateLabel: meta.label,
      stateTone: meta.tone,
      stateDetail,
      layoutVersion: this.lastBoundVersion,
      revision: this.revision,
      latestCaptureTime: this.latestCaptureTime,
      capabilityText: this.board?.capabilityText ?? '等待有效座位数据',
      trustedAdjacency: this.board?.trustedAdjacency ?? false,
      objective: {
        roomId: this.roomId,
        date: this.date,
        slot: this.slot,
        groupSize: this.groupSize,
        seatedCount: this.seatedCount,
        needCount: need,
        region: this.prefs.region,
        regionLabel: regionLabel(this.prefs.region),
        regionLevel: this.prefs.regionLevel,
        neighborBothEmpty: this.prefs.neighborBothEmpty,
        neighborLevel: this.prefs.neighborLevel,
        goalPriority: this.prefs.goalPriority,
        allowSplit: this.prefs.allowSplit,
        allowCrossRegion: this.prefs.allowCrossRegion,
        allowNonAdjacent: this.prefs.allowNonAdjacent,
        powerMode: this.power.mode,
        powerCount: this.activePowerCount(),
        powerSide: this.power.side,
        powerAssignment: this.power.assignment,
      },
      power: powerView,
      whatIf: this.whatIf ? {
        ...this.whatIf,
        plans: [...this.whatIf.plans],
        reasons: [...this.whatIf.reasons],
        changes: [...this.whatIf.changes],
      } : null,
      proposals: {
        reseat: this.proposals.reseat ? { ...this.proposals.reseat, plan: this.proposals.reseat.plan ? { ...this.proposals.reseat.plan, cellIds: [...this.proposals.reseat.plan.cellIds], seatKeys: [...this.proposals.reseat.plan.seatKeys] } : null } : null,
        repair: this.proposals.repair ? { ...this.proposals.repair } : null,
        clarification: this.proposals.clarification,
      },
      decisionLog: [...this.decisionLog],
      pointCorrections: [...this.powerCorrections.entries()].map(([pointId, item]) => {
        const point = this.currentPowerMap().points.find((p) => p.id === pointId)
        return { pointId, kind: item.kind, label: `${point?.label ?? '参考点'} · ${powerCorrectionLabel(item.kind) ?? '现场纠正'}` }
      }),
      memoryProposal: this.memoryProposal ? { ...this.memoryProposal, changes: [...this.memoryProposal.changes], next: { ...this.memoryProposal.next } } : null,
      canUndoPreference: this.preferenceUndoStack.length > 0,
      undoPreferenceLabel: this.preferenceUndoStack.length > 0 ? '撤回最近一次偏好修改' : null,
      clarification: this.clarification ?? this.proposals.clarification ?? null,
      askPowerCount: this.askPowerCount,
      solverStats: { solves: solverSnapshot.solves, durationMs: solverSnapshot.durationMs, maxStates: solverSnapshot.maxStates },
      memory,
      counts,
      primary,
      backup,
      adopted: planToView(this.adoptedPlan, 'ADOPTED', 'accepted'),
      comparison,
      question: this.questionOptions(),
      explanation: {
        ...this.explanation,
        reasons: [...this.explanation.reasons],
      },
      trace: [...this.trace].reverse(),
      avoidedCellIds: [...this.avoidedCellIds],
      avoidedSeatKeys: [...this.avoidedCellIds].map((id) => this.board?.byId.get(id)?.seatKey).filter((key): key is string => Boolean(key)),
      seatedCellIds: [...this.seatedCellIds],
      seatedSeatKeys: [...this.seatedCellIds].map((id) => this.board?.byId.get(id)?.seatKey).filter((key): key is string => Boolean(key)),
      keptPeers: this.prefs.goalPriority === 'keep',
      mappingError: this.mappingError,
      endedReason: this.endedReason,
      suspendedReason: this.suspendedReason,
    }
  }

  getLastError(): string | null {
    return this.lastActionError
  }

  getComparisonRevision(): number | null {
    return this.lastComparisonRevision
  }

  getPlanByRole(role: 'PRIMARY' | 'BACKUP'): PlanRecord | null {
    return role === 'PRIMARY' ? this.primaryPlan : this.backupPlan
  }
}

export function dominantRegionOf(board: GuideBoard, cell: Pick<GuideSeat, 'row' | 'col'>): RegionPreference {
  return zoneOfCell(board.zones, cell) ?? 'ANY'
}

export function createSeatGuideAgent(options: GuideInitOptions = {}): SeatGuideAgent {
  return new SeatGuideAgent(options)
}
