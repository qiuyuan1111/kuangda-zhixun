import { displayStateLabel } from '@/modules/d/rules'
import {
  explainAccepted,
  explainEnded,
  explainInitial,
  explainLayoutReload,
  explainRelaxed,
  explainStrict,
  explainSuspended,
  explainUnsupported,
  explainWait,
} from './explain'
import {
  bindSnapshot,
  compareCellsRowMajor,
  eligibleSetOf,
  isEligibleCell,
  mappingErrorText,
  parseTimestamp,
  zoneOfCell,
} from './layouts'
import { DEFAULT_MEMORY, cloneMemory, defaultMemory, withFeedback } from './memory'
import {
  decidePlan,
  type DecisionCounts,
  type PlanDecision,
  type RankedPlanCandidate,
  type WaitReason,
} from './solver'
import { PLANNER_TEMPLATES } from './templates'
import {
  GROUP_SIZE,
  PLAN_KIND_LABELS,
  RELAXED_KINDS,
  STALE_AFTER_MS,
  isZoneId,
  zoneLabel,
  type BoundCell,
  type EndedReason,
  type LayoutTemplate,
  type PlanBoard,
  type PlanExplanation,
  type PlanKind,
  type PlanStatus,
  type PlanView,
  type PreferenceMemory,
  type RelaxedKind,
  type SnapshotInput,
  type SuspendReason,
  type TemplateCell,
  type TracePhase,
  type ZoneId,
} from './types'

export type AgentState =
  | 'IDLE'
  | 'ACTIVE'
  | 'NEGOTIATING'
  | 'WAITING'
  | 'SUSPENDED'
  | 'LAYOUT_UNSUPPORTED'
  | 'ENDED'

export type StateTone = 'good' | 'info' | 'warn' | 'danger' | 'muted'
export type TraceTone = 'neutral' | 'good' | 'info' | 'warn' | 'danger'

export const AGENT_STATES: ReadonlyArray<AgentState> = [
  'IDLE',
  'ACTIVE',
  'NEGOTIATING',
  'WAITING',
  'SUSPENDED',
  'LAYOUT_UNSUPPORTED',
  'ENDED',
]

export const ALLOWED_TRANSITIONS: Record<AgentState, ReadonlyArray<AgentState>> = {
  IDLE: ['ACTIVE', 'NEGOTIATING', 'WAITING', 'SUSPENDED', 'LAYOUT_UNSUPPORTED', 'ENDED'],
  ACTIVE: ['ACTIVE', 'NEGOTIATING', 'WAITING', 'SUSPENDED', 'LAYOUT_UNSUPPORTED', 'ENDED'],
  NEGOTIATING: ['NEGOTIATING', 'ACTIVE', 'WAITING', 'SUSPENDED', 'LAYOUT_UNSUPPORTED', 'ENDED'],
  WAITING: ['WAITING', 'ACTIVE', 'NEGOTIATING', 'SUSPENDED', 'LAYOUT_UNSUPPORTED', 'ENDED'],
  SUSPENDED: ['SUSPENDED', 'ACTIVE', 'NEGOTIATING', 'WAITING', 'LAYOUT_UNSUPPORTED', 'ENDED'],
  LAYOUT_UNSUPPORTED: [
    'LAYOUT_UNSUPPORTED',
    'ACTIVE',
    'NEGOTIATING',
    'WAITING',
    'SUSPENDED',
    'ENDED',
  ],
  ENDED: ['ENDED', 'IDLE'],
}

export const STATE_META: Record<AgentState, { label: string; tone: StateTone }> = {
  IDLE: { label: '等待数据', tone: 'muted' },
  ACTIVE: { label: '方案有效', tone: 'good' },
  NEGOTIATING: { label: '等待确认', tone: 'warn' },
  WAITING: { label: '等待时机', tone: 'info' },
  SUSPENDED: { label: '已撤回 · 待恢复', tone: 'warn' },
  LAYOUT_UNSUPPORTED: { label: '自动选座已停用', tone: 'danger' },
  ENDED: { label: '规划已结束', tone: 'muted' },
}

export const WAIT_REASON_LABELS: Record<WaitReason, string> = {
  ALL_REJECTED: '已被你拒绝或排除',
  RELAXATION_DISABLED: '未开启替代坐法',
  PENDING_CONFIRMATION: '有座位待确认',
  NO_ELIGIBLE: '没有可用空座',
  NO_COMBINATION: '没有匹配的组合',
}

export interface TraceEntry {
  id: number
  at: string
  atMs: number
  phase: TracePhase
  title: string
  detail: string
  tone: TraceTone
}

export interface LastTransition {
  from: AgentState
  to: AgentState
  reason: string
  at: number
}

export interface AlternativeView {
  signature: string
  kind: PlanKind
  kindLabel: string
  zoneText: string
  overlap: number
  distance: number
  bias: number
  selected: boolean
  rank: number
}

export interface AgentObjectiveView {
  roomId: string
  date: string
  slot: string
  groupSize: 3
  preferenceZone: ZoneId
  allowGap: boolean
  allowSplit: boolean
  remember: boolean
}

export interface AgentView {
  state: AgentState
  stateLabel: string
  stateTone: StateTone
  stateDetail: string
  layoutVersion: number | null
  revision: number
  plan: PlanView | null
  planMode: 'ACTIVE' | 'PENDING' | null
  pending: PlanView | null
  explanation: PlanExplanation
  alternatives: AlternativeView[]
  decision: {
    outcome: 'STRICT' | 'RELAX' | 'WAIT' | null
    counts: DecisionCounts
    waitReason?: WaitReason
  }
  objective: AgentObjectiveView
  memory: PreferenceMemory
  trace: TraceEntry[]
  lastTransition: LastTransition | null
  anchorCellIds: string[]
  avoidedCellIds: string[]
  avoidedSeatKeys: string[]
  keepPeers: boolean
  rejectedKinds: PlanKind[]
  suspendedReason: SuspendReason | null
  endedReason: EndedReason | null
  mappingError: string | null
  latestCaptureTime: string | null
  lastUpdatedAt: number
}

export interface AgentInitOptions {
  roomId?: string
  date?: string
  slot?: string
  templates?: ReadonlyArray<LayoutTemplate>
  memory?: PreferenceMemory
  now?: () => number
  onMemoryChange?: (memory: PreferenceMemory) => void
}

export interface SeatsChangedInput extends SnapshotInput {
  cause?: 'state' | 'invalid' | 'restriction' | 'manual'
}

export type AcceptResult =
  | { ok: true; plan: PlanView }
  | { ok: false; reason: 'NO_PENDING' | 'NO_ACTIVE' | 'INVALIDATED' | 'REVISION_MISMATCH' }

export type RejectMode = 'candidate' | 'strict_only'

export type RejectResult = { ok: true } | { ok: false; reason: 'NO_PENDING' }

export type SelectAlternativeResult =
  | { ok: true; plan: PlanView }
  | { ok: false; reason: 'NO_PENDING' | 'UNKNOWN_ALTERNATIVE' }

