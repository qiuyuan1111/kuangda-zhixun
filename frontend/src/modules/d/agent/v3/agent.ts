import { isZoneId } from '../types'
import { zoneOfCell } from '../layouts'
import { parsePreferenceText } from './intent'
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
import { solveGuide, type SolvedPlan } from './solver'
import {
  type GuideAgentState,
  type GuideBoard,
  type GuideComparisonView,
  type GuideInitOptions,
  type GuideMemory,
  type GuidePlanView,
  type GuidePreferencePatch,
  type GuidePreferenceSuggestion,
  type GuidePreferences,
  type GuideQuestionOption,
  type GuideQuestionOptionId,
  type GuideSeat,
  type GuideSnapshotInput,
  type GuideTraceEntry,
  type GuideView,
  type ParsedPreferenceText,
  type RegionPreference,
} from './types'
import { PLANNER_TEMPLATES } from '../templates'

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
  | { kind: 'compare'; options: GuideQuestionOption[] }
  | { kind: 'ask_cross_region'; options: GuideQuestionOption[] }
  | { kind: 'ask_split'; options: GuideQuestionOption[] }
  | { kind: 'adopt_split'; options: GuideQuestionOption[] }
  | { kind: 'ask_non_adjacent'; options: GuideQuestionOption[] }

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

  constructor(options: GuideInitOptions = {}) {
    this.templates = options.templates ?? PLANNER_TEMPLATES
    this.now = options.now ?? (() => Date.now())
    this.onMemoryChange = options.onMemoryChange
    this.roomId = options.roomId ?? 'B2-B204'
    this.date = options.date ?? ''
    this.slot = options.slot ?? ''
    this.memory = cloneMemory(options.memory ?? defaultGuideMemory())
    this.prefs = prefsFromMemory(this.memory)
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
    if (!this.prefs.allowSplit && plan.segmentCount > 1) return false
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
      this.prefs.allowSplit ? 1 : 0,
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
          memoryNote: this.prefs.remember ? '已开启偏好记忆：本次区域与邻座偏好会保留到后续任务' : undefined,
        }
        return
      }
      const title = plan.segmentCount > 1
        ? `需要确认：分排方案 ${segmentsLabel(plan)}`
        : need === 1
          ? `推荐方案：${plan.regionText}${plan.neighborSatisfied ? '（两侧邻座空闲）' : ''}`
          : `推荐方案：同排连续 ${need} 席`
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
        memoryNote: this.prefs.remember ? '已开启偏好记忆：本次区域与邻座偏好会保留到后续任务' : undefined,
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

    const result = solveGuide({
      board: this.board,
      selectable,
      pendingCount: counts.pending,
      need,
      preferences: this.prefs,
      anchors: this.anchorCellIds,
      nearCellId: this.nearCellId,
    })
    this.primaryPlan = result.primary ? this.safeRecord(result.primary, now) : null
    this.backupPlan = result.backup ? this.safeRecord(result.backup, now) : null
    this.planA = result.planA ? this.safeRecord(result.planA, now) : null
    this.planB = result.planB ? this.safeRecord(result.planB, now) : null
    this.updateExplanationFromSolve(result)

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
  }

  onSnapshot(input: GuideSnapshotInput, now = this.now()): boolean {
    if (this.state === 'ENDED') return false
    const previousVersion = this.lastBoundVersion
    const layoutChanged = previousVersion !== null && previousVersion !== input.layoutVersion
    this.revision += 1
    this.lastBoundVersion = input.layoutVersion
    this.latestCaptureTime = input.latestCaptureTime
    this.latestCaptureMs = input.latestCaptureTime ? Date.parse(input.latestCaptureTime) : null
    if (layoutChanged) this.clearTaskLocal()
    try {
      const board = bindGuideBoard(this.roomId, input, this.templates)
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
      this.recompute(layoutChanged ? 'snapshot' : 'snapshot', now)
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
    if (!this.board || input.layoutVersion !== this.board.layoutVersion) return false
    try {
      const board = bindGuideBoard(this.roomId, input, this.templates)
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
        this.record('CHECK', '保留仍有效的右侧选择', '原方案仍可用，已更新候选并请确认最新变化。', 'neutral', now)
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
    this.avoidedCellIds.clear()
    this.seatedCellIds.clear()
    this.anchorCellIds = []
    this.nearCellId = null
    this.adoptedPlan = null
    this.clearPlans()
    this.questionState = null
    this.clearNegotiationMemory()
    this.lastComparisonRevision = null
    this.endedReason = null
    this.suspendedReason = null
    this.prefs = prefsFromMemory(this.memory)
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
      clarification?: string | null
    },
    now = this.now(),
  ): GuideActionResult {
    const rawPatch = suggestion.patch ?? {}
    const allowedPatchKeys: ReadonlyArray<keyof GuidePreferencePatch> = [
      'region', 'regionLevel', 'neighborBothEmpty', 'neighborLevel', 'goalPriority', 'allowSplit',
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
    if (rawPatch.allowSplit !== undefined && typeof rawPatch.allowSplit !== 'boolean') {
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
      (rawPatch.allowSplit !== undefined && rawPatch.allowSplit !== this.prefs.allowSplit)
    if (!changedGroup && !changedSeated && !changedPrefs) {
      const clarify = typeof suggestion.clarification === 'string' ? suggestion.clarification.trim() : ''
      if (clarify) {
        this.lastActionError = clarify
        return { ok: false, reason: 'CLARIFICATION', message: clarify }
      }
      this.lastActionError = null
      return { ok: true }
    }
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
    if (rawPatch.allowSplit !== undefined) this.prefs.allowSplit = rawPatch.allowSplit
    this.clearNegotiationMemory()
    this.lastActionError = null
    if (this.prefs.remember && changedPrefs) this.syncMemoryPreference(now)
    const people = `同行 ${this.groupSize} 人${this.seatedCount > 0 ? `、已坐好 ${this.seatedCount} 人` : ''}，还需 ${this.needCount()} 席`
    const regionText = `${regionLabel(this.prefs.region)}（${this.prefs.regionLevel === 'hard' ? '必须' : '尽量'}）`
    const neighborText = this.prefs.neighborBothEmpty
      ? `邻座：${this.prefs.neighborLevel === 'hard' ? '必须两侧空闲' : '尽量两侧空闲'}`
      : '邻座：不限'
    this.record('PERCEIVE', '整理选座偏好', `${people}；区域：${regionText}；${neighborText}`, 'neutral', now)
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

  updatePreferences(patch: GuidePreferencePatch, now = this.now()): GuideActionResult {
    if (patch.region !== undefined && !isRegionPreference(patch.region)) {
      return { ok: false, reason: 'INVALID_REGION', message: '无效的区域偏好' }
    }
    this.revision += 1
    if (patch.region !== undefined) this.prefs.region = patch.region
    if (patch.regionLevel !== undefined) this.prefs.regionLevel = patch.regionLevel
    if (patch.neighborBothEmpty !== undefined) this.prefs.neighborBothEmpty = patch.neighborBothEmpty
    if (patch.neighborLevel !== undefined) this.prefs.neighborLevel = patch.neighborLevel
    if (patch.goalPriority !== undefined) this.prefs.goalPriority = patch.goalPriority
    if (patch.allowSplit !== undefined) this.prefs.allowSplit = patch.allowSplit
    if (patch.remember !== undefined) this.prefs.remember = patch.remember
    this.clearNegotiationMemory()
    this.lastActionError = null
    if (patch.remember !== undefined) this.syncMemoryPreference(now)
    if (this.board && ['ACTIVE', 'COMPARING', 'NEGOTIATING', 'WAITING'].includes(this.state)) {
      this.setState('ACTIVE', now)
      this.recompute('preference', now)
    }
    return { ok: true }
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

  setRemember(enabled: boolean, now = this.now()): GuideActionResult {
    return this.updatePreferences({ remember: enabled }, now)
  }

  resetMemory(now = this.now()): void {
    this.memory = defaultGuideMemory()
    this.emitMemory()
    if (!this.prefs.remember) {
      this.prefs = { ...this.prefs, region: 'ANY', regionLevel: 'soft', neighborBothEmpty: false, neighborLevel: 'soft', goalPriority: 'connect' }
    }
    this.record('MEMORY', '清除偏好记忆', '仅影响后续任务默认偏好，当前任务可继续手动修改。', 'neutral', now)
  }

  private syncMemoryPreference(now: number): void {
    if (this.prefs.remember) {
      this.memory = {
        version: 1,
        remember: true,
        region: this.prefs.region,
        regionLevel: this.prefs.regionLevel,
        neighborBothEmpty: this.prefs.neighborBothEmpty,
        goalPriority: this.prefs.goalPriority,
        updatedAt: iso(now),
      }
    } else {
      this.memory = { ...defaultGuideMemory(), remember: false, updatedAt: iso(now) }
    }
    this.emitMemory()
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
      this.prefs.region = role === 'A' ? this.prefs.region : chosenRegion
      this.prefs.regionLevel = 'soft'
      this.prefs.neighborBothEmpty = role === 'B'
      this.prefs.neighborLevel = 'soft'
      this.clearNegotiationMemory()
      this.clearComparison()
      this.revision += 1
      const fresh: PlanRecord = { ...rebound, revision: this.revision, createdAt: now }
      this.adoptedPlan = fresh
      this.primaryPlan = fresh
      const result = solveGuide({
        board: this.board!,
        selectable: this.selectableSet(),
        pendingCount: this.counts().pending,
        need: this.needCount(),
        preferences: this.prefs,
        anchors: fresh.cellIds,
        nearCellId: this.nearCellId,
      })
      const other = result.primary && result.primary.signature !== fresh.signature
        ? result.primary
        : result.backup && result.backup.signature !== fresh.signature
          ? result.backup
          : null
      this.backupPlan = other ? this.safeRecord(other, now) : null
      this.setState('ACTIVE', now)
      this.questionState = null
      this.explanation = {
        title: `已选择${role === 'A' ? `留在${friendlyRegion(this.prefs.region)}` : '另一项取舍'}`,
        summary: `已采用${friendlyRegion(chosenRegion)}方案，${this.backupPlan ? `并保留同区域备选 ${friendlyRegion(chosenRegion)} 位置。` : '当前没有额外备选。'}`,
        reasons: [
          `本次需要 ${this.needCount()} 席，已确认采用 ${fresh.cellIds.length} 席`,
          '确认仅表示采用当前方案，不预留座位；状态变化时会先复核并撤回失效方案',
        ],
      }
      if (this.prefs.remember) this.syncMemoryPreference(now)
      this.record('ACT', '采用取舍方案', this.explanation.summary, 'good', now)
      return { ok: true }
    }
    this.revision += 1
    const fresh: PlanRecord = { ...rebound, revision: this.revision, createdAt: now }
    this.adoptedPlan = fresh
    this.primaryPlan = fresh
    if (role === 'PRIMARY' && this.backupPlan && this.backupPlan.signature === fresh.signature) this.backupPlan = null
    if (role === 'BACKUP') this.backupPlan = null
    this.questionState = null
    this.setState('ACTIVE', now)
    this.explanation = {
      title: '已采用方案',
      summary: `已采用位于${fresh.regionText}的 ${fresh.cellIds.length} 席方案${fresh.segmentCount > 1 ? `（${segmentsLabel(fresh)}）` : ''}。确认不会预留座位，状态或限制变化时会重新复核。`,
      reasons: [
        `本次需要 ${this.needCount()} 席，当前已采用 ${fresh.cellIds.length} 席`,
        fresh.segmentCount > 1 ? '你已确认分排方案；如条件允许，后续仍优先同排连续段' : '方案满足区域与邻座条件',
      ],
    }
    this.record('ACT', '采用方案', this.explanation.summary, 'good', now)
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
    if (optionId === 'choose_b') return this.adoptPlan('B', expectedRevision, now)
    if (optionId === 'wait') {
      if (question.kind === 'compare') this.compareWaitSignature = this.compareFingerprint()
      if (question.kind === 'adopt_split') this.adoptSplitWaitSignature = this.adoptSplitFingerprint()
      if (question.kind === 'ask_split') this.splitDeclined = true
      if (question.kind === 'ask_cross_region') this.crossRegionDeclined = true
      if (question.kind === 'ask_non_adjacent') this.nonAdjacentDeclined = true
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
    if (this.state === 'COMPARING' && this.planA && this.planB) {
      const comparison: GuideComparisonView = {
        kind: 'region_vs_neighbor',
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
        case 'NEGOTIATING': return this.questionState?.kind === 'adopt_split' ? '分排方案等待确认' : '需要你确认后继续'
        case 'WAITING': return this.crossRegionDeclined ? '尊重不跨区选择，持续监测中' : '持续监测，条件满足时自动评估'
        case 'SUSPENDED': return this.suspendedReason === 'STALE' ? '数据超龄，等待新快照' : this.suspendedReason === 'STREAM_LOST' ? '实时连接断开，等待重连' : '等待重新绑定'
        case 'LAYOUT_UNSUPPORTED': return this.mappingError ?? '当前座位数据无法规划'
        case 'SEATED': return '全员已坐好，引导已结束'
        case 'ENDED': return this.endedReason === 'ROOM_CLOSED' ? '教室当前不可用' : '本次引导已结束'
      }
    })()
    const memory: GuideMemory = this.prefs.remember
      ? {
          version: 1,
          remember: true,
          region: this.prefs.region,
          regionLevel: this.prefs.regionLevel,
          neighborBothEmpty: this.prefs.neighborBothEmpty,
          goalPriority: this.prefs.goalPriority,
          updatedAt: this.memory.updatedAt,
        }
      : { ...this.memory, remember: false }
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
      },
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
