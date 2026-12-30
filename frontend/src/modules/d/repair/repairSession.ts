/**
 * AG-04～AG-06 报修会话：独立管理报修草稿、确认上报状态机、同键重试与本人进度。
 * 与 SeatPlanAgent 解耦：换座由页面调用 Agent 的避开集合完成，上报/换座是两次独立决定。
 * ctx 仅保存在私有内存中的已发出请求里，不进入 URL、浏览器存储、日志或视图。
 */

import { ApiError, createIdempotencyKey } from '@/api/client'
import { analyzeIssueText, parseIssueText } from './issueParser'
import { limitDescription, sanitizeIssueDescription, validateDraftDescription } from './sanitize'
import {
  MAX_REPAIR_DESCRIPTION_CHARS,
  MAX_REPAIR_INPUT_CHARS,
  PROBLEM_TYPES,
  type AnalysisOutcome,
  type AnalysisSource,
  type BindingValidation,
  type BindingValidator,
  type CreateFeedbackRequest,
  type IssueParserAdapter,
  type MyFeedbackItem,
  type MyFeedbackPage,
  type RepairApiAdapter,
  type RepairBindingSnapshot,
  type RepairIntent,
  type RepairProblemType,
  type SubmissionStatus,
  type TicketStatus,
} from './types'

export type BindingInvalidReason =
  | 'DISCONNECTED'
  | 'STALE'
  | 'LAYOUT_CHANGED'
  | 'ROOM_CLOSED'
  | 'REFRESH'
  | 'REBOUND'

const BINDING_WARNINGS: Record<BindingInvalidReason, string> = {
  DISCONNECTED: '实时连接已断开，请恢复连接后重新点选原故障座位确认报修对象。',
  STALE: '数据已超过 90 秒有效期，请恢复有效快照后重新点选原座确认。',
  LAYOUT_CHANGED: '布局版本已更新，页面已换代，请按新布局重新点选原故障座位确认。',
  ROOM_CLOSED: '教室当前不可用，无法继续上报或换座。',
  REFRESH: '页面已重新获取快照，请重新点选原故障座位确认报修对象。',
  REBOUND: '页面绑定已变化，请重新点选原故障座位确认报修对象。',
}

export interface OpenRepairSeatInput {
  proposalId?: number
  seatKey: string
  cellId: string
  label: string
  pageId: string
  layoutVersion: number
  roomId: string
  date: string
  slot: string
}

export interface RepairSubmissionView {
  status: SubmissionStatus
  errorCode: number | null
  errorMessage: string | null
  traceId: string | null
  ticketNo: string | null
  acceptedAt: number | null
  createdAt: string | null
  ticketStatus: TicketStatus | null
  updatedAt: string | null
  canRetrySame: boolean
  canVerifyUnknown: boolean
  canStartNewAttempt: boolean
  contextExpiresAt: string | null
  verifiedNotFound: boolean
}

export interface RepairTaskView {
  id: string
  proposalId?: number
  originalSeatKey: string
  originalCellId: string
  originalLabel: string
  pageId: string
  layoutVersion: number
  roomId: string
  date: string
  slot: string
  inputText: string
  type: RepairProblemType | null
  description: string
  keepPeers: boolean
  clarification: string | null
  suggestedTypes: RepairProblemType[]
  parserIntent: RepairIntent | null
  parserNotice: string | null
  analysisSource: AnalysisSource | null
  analysisBusy: boolean
  analysisError: string | null
  revision: number
  draftReady: boolean
  draftValidationMessage: string | null
  requiresRebind: boolean
  bindingWarning: string | null
  submission: RepairSubmissionView
  ticket: MyFeedbackItem | null
}

export interface RepairView {
  active: RepairTaskView | null
  hasActiveTask: boolean
  tasksCount: number
  myTickets: MyFeedbackItem[]
  mineLoading: boolean
  mineError: string | null
  mineLoadedAt: number | null
}

type StoredRequest = CreateFeedbackRequest

interface SubmissionState {
  status: SubmissionStatus
  errorCode: number | null
  errorMessage: string | null
  traceId: string | null
  ticketNo: string | null
  acceptedAt: number | null
  createdAt: string | null
  ticketStatus: TicketStatus | null
  updatedAt: string | null
  request: StoredRequest | null
  contextExpiresAt: string | null
  attemptStartedAt: number | null
  knownTicketNosBeforeAttempt: string[]
  verifiedAt: number | null
  verifiedNotFound: boolean
}