type RecomputeCause =
  | 'snapshot'
  | 'reconnect'
  | 'layout_reload'
  | 'seats_changed'
  | 'config'
  | 'reject'
  | 'accept_failed'
  | 'reset_memory'
  | 'avoid'
  | 'unavoid'

interface PlanFailure {
  zone: string
  reason: string
}

type PlanValidation = { ok: true } | { ok: false; detail: string }

const EMPTY_COUNTS: DecisionCounts = {
  eligible: 0,
  pending: 0,
  strict: 0,
  gap: 0,
  split: 0,
  relaxedAllowed: 0,
  relaxedBlocked: 0,
}

function iso(now: number): string {
  return new Date(now).toISOString()
}

function clonePlanView(plan: PlanView): PlanView {
  return {
    ...plan,
    cellIds: [...plan.cellIds],
    seatKeys: [...plan.seatKeys],
    retainedCellIds: [...plan.retainedCellIds],
    addedCellIds: [...plan.addedCellIds],
    removedAnchorCellIds: [...plan.removedAnchorCellIds],
  }
}

function stateFailurePhrase(bound: BoundCell): string {
  if (bound.displayState === 'OCCUPIED') return '变为“有人就座”'
  if (bound.displayState === 'RESERVED_BY_ITEM') return '变为“物品占座”'
  if (bound.displayState === 'UNCONFIRMED') return '变为“暂未确认”'
  if (bound.displayState === 'FREE' && bound.restricted === true) return '被暂停推荐'
  if (bound.displayState === 'FREE' && typeof bound.restricted !== 'boolean') return '限制待核'
  return '不再满足可用条件'
}

function degradeBoard(board: PlanBoard): PlanBoard {
  return {
    ...board,
    cells: board.cells.map(item => ({ ...item, displayState: 'UNCONFIRMED' })),
    byId: new Map(
      board.cells.map(item => [item.cell.id, { ...item, displayState: 'UNCONFIRMED' as const }]),
    ),
  }
}

function sortedCellIds(cellIds: ReadonlyArray<string>, board: PlanBoard): string[] {
  return [...cellIds].sort((a, b) => {
    const cellA = board.byId.get(a)?.cell
    const cellB = board.byId.get(b)?.cell
    if (cellA && cellB) return compareCellsRowMajor(cellA, cellB)
    return a.localeCompare(b)
  })
}

export class SeatPlanAgent {
  private state: AgentState = 'IDLE'
  private readonly templates: ReadonlyArray<LayoutTemplate>
  private readonly now: () => number
  private readonly onMemoryChange?: (memory: PreferenceMemory) => void
  private readonly roomId: string
  private readonly date: string
  private readonly slot: string

  private memory: PreferenceMemory
  private boundBoard: PlanBoard | null = null
  private lastBoundVersion: number | null = null
  private latestCaptureTime: string | null = null
  private latestCaptureMs: number | null = null

  private currentPlan: PlanView | null = null
  private pendingPlan: PlanView | null = null
  private anchorCellIds: string[] = []
  private rejectedKinds = new Set<PlanKind>()
  private rejectedSignatures = new Set<string>()
  private lastRejectedKind: RelaxedKind | null = null
  private avoidedCellIds = new Set<string>()
  private keepPeers = false
  private decision: PlanDecision | null = null
  private alternatives: AlternativeView[] = []
  private explanation: PlanExplanation = explainInitial()

  private revision = 0
  private trace: TraceEntry[] = []
  private traceSeq = 0
  private lastTransition: LastTransition | null = null
  private suspendedReason: SuspendReason | null = null
  private endedReason: EndedReason | null = null
  private mappingError: string | null = null
  private lastUpdatedAt: number

  constructor(options: AgentInitOptions = {}) {
    this.templates = options.templates ?? PLANNER_TEMPLATES
    this.now = options.now ?? (() => Date.now())
    this.onMemoryChange = options.onMemoryChange
    this.roomId = options.roomId ?? 'B2-B204'
    this.date = options.date ?? ''
    this.slot = options.slot ?? ''
    this.memory = cloneMemory(options.memory ?? DEFAULT_MEMORY)
    this.lastUpdatedAt = this.now()
  }

  getMemory(): PreferenceMemory {
    return cloneMemory(this.memory)
  }

  getState(): AgentState {
    return this.state
  }

  getRevision(): number {
    return this.revision
  }

  getObjective(): AgentObjectiveView {
    return {
      roomId: this.roomId,
      date: this.date,
      slot: this.slot,
      groupSize: GROUP_SIZE,
      preferenceZone: this.memory.preferredZone,
      allowGap: this.memory.allowGap,
      allowSplit: this.memory.allowSplit,
      remember: this.memory.remember,
    }
  }

  private emitMemory(): void {
    this.onMemoryChange?.(cloneMemory(this.memory))
  }

  private record(
    phase: TracePhase,
    title: string,
    detail: string,
    tone: TraceTone = 'neutral',
    now = this.now(),
  ): void {
    this.traceSeq += 1
    this.trace.push({ id: this.traceSeq, at: iso(now), atMs: now, phase, title, detail, tone })
    if (this.trace.length > 80) this.trace.splice(0, this.trace.length - 80)
    this.lastUpdatedAt = now
  }

  private setState(next: AgentState, reason: string, now: number): void {
    if (!ALLOWED_TRANSITIONS[this.state].includes(next)) {
      throw new Error(`非法的 Agent 状态迁移：${this.state} → ${next}（${reason}）`)
    }
    if (this.state !== next) {
      this.lastTransition = { from: this.state, to: next, reason, at: now }
    }
    this.state = next
    this.lastUpdatedAt = now
  }

  private isExpired(captureMs: number | null, now: number): boolean {
    return captureMs !== null && now - captureMs > STALE_AFTER_MS
  }

  private failureZone(board: PlanBoard, cell: TemplateCell): string {
    const zone = zoneOfCell(board.zones, cell)
    return zone ? zoneLabel(zone) : '当前区域'
  }

  private validatePlan(plan: PlanView): PlanValidation {
    const board = this.boundBoard
    if (!board) return { ok: false, detail: '当前页面尚未绑定有效布局' }
    if (plan.layoutVersion !== board.template.layoutVersion) {
      return {
        ok: false,
        detail: `方案属于布局 v${plan.layoutVersion}，当前页面为 v${board.template.layoutVersion}`,
      }
    }
    const failures: PlanFailure[] = []
    plan.cellIds.forEach((cellId, index) => {
      const bound = board.byId.get(cellId)
      if (!bound) {
        failures.push({ zone: '当前区域', reason: '无法映射到当前页面' })
        return
      }
      const zone = this.failureZone(board, bound.cell)
      if (bound.seatKey !== plan.seatKeys[index]) {
        failures.push({ zone, reason: '页面临时键已变化' })
        return
      }
      if (this.avoidedCellIds.has(cellId)) {
        failures.push({ zone, reason: '被本次主动避开' })
        return
      }
      if (!isEligibleCell(bound)) failures.push({ zone, reason: stateFailurePhrase(bound) })
    })
    if (failures.length === 0) return { ok: true }
    const grouped = new Map<string, PlanFailure & { count: number }>()
    for (const item of failures) {
      const key = `${item.zone}|${item.reason}`
      const existing = grouped.get(key)
      if (existing) existing.count += 1
      else grouped.set(key, { ...item, count: 1 })
    }
    const text = [...grouped.values()]
      .map(item => `${item.zone} ${item.count} 席${item.reason}`)
      .join('；')
    return { ok: false, detail: `方案中 ${failures.length} 个位置不再满足条件：${text}` }
  }