interface RepairTask {
  id: string
  proposalId?: number
  originalSeatKey: string
  originalCellId: string
  originalLabel: string
  pageId: string
  layoutVersion: number
  roomId: string
  date: string
  slot: string
  inputText: string
  type: RepairProblemType | null
  description: string
  keepPeers: boolean
  typeTouched: boolean
  descriptionTouched: boolean
  keepPeersTouched: boolean
  clarification: string | null
  clarificationAskedForText: string | null
  suggestedTypes: RepairProblemType[]
  parserIntent: RepairIntent | null
  parserNotice: string | null
  analysisSource: AnalysisSource | null
  analysisBusy: boolean
  analysisError: string | null
  revision: number
  parseSeq: number
  pageEpoch: number
  requiresRebind: boolean
  bindingWarning: string | null
  submission: SubmissionState
}

export interface RepairSessionOptions {
  api: RepairApiAdapter
  analyzer?: (sanitizedText: string) => Promise<AnalysisOutcome>
  adapter?: IssueParserAdapter
  parseTimeoutMs?: number
  now?: () => number
  keyFactory?: (prefix: string) => string
}

export interface RepairActionResult {
  ok: boolean
  reason?: string
}

function initialSubmission(): SubmissionState {
  return {
    status: 'EDITING',
    errorCode: null,
    errorMessage: null,
    traceId: null,
    ticketNo: null,
    acceptedAt: null,
    createdAt: null,
    ticketStatus: null,
    updatedAt: null,
    request: null,
    contextExpiresAt: null,
    attemptStartedAt: null,
    knownTicketNosBeforeAttempt: [],
    verifiedAt: null,
    verifiedNotFound: false,
  }
}

function errorDetails(error: unknown): {
  definiteFailure: boolean
  code: number | null
  traceId: string | null
  text: string
} {
  if (error instanceof ApiError) {
    const traceSuffix = error.traceId ? `（traceId: ${error.traceId}）` : ''
    return {
      definiteFailure: error.status >= 400 && error.status < 500 && error.code > 0,
      code: error.code > 0 ? error.code : null,
      traceId: error.traceId || null,
      text: `${error.message}${traceSuffix}`,
    }
  }
  const message = error instanceof Error && error.message ? error.message : '网络请求未完成'
  return { definiteFailure: false, code: null, traceId: null, text: message }
}

function normalizeMinePage(value: unknown): MyFeedbackPage {
  if (typeof value !== 'object' || value === null || Array.isArray(value)) {
    throw new Error('本人反馈列表格式异常')
  }
  const page = value as Partial<MyFeedbackPage>
  if (!Array.isArray(page.items) || !Number.isInteger(page.page) || !Number.isInteger(page.pageSize) || !Number.isInteger(page.total)) {
    throw new Error('本人反馈列表格式异常')
  }
  const items: MyFeedbackItem[] = []
  for (const raw of page.items as unknown[]) {
    if (typeof raw !== 'object' || raw === null || Array.isArray(raw)) throw new Error('本人反馈列表项格式异常')
    const item = raw as Record<string, unknown>
    if (
      typeof item.ticketNo !== 'string' || !item.ticketNo ||
      typeof item.status !== 'string' || !['PENDING', 'PROCESSING', 'MANUAL_REVIEW', 'REPAIRED', 'CLOSED'].includes(item.status) ||
      typeof item.type !== 'string' || !(PROBLEM_TYPES as readonly string[]).includes(item.type) ||
      typeof item.description !== 'string' ||
      typeof item.createdAt !== 'string' || !Number.isFinite(Date.parse(item.createdAt)) ||
      typeof item.updatedAt !== 'string' || !Number.isFinite(Date.parse(item.updatedAt))
    ) {
      throw new Error('本人反馈列表项字段不符合 IF-E-02 契约')
    }
    items.push({
      ticketNo: item.ticketNo,
      status: item.status as TicketStatus,
      type: item.type as RepairProblemType,
      description: item.description,
      createdAt: item.createdAt,
      updatedAt: item.updatedAt,
    })
  }
  return { items, page: page.page!, pageSize: page.pageSize!, total: page.total! }
}

export class RepairSession {
  private readonly api: RepairApiAdapter
  private readonly analyzer: (sanitizedText: string) => Promise<AnalysisOutcome>
  private readonly now: () => number
  private readonly keyFactory: (prefix: string) => string
  private readonly tasks = new Map<string, RepairTask>()
  private activeTaskId: string | null = null
  private taskSeq = 0
  private myTickets: MyFeedbackItem[] = []
  private mineLoading = false
  private mineError: string | null = null
  private mineLoadedAt: number | null = null

  constructor(options: RepairSessionOptions) {
    this.api = options.api
    this.now = options.now ?? (() => Date.now())
    this.keyFactory = options.keyFactory ?? ((prefix: string) => createIdempotencyKey(prefix))
    this.analyzer = options.analyzer ?? ((text: string) =>
      analyzeIssueText(text, {
        adapter: options.adapter,
        timeoutMs: options.parseTimeoutMs,
      }))
  }

  private activeTask(): RepairTask | null {
    return this.activeTaskId ? this.tasks.get(this.activeTaskId) ?? null : null
  }

  private bindingOf(task: RepairTask): RepairBindingSnapshot {
    return {
      originalSeatKey: task.originalSeatKey,
      originalCellId: task.originalCellId,
      pageId: task.pageId,
      layoutVersion: task.layoutVersion,
      roomId: task.roomId,
      date: task.date,
      slot: task.slot,
      requiresRebind: task.requiresRebind,
    }
  }

  /**
   * 打开或重新核对某个座位的报修草稿。
   * 同一物理座位的未完成草稿在重新点选后沿用并更新页面绑定；不同座位不会自动改写旧草稿目标。
   */
  openForSeat(input: OpenRepairSeatInput): RepairTaskView | null {
    if (!input.seatKey || !input.cellId || !input.pageId || !Number.isInteger(input.layoutVersion) || input.layoutVersion < 1) {
      return null
    }
    const active = this.activeTask()
    // 同座新故障也要新建编辑任务。确认、重试和迟到回执只对应原任务。
    const matches = (candidate: RepairTask) => candidate.originalCellId === input.cellId &&
      candidate.proposalId === input.proposalId
    let task: RepairTask | undefined = active && matches(active) ? active : undefined
    if (!task) {
      for (const candidate of this.tasks.values()) {
        if (matches(candidate)) task = candidate
      }
    }
    // 改选报修目标时，尚未向 E 发出的签发请求必须暂停；已发出的 SENDING/UNKNOWN 不取消，迟到结果只更新原任务。
    if (active && active.id !== task?.id && active.submission.status === 'SIGNING') {
      active.pageEpoch += 1
      active.parseSeq += 1
      active.analysisBusy = false
      active.requiresRebind = true
      active.bindingWarning = '已改选其他报修目标，原草稿首次上报已暂停；如需上报原座请重新点选核对。'
      const paused = active.submission
      paused.status = 'FAILED'
      paused.errorCode = null
      paused.traceId = null
      paused.errorMessage = '已暂停首次上报：已改选其他报修目标，请重新核对原座后再确认。'
      paused.request = null
      paused.contextExpiresAt = null
    }
    if (!task) {
      const id = `repair-${++this.taskSeq}`
      task = {
        id,
        proposalId: input.proposalId,
        originalSeatKey: input.seatKey,
        originalCellId: input.cellId,
        originalLabel: input.label,
        pageId: input.pageId,
        layoutVersion: input.layoutVersion,
        roomId: input.roomId,
        date: input.date,
        slot: input.slot,
        inputText: '',
        type: null,
        description: '',
        keepPeers: false,
        typeTouched: false,
        descriptionTouched: false,
        keepPeersTouched: false,
        clarification: null,
        clarificationAskedForText: null,
        suggestedTypes: [],
        parserIntent: null,
        parserNotice: null,
        analysisSource: null,
        analysisBusy: false,
        analysisError: null,
        revision: 1,
        parseSeq: 0,
        pageEpoch: 0,
        requiresRebind: false,
        bindingWarning: null,
        submission: initialSubmission(),
      }
      this.tasks.set(id, task)
      this.activeTaskId = id
      return this.taskView(task)
    }

    this.activeTaskId = task.id
    const submission = task.submission
    if (submission.status === 'ACCEPTED') return this.taskView(task)

    const bindingChanged =
      task.pageId !== input.pageId ||
      task.originalSeatKey !== input.seatKey ||
      task.layoutVersion !== input.layoutVersion ||
      task.roomId !== input.roomId ||
      task.date !== input.date ||
      task.slot !== input.slot
    if (bindingChanged) {
      if (submission.status === 'SIGNING') {
        task.pageEpoch += 1
        submission.status = 'FAILED'
        submission.errorCode = null
        submission.traceId = null
        submission.errorMessage = '已暂停首次上报：核对期间页面已变化，请重新核对后确认。'
        submission.request = null
        submission.contextExpiresAt = null
      } else if (submission.status === 'EDITING' || submission.status === 'FAILED') {
        submission.status = 'EDITING'
        submission.errorCode = null
        submission.errorMessage = null
        submission.traceId = null
        submission.request = null
        submission.contextExpiresAt = null
        submission.verifiedAt = null
        submission.verifiedNotFound = false
      }
      task.originalSeatKey = input.seatKey
      task.originalCellId = input.cellId
      task.originalLabel = input.label
      task.pageId = input.pageId
      task.layoutVersion = input.layoutVersion
      task.roomId = input.roomId
      task.date = input.date
      task.slot = input.slot
      task.requiresRebind = false
      task.bindingWarning = null
      task.revision += 1
    } else if (task.requiresRebind) {
      // 重新点选同一原座即完成对象确认；实际页面/时效仍由提交前校验把关。
      task.requiresRebind = false
      task.bindingWarning = null
      task.revision += 1
    }
    return this.taskView(task)
  }