  /** 本次可选集合 = 平台可用集合 − 学生本次主动避开的座位。 */
  private selectableSet(board: PlanBoard): Set<string> {
    const selectable = eligibleSetOf(board)
    for (const cellId of this.avoidedCellIds) selectable.delete(cellId)
    return selectable
  }

  private selectablePendingCount(board: PlanBoard): number {
    let count = 0
    for (const bound of board.cells) {
      if (this.avoidedCellIds.has(bound.cell.id)) continue
      if (
        bound.displayState === 'UNCONFIRMED' ||
        (bound.displayState === 'FREE' && typeof bound.restricted !== 'boolean')
      ) {
        count += 1
      }
    }
    return count
  }

  private clearAvoidedState(): void {
    this.avoidedCellIds.clear()
    this.keepPeers = false
  }

  private computeDecision(board: PlanBoard): PlanDecision {
    return decidePlan({
      template: board.template,
      eligible: this.selectableSet(board),
      zones: board.zones,
      preferenceZone: this.memory.preferredZone,
      allowGap: this.memory.allowGap,
      allowSplit: this.memory.allowSplit,
      rejectedKinds: this.rejectedKinds,
      rejectedSignatures: this.rejectedSignatures,
      anchorCellIds: this.anchorCellIds.length > 0 ? this.anchorCellIds : null,
      feedback: this.memory.feedback,
      pendingCount: this.selectablePendingCount(board),
    })
  }

  private toPlanView(
    candidate: RankedPlanCandidate,
    status: PlanStatus,
    now: number,
    revision: number,
  ): PlanView {
    const board = this.boundBoard
    if (!board) throw new Error('没有页面绑定，不能创建方案')
    const seatKeys = candidate.cellIds.map(cellId => {
      const bound = board.byId.get(cellId)
      if (!bound) throw new Error('方案座位不在当前页面中')
      return bound.seatKey
    })
    return {
      signature: candidate.signature,
      kind: candidate.kind,
      cellIds: [...candidate.cellIds],
      seatKeys,
      ...(candidate.skippedCellId ? { skippedCellId: candidate.skippedCellId } : {}),
      status,
      origin: candidate.kind === 'STRICT' ? 'strict' : 'relaxed',
      revision,
      layoutVersion: board.template.layoutVersion,
      overlap: candidate.overlap,
      retainedCellIds: [...candidate.retainedCellIds],
      addedCellIds: [...candidate.addedCellIds],
      removedAnchorCellIds: [...candidate.removedAnchorCellIds],
      distance: candidate.distance,
      zoneId: candidate.zoneId,
      zoneText: candidate.zoneText,
      spansZones: candidate.spansZones,
      bias: candidate.bias,
      createdAt: now,
    }
  }

  private refreshAlternatives(decision: PlanDecision, selectedSignature: string | null): void {
    this.alternatives = decision.relaxedRanked.map((candidate, index) => ({
      signature: candidate.signature,
      kind: candidate.kind,
      kindLabel: PLAN_KIND_LABELS[candidate.kind],
      zoneText: candidate.zoneText,
      overlap: candidate.overlap,
      distance: candidate.distance,
      bias: candidate.bias,
      selected: candidate.signature === selectedSignature,
      rank: index + 1,
    }))
  }

  private recompute(now: number, cause: RecomputeCause): void {
    const board = this.boundBoard
    if (!board || this.state === 'ENDED') return

    // 1. 活跃方案仍有效则保持，不因无关变化打扰。
    if (this.currentPlan) {
      const check = this.validatePlan(this.currentPlan)
      if (check.ok) {
        this.decision = this.computeDecision(board)
        this.alternatives = []
        this.pendingPlan = null
        this.setState('ACTIVE', 'plan_still_valid', now)
        return
      }
      this.anchorCellIds = sortedCellIds(this.currentPlan.cellIds, board)
      this.currentPlan = null
      this.record('CHECK', '原方案失效，已撤回', `${check.detail}。正在重新规划…`, 'warn', now)
    }

    // 2. 待确认方案若不再有效则立即撤回；即使仍有效，也必须在最新数据上重新求解后才保留。
    const pendingWasPresent = Boolean(this.pendingPlan)
    if (this.pendingPlan) {
      const check = this.validatePlan(this.pendingPlan)
      if (!check.ok) {
        this.record(
          'CHECK',
          '待确认方案已失效，已撤回',
          `${check.detail}。不会沿用上一轮同意，正在重新计算…`,
          'warn',
          now,
        )
        this.pendingPlan = null
      }
    }

    // 3. 基于当前可用集合与约束重新求解。
    const decision = this.computeDecision(board)
    this.decision = decision

    if (decision.outcome === 'STRICT') {
      const chosen = decision.chosen!
      if (this.pendingPlan || pendingWasPresent) {
        this.pendingPlan = null
        this.record(
          'ACT',
          '出现三连座，切回严格方案',
          '当前存在同排三连座，不再需要你对替代坐法作出确认。',
          'good',
          now,
        )
      }
      const anchorBefore = this.anchorCellIds.length > 0 ? [...this.anchorCellIds] : null
      this.currentPlan = this.toPlanView(chosen, 'recommended', now, this.revision)
      this.anchorCellIds = []
      this.explanation = explainStrict({
        chosen,
        strictRanked: decision.strictRanked,
        preferenceZone: this.memory.preferredZone,
        anchorCellIds: anchorBefore,
        keepPeers: this.keepPeers,
      })
      this.alternatives = []
      const restored = Boolean(
        anchorBefore && anchorBefore.length === GROUP_SIZE && chosen.overlap === GROUP_SIZE,
      )
      this.setState('ACTIVE', restored ? 'restored' : 'strict_chosen', now)
      this.record(
        'ACT',
        restored ? '恢复原三连座方案' : '生成三连座推荐方案',
        this.explanation.summary,
        'good',
        now,
      )
      return
    }

    if (decision.outcome === 'RELAX') {
      const existingMatch = this.pendingPlan
        ? (decision.relaxedRanked.find(
            candidate => candidate.signature === this.pendingPlan!.signature,
          ) ?? null)
        : null
      if (existingMatch && this.pendingPlan) {
        this.pendingPlan = { ...this.pendingPlan, revision: this.revision }
        this.explanation = explainRelaxed({
          chosen: existingMatch,
          relaxedRanked: decision.relaxedRanked,
          preferenceZone: this.memory.preferredZone,
          anchorCellIds: this.anchorCellIds.length > 0 ? this.anchorCellIds : null,
          memory: this.memory,
          keepPeers: this.keepPeers,
        })
        this.refreshAlternatives(decision, existingMatch.signature)
        this.setState('NEGOTIATING', 'pending_still_valid', now)
        if (cause === 'seats_changed') {
          this.record(
            'DECIDE',
            '复核待确认方案',
            '变化后当前待确认组合仍满足条件，保持提议并等待你的确认。',
            'neutral',
            now,
          )
        }
        return
      }
      const chosen = decision.chosen!
      this.pendingPlan = this.toPlanView(chosen, 'pending', now, this.revision)
      this.explanation = explainRelaxed({
        chosen,
        relaxedRanked: decision.relaxedRanked,
        preferenceZone: this.memory.preferredZone,
        anchorCellIds: this.anchorCellIds.length > 0 ? this.anchorCellIds : null,
        memory: this.memory,
        keepPeers: this.keepPeers,
      })
      this.refreshAlternatives(decision, chosen.signature)
      this.setState('NEGOTIATING', 'relaxed_proposed', now)
      this.record(
        'ACT',
        `提出协商方案：${PLAN_KIND_LABELS[chosen.kind]}`,
        this.explanation.summary,
        'warn',
        now,
      )
      return
    }

    // 4. 无可行方案：等待，不提出无效问题。
    const wasWaiting = this.state === 'WAITING'
    this.pendingPlan = null
    this.alternatives = []
    this.explanation = explainWait({
      decision,
      preferenceZone: this.memory.preferredZone,
      rejectedKinds: this.rejectedKinds,
      memory: this.memory,
      lastRejectedKind: this.lastRejectedKind,
    })
    const reason = decision.waitReason ?? 'NO_COMBINATION'
    this.setState('WAITING', reason, now)
    if (
      !wasWaiting ||
      [
        'seats_changed',
        'config',
        'reject',
        'accept_failed',
        'reset_memory',
        'avoid',
        'unavoid',
      ].includes(cause)
    ) {
      this.record(
        'ACT',
        `暂无合适组合：${WAIT_REASON_LABELS[reason]}`,
        this.explanation.summary,
        'info',
        now,
      )
    }
  }