  hasActiveTask(): boolean {
    return this.activeTask() !== null
  }

  setInputText(text: string): boolean {
    const task = this.activeTask()
    if (!task || this.isLocked(task)) return false
    const next = limitDescription(typeof text === 'string' ? text : '', MAX_REPAIR_INPUT_CHARS)
    if (next === task.inputText) return false
    task.inputText = next
    task.parseSeq += 1
    task.analysisBusy = false
    task.analysisError = null
    task.analysisSource = null
    task.revision += 1
    return true
  }

  private isLocked(task: RepairTask): boolean {
    return ['SIGNING', 'SENDING', 'ACCEPTED', 'UNKNOWN'].includes(task.submission.status)
  }

  /** AG-04：调用可替换语义整理；迟到的识别结果不会覆盖用户已修改的字段或新输入。 */
  async analyzeInput(): Promise<AnalysisOutcome | null> {
    const task = this.activeTask()
    if (!task || this.isLocked(task)) return null
    const text = task.inputText.trim()
    if (!text) {
      task.analysisError = '请先描述现场问题，例如“椅背断了，另外两个人尽量别动”。'
      return null
    }
    const seq = ++task.parseSeq
    task.analysisBusy = true
    task.analysisError = null
    let outcome: AnalysisOutcome
    try {
      outcome = await this.analyzer(sanitizeIssueDescription(text))
    } catch {
      outcome = {
        understanding: parseIssueText(text),
        usedFallback: true,
        notice: '智能整理暂不可用，已回退到本地规则；请核对分类与描述，也可直接手动修改。',
        source: 'FALLBACK_RULE',
      }
    }
    if (seq !== task.parseSeq || this.tasks.get(task.id) !== task) return null
    task.analysisBusy = false
    task.analysisSource = outcome.source
    const understanding = outcome.understanding

    const sameText = task.clarificationAskedForText === text
    let changed = false
    if (!task.typeTouched && task.type !== understanding.type) {
      task.type = understanding.type
      changed = true
    }
    if (!task.descriptionTouched) {
      const nextDescription = limitDescription(
        sanitizeIssueDescription(understanding.description),
        MAX_REPAIR_DESCRIPTION_CHARS,
      )
      if (task.description !== nextDescription) {
        task.description = nextDescription
        changed = true
      }
    }
    if (!task.keepPeersTouched && task.keepPeers !== understanding.keepPeers) {
      task.keepPeers = understanding.keepPeers
      changed = true
    }
    task.suggestedTypes = [...understanding.suggestedTypes]
    task.parserIntent = understanding.intent

    if (understanding.clarification) {
      if (sameText) {
        task.clarification = null
        task.parserNotice = '已提示过该描述的问题分类；请直接手选分类、补充具体事实，或只换座。'
      } else {
        task.clarification = understanding.clarification
        task.clarificationAskedForText = text
        task.parserNotice = outcome.notice
        changed = true
      }
    } else {
      task.clarification = null
      task.parserNotice = outcome.notice ?? this.intentNotice(understanding.intent)
    }
    if (changed) task.revision += 1
    return outcome
  }

  private intentNotice(intent: RepairIntent): string | null {
    if (intent === 'PREFERENCE_ONLY') return '这条描述属于偏好调整，无需上报；可直接“只换座”或撤销避开。'
    if (intent === 'NO_REPAIR') return '已按“无需上报”处理，不会创建工单；如不需要换座可直接关闭。'
    if (intent === 'CREATE_DRAFT') return '已整理为报修草稿，请核对分类和描述；确认前不会上报。'
    return null
  }

  selectType(type: RepairProblemType | null): boolean {
    const task = this.activeTask()
    if (!task || this.isLocked(task)) return false
    if (type !== null && !(PROBLEM_TYPES as readonly string[]).includes(type)) return false
    if (task.type === type) {
      if (type !== null) {
        task.typeTouched = true
        task.clarification = null
      }
      return false
    }
    task.type = type
    task.typeTouched = true
    task.clarification = null
    task.parserNotice = null
    task.revision += 1
    return true
  }