  private handleMappingFailure(error: unknown, now: number): void {
    const message = mappingErrorText(error)
    this.boundBoard = null
    this.currentPlan = null
    this.pendingPlan = null
    this.clearAvoidedState()
    this.decision = null
    this.alternatives = []
    this.suspendedReason = null
    this.mappingError = message
    this.setState('LAYOUT_UNSUPPORTED', 'layout_mapping_failed', now)
    this.explanation = explainUnsupported(message)
    this.record('CHECK', '布局映射校验未通过', message, 'danger', now)
  }

  private enterStale(now: number, title: string, detail: string, anchorBeforeClear = true): void {
    if (anchorBeforeClear && this.currentPlan) {
      this.anchorCellIds = sortedCellIds(
        this.currentPlan.cellIds,
        this.boundBoard ?? ({ byId: new Map() } as PlanBoard),
      )
    }
    this.currentPlan = null
    this.pendingPlan = null
    this.decision = null
    this.alternatives = []
    this.suspendedReason = 'STALE'
    this.revision += 1
    this.setState('SUSPENDED', 'stale', now)
    this.explanation = explainSuspended('STALE')
    this.record('PERCEIVE', title, detail, 'warn', now)
  }

  private diffText(
    oldBoard: PlanBoard | null,
    newBoard: PlanBoard,
  ): { count: number; text: string } {
    if (!oldBoard) return { count: 0, text: '' }
    const groups = new Map<string, { zone: string; label: string; count: number }>()
    let count = 0
    for (const oldBound of oldBoard.cells) {
      const next = newBoard.byId.get(oldBound.cell.id)
      if (!next) continue
      if (
        oldBound.seatKey === next.seatKey &&
        oldBound.displayState === next.displayState &&
        oldBound.restricted === next.restricted
      ) {
        continue
      }
      let label: string
      if (oldBound.seatKey !== next.seatKey) {
        label = '页面临时键变化'
      } else if (isEligibleCell(oldBound) && !isEligibleCell(next)) {
        label = stateFailurePhrase(next)
      } else if (!isEligibleCell(oldBound) && isEligibleCell(next)) {
        label = '恢复为可用空座'
      } else if (oldBound.displayState !== next.displayState) {
        label = `${displayStateLabel(oldBound.displayState)} → ${displayStateLabel(next.displayState)}`
      } else if (next.restricted === true) {
        label = '暂停推荐'
      } else if (next.restricted === false) {
        label = '解除推荐限制'
      } else {
        label = '限制待核'
      }
      count += 1
      const zone = this.failureZone(newBoard, oldBound.cell)
      const key = `${zone}|${label}`
      const existing = groups.get(key)
      if (existing) existing.count += 1
      else groups.set(key, { zone, label, count: 1 })
    }
    const text = [...groups.values()]
      .map(item => `${item.zone} ${item.count} 席${item.label}`)
      .join('；')
    return { count, text }
  }

  /** 感知：收到本页完整且已重新绑定的快照（首次加载、重连或手动刷新）。 */
  onSnapshot(input: SnapshotInput, now = this.now()): boolean {
    if (this.state === 'ENDED') return false
    const previousVersion = this.lastBoundVersion
    const wasSuspended = this.state === 'SUSPENDED'
    const suspendReason = this.suspendedReason
    const layoutChanged = previousVersion !== null && previousVersion !== input.layoutVersion

    this.revision += 1
    this.lastBoundVersion = input.layoutVersion
    this.latestCaptureTime = input.latestCaptureTime
    this.latestCaptureMs = parseTimestamp(input.latestCaptureTime)
    if (layoutChanged) {
      this.currentPlan = null
      this.pendingPlan = null
      this.anchorCellIds = []
      this.clearAvoidedState()
      this.decision = null
      this.alternatives = []
      this.record(
        'PERCEIVE',
        `布局版本更新为 v${input.layoutVersion}`,
        `从 v${previousVersion} 切换到 v${input.layoutVersion}，旧方案不跨版本沿用，正在重新建立几何映射。`,
        'neutral',
        now,
      )
    }

    try {
      const bound = bindSnapshot(this.templates, this.roomId, input.layoutVersion, input.seats)
      if (this.isExpired(this.latestCaptureMs, now)) {
        this.boundBoard = degradeBoard(bound)
        this.mappingError = null
        this.suspendedReason = null
        this.enterStale(
          now,
          '快照采集时间已超过 90 秒',
          '本页快照已超龄，全部座位按暂未确认处理，已撤回方案并等待新的有效数据。',
          false,
        )
        return true
      }
      const noObservation = this.latestCaptureMs === null
      this.boundBoard = noObservation ? degradeBoard(bound) : bound
      this.mappingError = null
      this.suspendedReason = null
      const title =
        wasSuspended && suspendReason === 'STREAM_LOST'
          ? '重新获取快照并完成重绑'
          : wasSuspended && suspendReason === 'LAYOUT_RELOAD'
            ? `按布局 v${input.layoutVersion} 重新绑定`
            : layoutChanged
              ? `按布局 v${input.layoutVersion} 完成重绑`
              : '收到有效座位快照'
      const detail = noObservation
        ? `共 ${bound.cells.length} 座，坐标逐一匹配；当前无有效观测，全部按暂未确认处理`
        : `共 ${bound.cells.length} 座，坐标与已校准布局逐一匹配，临时键已重新绑定`
      this.record('PERCEIVE', title, detail, 'neutral', now)
      this.recompute(
        now,
        wasSuspended
          ? suspendReason === 'LAYOUT_RELOAD'
            ? 'layout_reload'
            : 'reconnect'
          : 'snapshot',
      )
      return true
    } catch (error) {
      this.handleMappingFailure(error, now)
      return false
    }
  }