  setDescription(description: string): boolean {
    const task = this.activeTask()
    if (!task || this.isLocked(task)) return false
    const next = limitDescription(typeof description === 'string' ? description : '', MAX_REPAIR_DESCRIPTION_CHARS)
    const contentChanged = next !== task.description
    const touchedChanged = !task.descriptionTouched
    task.descriptionTouched = true
    if (!contentChanged && !touchedChanged) return false
    task.description = next
    task.revision += 1
    return true
  }

  setKeepPeers(enabled: boolean): boolean {
    const task = this.activeTask()
    if (!task || this.isLocked(task)) return false
    if (task.keepPeers === enabled && task.keepPeersTouched) return false
    task.keepPeers = enabled
    task.keepPeersTouched = true
    task.revision += 1
    return true
  }

  discardActiveTask(): boolean {
    const task = this.activeTask()
    if (!task) return false
    if (['SIGNING', 'SENDING', 'ACCEPTED', 'UNKNOWN'].includes(task.submission.status)) {
      return false
    }
    this.tasks.delete(task.id)
    this.activeTaskId = null
    return true
  }

  private checkBinding(task: RepairTask, validateBinding: BindingValidator): { ok: true } | { ok: false; reason: string } {
    if (task.requiresRebind) {
      return { ok: false, reason: task.bindingWarning ?? '请重新点选原故障座位确认报修对象。' }
    }
    let result: BindingValidation
    try {
      result = validateBinding(this.bindingOf(task))
    } catch {
      return { ok: false, reason: '页面状态校验异常，请刷新后重新核对原座。' }
    }
    if (!result.pageValid) {
      return {
        ok: false,
        reason: result.pageInvalidReason ?? '当前页面或数据状态不允许上报，请重新核对原座。',
      }
    }
    if (!result.eligible) {
      return {
        ok: false,
        reason: result.eligibilityReason ?? '原座当前不是已确认空闲且未受限的可推荐座位，仅可避开或换座。',
      }
    }
    return { ok: true }
  }

  private blockConfirm(task: RepairTask, reason: string): RepairActionResult {
    const submission = task.submission
    submission.status = 'FAILED'
    submission.errorCode = null
    submission.traceId = null
    submission.errorMessage = `未提交：${reason}`
    submission.request = null
    submission.contextExpiresAt = null
    return { ok: false, reason }
  }