  /** 感知：同页状态、失效或限制推送后，本页合并得到的最新完整座位集合。 */
  onSeatsChanged(input: SeatsChangedInput, now = this.now()): boolean {
    if (this.state === 'ENDED') return false
    const cause = input.cause ?? 'state'
    if (!this.boundBoard || input.layoutVersion !== this.boundBoard.template.layoutVersion)
      return false
    if (this.state === 'SUSPENDED' && cause !== 'state') return false

    const captureMs = parseTimestamp(input.latestCaptureTime)
    const expired = this.isExpired(captureMs, now)
    const wasSuspended = this.state === 'SUSPENDED'
    if (wasSuspended && (expired || captureMs === null)) return false

    let bound: PlanBoard
    try {
      bound = bindSnapshot(this.templates, this.roomId, input.layoutVersion, input.seats)
    } catch (error) {
      this.latestCaptureTime = input.latestCaptureTime
      this.latestCaptureMs = captureMs
      this.handleMappingFailure(error, now)
      return false
    }

    const diff = this.diffText(this.boundBoard, bound)
    const timestampChanged = this.latestCaptureTime !== input.latestCaptureTime
    if (diff.count === 0 && !timestampChanged && !expired && !wasSuspended) return false

    this.revision += 1
    this.latestCaptureTime = input.latestCaptureTime
    this.latestCaptureMs = captureMs

    if (expired) {
      this.boundBoard = degradeBoard(bound)
      this.enterStale(
        now,
        '状态推送已超龄',
        '最新采集时间超过 90 秒有效期，已撤回方案并等待新的有效数据。',
        true,
      )
      return true
    }

    this.boundBoard = captureMs === null ? degradeBoard(bound) : bound
    if (wasSuspended) this.suspendedReason = null

    if (diff.count > 0) {
      this.record(
        'PERCEIVE',
        wasSuspended ? `恢复有效推送（${diff.count} 处变化）` : `收到 ${diff.count} 处座位变化`,
        diff.text,
        'neutral',
        now,
      )
    } else if (wasSuspended) {
      this.record(
        'PERCEIVE',
        '恢复有效推送',
        '收到新的有效采集时间与完整座位状态，解除挂起并重新评估。',
        'neutral',
        now,
      )
    }

    if (diff.count === 0 && !wasSuspended) {
      // 仅采集时间更新：当前方案必须保持原样，只推进待确认方案的修订号。
      if (this.pendingPlan) this.pendingPlan = { ...this.pendingPlan, revision: this.revision }
      return true
    }
    this.recompute(now, wasSuspended ? 'reconnect' : 'seats_changed')
    return true
  }

  /** 感知：流断开时先撤回所有建议，重连后由新快照恢复。 */
  onStreamLost(now = this.now()): boolean {
    if (this.state === 'ENDED' || this.state === 'LAYOUT_UNSUPPORTED') return false
    if (this.state === 'SUSPENDED' && this.suspendedReason === 'STREAM_LOST') return false
    if (this.currentPlan && this.boundBoard) {
      this.anchorCellIds = sortedCellIds(this.currentPlan.cellIds, this.boundBoard)
    }
    this.currentPlan = null
    this.pendingPlan = null
    this.decision = null
    this.alternatives = []
    this.suspendedReason = 'STREAM_LOST'
    this.revision += 1
    this.setState('SUSPENDED', 'stream_lost', now)
    this.explanation = explainSuspended('STREAM_LOST')
    this.record(
      'PERCEIVE',
      '实时连接断开',
      '已撤回当前方案与待确认提议；将重新获取快照、生成新页面临时键并恢复规划。',
      'warn',
      now,
    )
    return true
  }

  /** 感知：90 秒时效看门狗。89.999s / 90s 仍有效，超过 90s 才失效。 */
  onStale(now = this.now()): boolean {
    if (this.state === 'ENDED' || this.state === 'LAYOUT_UNSUPPORTED' || this.state === 'SUSPENDED')
      return false
    if (!this.isExpired(this.latestCaptureMs, now)) return false
    if (this.currentPlan && this.boundBoard) {
      this.anchorCellIds = sortedCellIds(this.currentPlan.cellIds, this.boundBoard)
    }
    this.enterStale(
      now,
      '采集数据超过 90 秒',
      '最新采集时间已超过有效期，已撤回方案与待确认提议；需要新的有效数据才能恢复。',
      false,
    )
    return true
  }

  /** 感知：布局版本变化通知，旧流应停止并重新获取详情。 */
  onLayoutChanged(newVersion: number, now = this.now()): boolean {
    if (this.state === 'ENDED') return false
    const from = this.lastBoundVersion
    if (from !== null && from === newVersion) return false
    if (this.state === 'SUSPENDED' && this.suspendedReason === 'LAYOUT_RELOAD') return false
    this.currentPlan = null
    this.pendingPlan = null
    this.anchorCellIds = []
    this.clearAvoidedState()
    this.decision = null
    this.alternatives = []
    this.boundBoard = null
    this.latestCaptureTime = null
    this.latestCaptureMs = null
    this.mappingError = null
    this.suspendedReason = 'LAYOUT_RELOAD'
    this.revision += 1
    const fromVersion = from ?? 0
    this.setState('SUSPENDED', 'layout_reload', now)
    this.explanation = explainLayoutReload(fromVersion, newVersion)
    this.record(
      'PERCEIVE',
      '收到布局换版通知',
      `布局 v${fromVersion} → v${newVersion}：已撤回旧方案与待确认提议，旧页面临时键不会跨版本复用，等待按新布局重新获取快照。`,
      'warn',
      now,
    )
    return true
  }

  /** 感知：教室关闭、越权或资格失效，终止当前任务。 */
  onClosed(message: string, now = this.now()): void {
    const alreadyClosed = this.state === 'ENDED' && this.endedReason === 'ROOM_CLOSED'
    this.revision += 1
    this.currentPlan = null
    this.pendingPlan = null
    this.anchorCellIds = []
    this.clearAvoidedState()
    this.boundBoard = null
    this.decision = null
    this.alternatives = []
    this.suspendedReason = null
    this.mappingError = null
    this.latestCaptureTime = null
    this.latestCaptureMs = null
    this.endedReason = 'ROOM_CLOSED'
    this.setState('ENDED', 'room_closed', now)
    if (alreadyClosed) return
    this.explanation = explainEnded('ROOM_CLOSED', message)
    this.record('ACT', '教室不可用，规划终止', this.explanation.summary, 'danger', now)
  }