  /**
   * 确认并上报（AG-06）：D 签发独立上下文 → 发送前再次复核页面/目标/草稿 → E 建单。
   * 网络超时等结果不明时进入 UNKNOWN，保留原请求和幂等键，不另起新单。
   */
  async confirmAndReport(
    validateBinding: BindingValidator,
    now = this.now(),
  ): Promise<RepairActionResult> {
    const task = this.activeTask()
    if (!task) return { ok: false, reason: 'NO_DRAFT' }
    const submission = task.submission
    if (submission.status === 'SIGNING' || submission.status === 'SENDING') {
      return { ok: false, reason: 'IN_FLIGHT' }
    }
    if (submission.status === 'ACCEPTED') return { ok: false, reason: 'ALREADY_ACCEPTED' }
    if (submission.status === 'UNKNOWN') return { ok: false, reason: 'UNKNOWN_PENDING_VERIFICATION' }
    if (task.analysisBusy) return { ok: false, reason: 'ANALYZING' }

    const cleaned = limitDescription(
      sanitizeIssueDescription(task.description).trim(),
      MAX_REPAIR_DESCRIPTION_CHARS,
    )
    if (cleaned !== task.description) {
      task.description = cleaned
      task.descriptionTouched = true
      task.revision += 1
    }
    if (!task.type) {
      return this.blockConfirm(task, '请选择问题分类，或先补充描述并点击“识别并整理”。')
    }
    const draftError = validateDraftDescription(task.description)
    if (draftError) return this.blockConfirm(task, draftError)
    const beforeSign = this.checkBinding(task, validateBinding)
    if (!beforeSign.ok) return this.blockConfirm(task, beforeSign.reason)

    const epoch = task.pageEpoch
    const revisionAtStart = task.revision
    const typeAtStart = task.type
    const descriptionAtStart = task.description
    const contextIdempotencyKey = this.keyFactory('ctx')
    const createIdempotencyKey = this.keyFactory('fb')

    submission.status = 'SIGNING'
    submission.errorCode = null
    submission.errorMessage = null
    submission.traceId = null
    submission.ticketNo = null
    submission.acceptedAt = null
    submission.createdAt = null
    submission.ticketStatus = null
    submission.updatedAt = null
    submission.request = null
    submission.contextExpiresAt = null
    submission.attemptStartedAt = null
    submission.knownTicketNosBeforeAttempt = []
    submission.verifiedAt = null
    submission.verifiedNotFound = false

    let contextResult: { ctx: string; expiresAt: string }
    try {
      contextResult = await this.api.issueContext({
        pageId: task.pageId,
        roomId: task.roomId,
        date: task.date,
        slot: task.slot,
        layoutVersion: task.layoutVersion,
        seatKey: task.originalSeatKey,
        idempotencyKey: contextIdempotencyKey,
      })
    } catch (error) {
      if (this.tasks.get(task.id) === task && task.pageEpoch === epoch && submission.status === 'SIGNING') {
        const info = errorDetails(error)
        submission.status = 'FAILED'
        submission.errorCode = info.code
        submission.traceId = info.traceId
        submission.errorMessage = `签发反馈上下文失败，未向 E 提交：${info.text}`
      }
      return { ok: false, reason: 'CONTEXT_FAILED' }
    }
    if (this.tasks.get(task.id) !== task || task.pageEpoch !== epoch || submission.status !== 'SIGNING') {
      return { ok: false, reason: 'PAGE_CHANGED' }
    }
    const expiresAtMs = typeof contextResult?.expiresAt === 'string' ? Date.parse(contextResult.expiresAt) : Number.NaN
    const contextValid =
      typeof contextResult?.ctx === 'string' &&
      contextResult.ctx.length > 0 &&
      contextResult.ctx.length <= 4096 &&
      Number.isFinite(expiresAtMs) &&
      expiresAtMs > now
    if (!contextValid) {
      submission.status = 'FAILED'
      submission.errorCode = null
      submission.traceId = null
      submission.errorMessage = 'D 返回的反馈上下文无效或已过期，已暂停上报，未向 E 提交。'
      submission.request = null
      submission.contextExpiresAt = null
      return { ok: false, reason: 'INVALID_CONTEXT' }
    }
    if (
      task.revision !== revisionAtStart ||
      task.type !== typeAtStart ||
      task.description !== descriptionAtStart
    ) {
      submission.status = 'FAILED'
      submission.errorCode = null
      submission.traceId = null
      submission.errorMessage = '核对期间草稿已变化，已暂停上报，请重新核对后再确认。'
      submission.request = null
      submission.contextExpiresAt = null
      return { ok: false, reason: 'DRAFT_CHANGED' }
    }
    const beforeSend = this.checkBinding(task, validateBinding)
    if (!beforeSend.ok) {
      submission.status = 'FAILED'
      submission.errorCode = null
      submission.traceId = null
      submission.errorMessage = `已暂停首次上报：${beforeSend.reason}`
      submission.request = null
      submission.contextExpiresAt = null
      return { ok: false, reason: 'BINDING_CHANGED' }
    }

    submission.contextExpiresAt = contextResult.expiresAt
    submission.attemptStartedAt = now
    submission.knownTicketNosBeforeAttempt = this.myTickets.map((ticket) => ticket.ticketNo)
    const request: StoredRequest = {
      ctx: contextResult.ctx,
      type: typeAtStart,
      description: descriptionAtStart,
      idempotencyKey: createIdempotencyKey,
    }
    const ok = await this.sendTaskRequest(task, request)
    const finalStatus: string = submission.status
    return { ok, reason: ok ? undefined : finalStatus === 'UNKNOWN' ? 'UNKNOWN' : 'FAILED' }
  }

  private async sendTaskRequest(task: RepairTask, request: StoredRequest): Promise<boolean> {
    const submission = task.submission
    submission.status = 'SENDING'
    submission.request = request
    submission.errorCode = null
    submission.errorMessage = null
    submission.traceId = null
    submission.verifiedAt = null
    submission.verifiedNotFound = false
    try {
      const receipt = await this.api.createFeedback({
        ctx: request.ctx,
        type: request.type,
        description: request.description,
        idempotencyKey: request.idempotencyKey,
      })
      const validReceipt =
        typeof receipt?.ticketNo === 'string' &&
        receipt.ticketNo.length > 0 &&
        receipt.ticketNo.length <= 64 &&
        receipt.status === 'PENDING' &&
        typeof receipt.createdAt === 'string' &&
        Number.isFinite(Date.parse(receipt.createdAt))
      if (!validReceipt) {
        submission.status = 'UNKNOWN'
        submission.errorCode = null
        submission.traceId = null
        submission.errorMessage = 'E 返回结果格式异常，提交结果待核实；请先核实本人工单，必要时重试同一请求。'
        return false
      }
      const acceptedAt = this.now()
      submission.status = 'ACCEPTED'
      submission.ticketNo = receipt.ticketNo
      submission.ticketStatus = 'PENDING'
      submission.createdAt = receipt.createdAt
      submission.acceptedAt = acceptedAt
      submission.updatedAt = receipt.createdAt
      submission.errorCode = null
      submission.errorMessage = null
      submission.traceId = null
      submission.request = null
      submission.contextExpiresAt = null
      submission.verifiedAt = null
      submission.verifiedNotFound = false
      this.upsertMyTicket({
        ticketNo: receipt.ticketNo,
        status: 'PENDING',
        type: request.type,
        description: request.description,
        createdAt: receipt.createdAt,
        updatedAt: receipt.createdAt,
      })
      return true
    } catch (error) {
      const info = errorDetails(error)
      if (info.definiteFailure) {
        submission.status = 'FAILED'
        submission.errorCode = info.code
        submission.traceId = info.traceId
        submission.errorMessage = info.text
        submission.request = null
        submission.contextExpiresAt = null
        submission.verifiedAt = null
        submission.verifiedNotFound = false
      } else {
        // 结果不明时保留原请求与幂等键，后续只能核实或重试同一请求，不另起新单。
        submission.status = 'UNKNOWN'
        submission.errorCode = info.code
        submission.traceId = info.traceId
        submission.errorMessage = '提交结果待核实：请求超时或网络中断。请先核实本人工单；如未查到，可重试同一请求，不会重复建单。'
      }
      return false
    }
  }

  /** 对已发出的同一请求做幂等重试：同一身份、同一建单幂等键、同一 ctx/分类/描述。 */
  async retryUnknown(): Promise<RepairActionResult> {
    const task = this.activeTask()
    if (!task) return { ok: false, reason: 'NO_DRAFT' }
    const submission = task.submission
    if (submission.status !== 'UNKNOWN' || !submission.request) {
      return { ok: false, reason: 'NOT_UNKNOWN' }
    }
    const ok = await this.sendTaskRequest(task, submission.request)
    return { ok, reason: ok ? undefined : submission.status === 'UNKNOWN' ? 'UNKNOWN' : 'FAILED' }
  }

  private matchUnknownTask(task: RepairTask): MyFeedbackItem | null {
    const request = task.submission.request
    if (!request) return null
    const startedAt = task.submission.attemptStartedAt ?? 0
    const known = new Set(task.submission.knownTicketNosBeforeAttempt)
    return (
      this.myTickets.find((ticket) =>
        !known.has(ticket.ticketNo) &&
        ticket.type === request.type &&
        ticket.description === request.description &&
        Date.parse(ticket.createdAt) >= startedAt - 2000,
      ) ?? null
    )
  }

  private acceptMatched(task: RepairTask, matched: MyFeedbackItem): void {
    task.submission.status = 'ACCEPTED'
    task.submission.ticketNo = matched.ticketNo
    task.submission.ticketStatus = matched.status
    task.submission.createdAt = matched.createdAt
    task.submission.updatedAt = matched.updatedAt
    task.submission.acceptedAt = Date.parse(matched.createdAt)
    task.submission.errorCode = null
    task.submission.errorMessage = null
    task.submission.traceId = null
    task.submission.request = null
    task.submission.contextExpiresAt = null
    task.submission.verifiedAt = this.now()
    task.submission.verifiedNotFound = false
  }

  private reconcileUnknownTasks(): void {
    for (const task of this.tasks.values()) {
      if (task.submission.status !== 'UNKNOWN') continue
      const matched = this.matchUnknownTask(task)
      if (matched) this.acceptMatched(task, matched)
    }
  }

  /** 结果不明时先查本人记录；找到对应工单即收口为已受理，未找到保持待核实。 */
  async verifyUnknown(now = this.now()): Promise<MyFeedbackItem | null> {
    const task = this.activeTask()
    if (!task || task.submission.status !== 'UNKNOWN') return null
    await this.refreshMine()
    const currentStatus: string = task.submission.status
    if (currentStatus === 'ACCEPTED') {
      return task.submission.ticketNo
        ? this.myTickets.find((ticket) => ticket.ticketNo === task.submission.ticketNo) ?? null
        : null
    }
    if (!this.mineError) {
      task.submission.verifiedAt = now
      task.submission.verifiedNotFound = true
    }
    return null
  }

  private upsertMyTicket(ticket: MyFeedbackItem): void {
    const others = this.myTickets.filter((item) => item.ticketNo !== ticket.ticketNo)
    this.myTickets = [ticket, ...others].sort(
      (a, b) => Date.parse(b.createdAt) - Date.parse(a.createdAt) || b.ticketNo.localeCompare(a.ticketNo),
    )
  }