  private rejectOverrideActive(): boolean {
    if (!this.currentPlan || !this.boundBoard) return false
    this.anchorCellIds = sortedCellIds(this.currentPlan.cellIds, this.boundBoard)
    this.currentPlan = null
    return true
  }

  /** 决策/行动：确认采用当前待确认的替代方案，确认前再次校验修订号、版本、临时键与逐座状态。 */
  acceptPending(now = this.now()): AcceptResult {
    if (this.state !== 'NEGOTIATING' || !this.pendingPlan || !this.boundBoard) {
      return { ok: false, reason: 'NO_PENDING' }
    }
    const pending = this.pendingPlan
    if (pending.revision !== this.revision) {
      this.record(
        'CHECK',
        '确认前复核：修订号已变化',
        '页面数据已更新，不能把上一轮同意自动套到新组合；已重新求解，请确认最新提议。',
        'warn',
        now,
      )
      this.pendingPlan = null
      this.recompute(now, 'accept_failed')
      return { ok: false, reason: 'REVISION_MISMATCH' }
    }
    const check = this.validatePlan(pending)
    if (!check.ok) {
      this.pendingPlan = null
      this.record(
        'CHECK',
        '确认前复核未通过',
        `${check.detail}。未采用旧方案，正在重新求解。`,
        'warn',
        now,
      )
      this.recompute(now, 'accept_failed')
      return { ok: false, reason: 'INVALIDATED' }
    }
    this.revision += 1
    const accepted: PlanView = {
      ...clonePlanView(pending),
      status: 'accepted',
      acceptedAt: now,
      revision: this.revision,
    }
    const kind = pending.kind as RelaxedKind
    this.currentPlan = accepted
    this.pendingPlan = null
    this.anchorCellIds = []
    this.alternatives = []
    this.memory = withFeedback(this.memory, kind, 'accepted', iso(now))
    this.emitMemory()
    this.explanation = explainAccepted(accepted, false)
    this.setState('ACTIVE', 'accepted', now)
    this.record(
      'ACT',
      '确认采用替代方案',
      `已采用「${PLAN_KIND_LABELS[kind]}」方案（${accepted.zoneText}）。仅确认选择，不会预留座位。`,
      'good',
      now,
    )
    this.record(
      'MEMORY',
      '记录采用反馈',
      `已记住你接受过「${PLAN_KIND_LABELS[kind]}」，后续在多个替代方案并列时会优先考虑。`,
      'neutral',
      now,
    )
    return { ok: true, plan: clonePlanView(accepted) }
  }

  /** 决策/行动：确认采用当前推荐的三连座（不预留座位）。 */
  acknowledgeActive(now = this.now()): AcceptResult {
    if (this.state !== 'ACTIVE' || !this.currentPlan) return { ok: false, reason: 'NO_ACTIVE' }
    const check = this.validatePlan(this.currentPlan)
    if (!check.ok) {
      this.rejectOverrideActive()
      this.record(
        'CHECK',
        '确认前复核未通过',
        `${check.detail}。未采用旧方案，正在重新规划。`,
        'warn',
        now,
      )
      this.recompute(now, 'accept_failed')
      return { ok: false, reason: 'INVALIDATED' }
    }
    if (this.currentPlan.status === 'accepted')
      return { ok: true, plan: clonePlanView(this.currentPlan) }
    this.revision += 1
    const accepted: PlanView = {
      ...clonePlanView(this.currentPlan),
      status: 'accepted',
      acceptedAt: now,
      revision: this.revision,
    }
    this.currentPlan = accepted
    this.explanation = explainAccepted(accepted, true)
    this.record(
      'ACT',
      '确认采用三连座方案',
      `已采用位于${accepted.zoneText}的同排三连座。仅确认选择，不会预留座位。`,
      'good',
      now,
    )
    return { ok: true, plan: clonePlanView(accepted) }
  }

  /** 决策/行动：拒绝当前待确认方案；strict_only 记住“只等同排三连座”。 */
  rejectPending(mode: RejectMode, now = this.now()): RejectResult {
    if (this.state !== 'NEGOTIATING' || !this.pendingPlan)
      return { ok: false, reason: 'NO_PENDING' }
    const plan = this.pendingPlan
    const kind = plan.kind as RelaxedKind
    this.revision += 1
    this.lastRejectedKind = kind
    this.rejectedSignatures.add(plan.signature)
    if (mode === 'strict_only') {
      for (const relaxed of RELAXED_KINDS) this.rejectedKinds.add(relaxed)
    }
    this.memory = withFeedback(this.memory, kind, 'rejected', iso(now))
    this.emitMemory()
    this.pendingPlan = null
    if (mode === 'strict_only') {
      this.record(
        'ACT',
        '只等同排三连座',
        `已拒绝全部替代坐法；本次任务不再询问${RELAXED_KINDS.map(item => `「${PLAN_KIND_LABELS[item]}」`).join('或')}。`,
        'warn',
        now,
      )
    } else {
      this.record(
        'ACT',
        '拒绝当前替代方案',
        `已拒绝「${PLAN_KIND_LABELS[kind]}」这一组；本次任务不会再提出同一组合。`,
        'warn',
        now,
      )
    }
    this.record(
      'MEMORY',
      '记录拒绝反馈',
      `已记住未接受「${PLAN_KIND_LABELS[kind]}」；后续候选并列时会降低它的优先次序，但不会永久封禁。`,
      'neutral',
      now,
    )
    this.recompute(now, 'reject')
    return { ok: true }
  }

  /** 行动：在多个可行替代之间切换待确认提议（仍需学生确认才采用）。 */
  selectAlternative(signature: string, now = this.now()): SelectAlternativeResult {
    if (this.state !== 'NEGOTIATING' || !this.pendingPlan || !this.decision || !this.boundBoard) {
      return { ok: false, reason: 'NO_PENDING' }
    }
    const match = this.decision.relaxedRanked.find(candidate => candidate.signature === signature)
    if (!match) return { ok: false, reason: 'UNKNOWN_ALTERNATIVE' }
    if (match.signature === this.pendingPlan.signature)
      return { ok: true, plan: clonePlanView(this.pendingPlan) }
    this.revision += 1
    this.pendingPlan = this.toPlanView(match, 'pending', now, this.revision)
    this.explanation = explainRelaxed({
      chosen: match,
      relaxedRanked: this.decision.relaxedRanked,
      preferenceZone: this.memory.preferredZone,
      anchorCellIds: this.anchorCellIds.length > 0 ? this.anchorCellIds : null,
      memory: this.memory,
      keepPeers: this.keepPeers,
    })
    this.refreshAlternatives(this.decision, match.signature)
    this.setState('NEGOTIATING', 'alternative_selected', now)
    this.record(
      'ACT',
      '切换待确认方案',
      `待确认提议改为「${PLAN_KIND_LABELS[match.kind]}」（${match.zoneText}）。仍需你确认后才会采用。`,
      'neutral',
      now,
    )
    return { ok: true, plan: clonePlanView(this.pendingPlan) }
  }

  /** 内部映射辅助：按当前页面的临时键反查几何位置编号（不向学生界面展示）。 */
  cellIdForSeatKey(seatKey: string): string | null {
    if (!seatKey || !this.boundBoard) return null
    for (const bound of this.boundBoard.cells) {
      if (bound.seatKey === seatKey) return bound.cell.id
    }
    return null
  }

  /** 返回座位所在偏好区域文案（前区·中列等），用于报修草稿标注原座，不暴露行列编号。 */
  zoneTextForSeatKey(seatKey: string): string | null {
    if (!seatKey || !this.boundBoard) return null
    for (const bound of this.boundBoard.cells) {
      if (bound.seatKey !== seatKey) continue
      const zone = zoneOfCell(this.boundBoard.zones, bound.cell)
      return zone ? zoneLabel(zone) : null
    }
    return null
  }

  /**
   * 加入本次主动避开集合（AG-05）：仅在当前任务、教室、日期、时段与已核对布局内有效。
   * 避开会递增修订号并重新校验当前方案、待确认方案、备选列表与后续接受操作；
   * 不改变平台四态、平台限制或原座反馈资格，也不写入长期坐法记忆。
   */
  avoidSeat(cellId: string, options: { keepPeers?: boolean } = {}, now = this.now()): boolean {
    if (!['ACTIVE', 'NEGOTIATING', 'WAITING'].includes(this.state) || !this.boundBoard) {
      return false
    }
    const bound = this.boundBoard.byId.get(cellId)
    if (!bound) return false
    const alreadyAvoided = this.avoidedCellIds.has(cellId)
    const nextKeep = typeof options.keepPeers === 'boolean' ? options.keepPeers : this.keepPeers
    if (alreadyAvoided && nextKeep === this.keepPeers) return false

    if (alreadyAvoided) {
      this.keepPeers = nextKeep
      this.revision += 1
      this.record(
        'PERCEIVE',
        nextKeep ? '记住尽量保留同伴位置' : '取消保留同伴位置偏好',
        '本次避开的座位保持不变；只调整换座比较时的同伴保留偏好。',
        'neutral',
        now,
      )
      this.recompute(now, 'config')
      return true
    }

    this.avoidedCellIds.add(cellId)
    this.keepPeers = nextKeep
    this.revision += 1
    const zone = this.failureZone(this.boundBoard, bound.cell)
    this.record(
      'PERCEIVE',
      '加入本次避开集合',
      `已将${zone}所选座位加入本次主动避开（仅本任务有效）；平台四态、平台限制与原座反馈资格均保持不变。`,
      'warn',
      now,
    )
    this.recompute(now, 'avoid')
    return true
  }

  /** 撤销只能移除本地避开标记，不能撤销已提交工单，也不能解除平台限制；不会强制恢复已采用的旧方案。 */
  unavoidSeat(cellId: string, now = this.now()): boolean {
    if (!this.avoidedCellIds.has(cellId)) return false
    this.avoidedCellIds.delete(cellId)
    this.revision += 1
    this.record(
      'PERCEIVE',
      '撤销本次避开',
      '仅移除本地避开标记，不撤销已提交工单，也不解除平台限制。',
      'neutral',
      now,
    )
    if (this.boundBoard && ['ACTIVE', 'NEGOTIATING', 'WAITING'].includes(this.state)) {
      this.recompute(now, 'unavoid')
    }
    return true
  }

  /** 记录“尽量保留同伴位置”的本次任务诉求；它不是工单内容，也不写入 memory.ts 的坐法偏好。 */
  setKeepPeers(enabled: boolean, now = this.now()): boolean {
    if (this.keepPeers === enabled) return false
    this.keepPeers = enabled
    this.revision += 1
    this.record(
      'PERCEIVE',
      enabled ? '记住尽量保留同伴位置' : '取消保留同伴位置偏好',
      enabled
        ? '换座时优先保留原方案中仍可用的同伴位置；该诉求不会写入报修内容或长期坐法记忆。'
        : '已取消本次“尽量保留同伴位置”诉求。',
      'neutral',
      now,
    )
    if (this.boundBoard && ['ACTIVE', 'NEGOTIATING', 'WAITING'].includes(this.state)) {
      this.recompute(now, 'config')
    }
    return true
  }

  /** 用户目标变化：偏好区域切换。清空旧方案与重叠锚点（旧方案不再作为延续性依据），按新偏好重新评估。 */
  setPreferenceZone(zone: ZoneId, now = this.now()): boolean {
    if (!isZoneId(zone) || zone === this.memory.preferredZone) return false
    this.revision += 1
    this.memory = { ...cloneMemory(this.memory), preferredZone: zone, updatedAt: iso(now) }
    this.emitMemory()
    const hadPlan = Boolean(this.currentPlan || this.pendingPlan)
    this.currentPlan = null
    this.pendingPlan = null
    this.anchorCellIds = []
    this.alternatives = []
    this.decision = null
    this.record(
      'PERCEIVE',
      '偏好区域已更新',
      `偏好区域改为「${zoneLabel(zone)}」${hadPlan ? '，旧方案不再保留，正在按新偏好重新评估' : '，后续按新偏好规划'}。`,
      'neutral',
      now,
    )
    if (
      this.boundBoard &&
      this.state !== 'SUSPENDED' &&
      this.state !== 'LAYOUT_UNSUPPORTED' &&
      this.state !== 'ENDED'
    ) {
      this.recompute(now, 'config')
    }
    return true
  }

  /** 用户目标变化：允许的替代坐法。重新勾选曾被任务级拒绝的坐法时，视为重新授权。 */
  setAllowedKinds(kinds: { GAP: boolean; SPLIT: boolean }, now = this.now()): boolean {
    if (kinds.GAP === this.memory.allowGap && kinds.SPLIT === this.memory.allowSplit) return false
    this.revision += 1
    const newlyEnabled: RelaxedKind[] = []
    if (kinds.GAP && !this.memory.allowGap) newlyEnabled.push('GAP')
    if (kinds.SPLIT && !this.memory.allowSplit) newlyEnabled.push('SPLIT')
    this.memory = {
      ...cloneMemory(this.memory),
      allowGap: kinds.GAP,
      allowSplit: kinds.SPLIT,
      updatedAt: iso(now),
    }
    for (const kind of newlyEnabled) this.rejectedKinds.delete(kind)
    this.emitMemory()
    const allowedText = [kinds.GAP ? '同排隔一席' : null, kinds.SPLIT ? '前后排 2+1' : null].filter(
      Boolean,
    )
    this.record(
      'DECIDE',
      '替代坐法设置已更新',
      allowedText.length > 0
        ? `允许协商：${allowedText.join('、')}；仍只在需要改变坐法时询问并等待确认。`
        : '已关闭替代坐法：只接受同排三连座，无解时安静等待。',
      'neutral',
      now,
    )
    if (
      this.boundBoard &&
      this.state !== 'SUSPENDED' &&
      this.state !== 'LAYOUT_UNSUPPORTED' &&
      this.state !== 'ENDED'
    ) {
      this.recompute(now, 'config')
    }
    return true
  }