  /** IF-E-02：仅按当前模拟学生读取本人反馈，按页取回；工单进度只读取 E，不改变 D 可用性。 */
  async refreshMine(): Promise<MyFeedbackPage | null> {
    this.mineLoading = true
    this.mineError = null
    try {
      const page = normalizeMinePage(await this.api.fetchMine({ page: 1, pageSize: 100 }))
      this.myTickets = page.items
      this.mineLoadedAt = this.now()
      for (const task of this.tasks.values()) {
        if (!task.submission.ticketNo) continue
        const found = page.items.find((ticket) => ticket.ticketNo === task.submission.ticketNo)
        if (found) {
          task.submission.ticketStatus = found.status
          task.submission.updatedAt = found.updatedAt
        }
      }
      this.reconcileUnknownTasks()
      return page
    } catch (error) {
      const info = errorDetails(error)
      this.mineError = `读取本人工单进度失败：${info.text}`
      return null
    } finally {
      this.mineLoading = false
    }
  }

  /**
   * 页面断流、超龄、换版、闭室或重取快照时：未发出的草稿/上下文暂停并要求重新点选确认；
   * 已发出（SENDING/UNKNOWN）的请求保留原请求与幂等键，不自动改报新座；迟到结果只更新原任务。
   */
  invalidatePageBinding(reason: BindingInvalidReason): void {
    const warning = BINDING_WARNINGS[reason]
    for (const task of this.tasks.values()) {
      if (task.submission.status === 'ACCEPTED') continue
      task.pageEpoch += 1
      task.parseSeq += 1
      task.analysisBusy = false
      task.requiresRebind = true
      task.bindingWarning = warning
      const submission = task.submission
      if (submission.status === 'SIGNING') {
        submission.status = 'FAILED'
        submission.errorCode = null
        submission.traceId = null
        submission.errorMessage = `已暂停首次上报：${warning}`
        submission.request = null
        submission.contextExpiresAt = null
      } else if (submission.status === 'EDITING' || submission.status === 'FAILED') {
        submission.request = null
        submission.contextExpiresAt = null
        if (submission.status === 'EDITING') {
          submission.errorCode = null
          submission.errorMessage = null
          submission.traceId = null
        }
      }
    }
  }

  private taskView(task: RepairTask): RepairTaskView {
    const submission = task.submission
    const ticket = submission.ticketNo
      ? this.myTickets.find((item) => item.ticketNo === submission.ticketNo) ?? null
      : null
    const draftValidationMessage = !task.type
      ? '请选择问题分类，或先输入描述并点击“识别并整理”'
      : validateDraftDescription(task.description)
    const draftReady = task.type !== null && draftValidationMessage === null
    return {
      id: task.id,
      proposalId: task.proposalId,
      originalSeatKey: task.originalSeatKey,
      originalCellId: task.originalCellId,
      originalLabel: task.originalLabel,
      pageId: task.pageId,
      layoutVersion: task.layoutVersion,
      roomId: task.roomId,
      date: task.date,
      slot: task.slot,
      inputText: task.inputText,
      type: task.type,
      description: task.description,
      keepPeers: task.keepPeers,
      clarification: task.clarification,
      suggestedTypes: [...task.suggestedTypes],
      parserIntent: task.parserIntent,
      parserNotice: task.parserNotice,
      analysisSource: task.analysisSource,
      analysisBusy: task.analysisBusy,
      analysisError: task.analysisError,
      revision: task.revision,
      draftReady,
      draftValidationMessage,
      requiresRebind: task.requiresRebind,
      bindingWarning: task.bindingWarning,
      submission: {
        status: submission.status,
        errorCode: submission.errorCode,
        errorMessage: submission.errorMessage,
        traceId: submission.traceId,
        ticketNo: submission.ticketNo,
        acceptedAt: submission.acceptedAt,
        createdAt: submission.createdAt,
        ticketStatus: ticket?.status ?? submission.ticketStatus,
        updatedAt: ticket?.updatedAt ?? submission.updatedAt,
        canRetrySame: submission.status === 'UNKNOWN' && submission.request !== null,
        canVerifyUnknown: submission.status === 'UNKNOWN',
        canStartNewAttempt: (submission.status === 'EDITING' || submission.status === 'FAILED') &&
          draftReady && !task.requiresRebind,
        contextExpiresAt: submission.contextExpiresAt,
        verifiedNotFound: submission.verifiedNotFound,
      },
      ticket,
    }
  }

  getView(): RepairView {
    const active = this.activeTask()
    return {
      active: active ? this.taskView(active) : null,
      hasActiveTask: active !== null,
      tasksCount: this.tasks.size,
      myTickets: this.myTickets.map((ticket) => ({ ...ticket })),
      mineLoading: this.mineLoading,
      mineError: this.mineError,
      mineLoadedAt: this.mineLoadedAt,
    }
  }
}