  /** 隐私开关：只控制是否写入本机长期记忆，不改变当前会话已学到的反馈。 */
  setRemember(enabled: boolean, now = this.now()): boolean {
    if (enabled === this.memory.remember) return false
    this.memory = { ...cloneMemory(this.memory), remember: enabled, updatedAt: iso(now) }
    this.emitMemory()
    this.record(
      'MEMORY',
      enabled ? '已开启本机偏好记忆' : '已关闭本机偏好记忆',
      enabled
        ? '偏好与反馈统计仅保存在当前浏览器，不包含身份信息。'
        : '已清除本机保存的长期偏好，当前会话内的选择仍然有效。',
      'neutral',
      now,
    )
    return true
  }

  /** 清空长期与任务级偏好，恢复默认偏好（前区·中列，允许两种替代坐法）。 */
  resetPreferences(now = this.now()): void {
    this.revision += 1
    this.memory = defaultMemory()
    this.emitMemory()
    this.rejectedKinds.clear()
    this.rejectedSignatures.clear()
    this.lastRejectedKind = null
    this.currentPlan = null
    this.pendingPlan = null
    this.anchorCellIds = []
    this.alternatives = []
    this.decision = null
    this.record(
      'MEMORY',
      '已重置偏好记忆',
      '偏好恢复为「前区·中列」，允许替代坐法；本次任务拒绝记录已清空。',
      'neutral',
      now,
    )
    if (
      this.boundBoard &&
      this.state !== 'SUSPENDED' &&
      this.state !== 'LAYOUT_UNSUPPORTED' &&
      this.state !== 'ENDED'
    ) {
      this.recompute(now, 'reset_memory')
    }
  }

  /** 停止任务（UC06）：清空本次方案与拒绝记录，保留普通座位图与长期记忆。 */
  cancelTask(now = this.now()): boolean {
    if (this.state === 'ENDED') return false
    this.revision += 1
    this.currentPlan = null
    this.pendingPlan = null
    this.anchorCellIds = []
    this.rejectedKinds.clear()
    this.rejectedSignatures.clear()
    this.lastRejectedKind = null
    this.clearAvoidedState()
    this.boundBoard = null
    this.decision = null
    this.alternatives = []
    this.suspendedReason = null
    this.mappingError = null
    this.latestCaptureTime = null
    this.latestCaptureMs = null
    this.endedReason = 'CANCELLED'
    this.setState('ENDED', 'cancelled', now)
    this.explanation = explainEnded('CANCELLED')
    this.record(
      'ACT',
      '结束同行规划',
      '已清空当前方案与本次任务拒绝记录；普通座位图与单座反馈仍可使用。',
      'neutral',
      now,
    )
    return true
  }

  /** 开始新任务：仅在 ENDED 后可用，保留偏好记忆，等待新的有效快照重新规划。 */
  beginNewTask(now = this.now()): boolean {
    if (this.state !== 'ENDED') return false
    this.revision += 1
    this.currentPlan = null
    this.pendingPlan = null
    this.anchorCellIds = []
    this.rejectedKinds.clear()
    this.rejectedSignatures.clear()
    this.lastRejectedKind = null
    this.clearAvoidedState()
    this.boundBoard = null
    this.decision = null
    this.alternatives = []
    this.latestCaptureTime = null
    this.latestCaptureMs = null
    this.suspendedReason = null
    this.endedReason = null
    this.mappingError = null
    this.setState('IDLE', 'new_task', now)
    this.explanation = explainInitial()
    this.record(
      'ACT',
      '开始新的同行规划',
      '已清空上次任务的方案与拒绝记录，等待本页新的有效快照后重新规划。',
      'neutral',
      now,
    )
    return true
  }

  private stateDetail(): string {
    switch (this.state) {
      case 'IDLE':
        return '等待本页有效快照'
      case 'ACTIVE':
        return this.currentPlan?.status === 'accepted'
          ? '已采用方案，持续监测中'
          : '推荐方案有效，持续监测中'
      case 'NEGOTIATING':
        return '替代坐法等待你的确认'
      case 'WAITING':
        return this.decision?.waitReason === 'ALL_REJECTED'
          ? '尊重你的拒绝，只等待可行变化'
          : this.decision?.waitReason === 'PENDING_CONFIRMATION'
            ? '有座位待确认，恢复后自动重评'
            : '持续监测，条件满足时自动重排'
      case 'SUSPENDED':
        return this.suspendedReason === 'STALE'
          ? '数据超龄，等待新快照'
          : this.suspendedReason === 'LAYOUT_RELOAD'
            ? '布局换版，正在重新绑定'
            : '连接中断，正在重连'
      case 'LAYOUT_UNSUPPORTED':
        return '当前布局无法确认连座'
      case 'ENDED':
        return this.endedReason === 'ROOM_CLOSED' ? '教室不可用，规划终止' : '本次任务已结束'
      default:
        return ''
    }
  }

  getView(): AgentView {
    const meta = STATE_META[this.state]
    const plan =
      this.state === 'ACTIVE' && this.currentPlan
        ? clonePlanView(this.currentPlan)
        : this.state === 'NEGOTIATING' && this.pendingPlan
          ? clonePlanView(this.pendingPlan)
          : null
    const planMode: AgentView['planMode'] = plan
      ? plan.status === 'pending'
        ? 'PENDING'
        : 'ACTIVE'
      : null
    const counts = this.decision ? { ...this.decision.counts } : { ...EMPTY_COUNTS }
    const waitReason = this.state === 'WAITING' ? this.decision?.waitReason : undefined
    const avoidedCellIds = [...this.avoidedCellIds]
    const avoidedSeatKeys = avoidedCellIds
      .map(cellId => this.boundBoard?.byId.get(cellId)?.seatKey)
      .filter((seatKey): seatKey is string => Boolean(seatKey))
    return {
      state: this.state,
      stateLabel: meta.label,
      stateTone: meta.tone,
      stateDetail: this.stateDetail(),
      layoutVersion: this.lastBoundVersion,
      revision: this.revision,
      plan,
      planMode,
      pending: planMode === 'PENDING' && plan ? clonePlanView(plan) : null,
      explanation: {
        ...this.explanation,
        reasons: [...this.explanation.reasons],
      },
      alternatives: this.alternatives.map(item => ({ ...item })),
      decision: {
        outcome: this.decision?.outcome ?? null,
        counts,
        ...(waitReason ? { waitReason } : {}),
      },
      objective: this.getObjective(),
      memory: cloneMemory(this.memory),
      trace: [...this.trace].reverse().map(entry => ({ ...entry })),
      lastTransition: this.lastTransition ? { ...this.lastTransition } : null,
      anchorCellIds: [...this.anchorCellIds],
      avoidedCellIds,
      avoidedSeatKeys,
      keepPeers: this.keepPeers,
      rejectedKinds: [...this.rejectedKinds],
      suspendedReason: this.suspendedReason,
      endedReason: this.endedReason,
      mappingError: this.mappingError,
      latestCaptureTime: this.latestCaptureTime,
      lastUpdatedAt: this.lastUpdatedAt,
    }
  }
}

export function createSeatPlanAgent(options: AgentInitOptions = {}): SeatPlanAgent {
  return new SeatPlanAgent(options)
}
