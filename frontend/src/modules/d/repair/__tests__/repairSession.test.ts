import { describe, expect, it, vi } from 'vitest'
import { ApiError } from '@/api/client'
import { parseIssueText } from '../issueParser'
import { canStartIssueAnalysis, isSeatIssueDescription } from '../assistantEntry'
import { RepairSession, type OpenRepairSeatInput } from '../repairSession'
import {
  MAX_REPAIR_DESCRIPTION_CHARS,
  type AnalysisOutcome,
  type BindingValidation,
  type CreateFeedbackRequest,
  type IssueContextRequest,
  type MyFeedbackItem,
  type MyFeedbackPage,
  type RepairApiAdapter,
  type RepairBindingSnapshot,
  type RepairProblemType,
  type TicketStatus,
} from '../types'

const NOW = Date.parse('2026-12-28T02:00:00.000Z')
const iso = (ms: number) => new Date(ms).toISOString()
const TICKET = 'FB-20261228-ABCDEF0123456789'
const CTX_SECRET = 'v1.sim.secret-ctx-value'

const SEAT_A: OpenRepairSeatInput = {
  seatKey: 'k_615',
  cellId: '6-15',
  label: '中区·右列 · 原故障座',
  pageId: 'pg_1',
  layoutVersion: 1,
  roomId: 'B2-B204',
  date: '2026-12-28',
  slot: 'S3',
}
const SEAT_B: OpenRepairSeatInput = {
  seatKey: 'k_614',
  cellId: '6-14',
  label: '中区·右列 · 原故障座 B',
  pageId: 'pg_1',
  layoutVersion: 1,
  roomId: 'B2-B204',
  date: '2026-12-28',
  slot: 'S3',
}

const OK_VALIDATION: BindingValidation = { pageValid: true, eligible: true }
const okValidator = () => OK_VALIDATION

function deferred<T>() {
  let resolve!: (value: T) => void
  let reject!: (reason?: unknown) => void
  const promise = new Promise<T>((res, rej) => {
    resolve = res
    reject = rej
  })
  return { promise, resolve, reject }
}

async function flush(times = 4): Promise<void> {
  for (let index = 0; index < times; index += 1) await Promise.resolve()
}

function makeApi(overrides: Partial<RepairApiAdapter> = {}) {
  const issueContext = vi.fn(async (_input: IssueContextRequest) => ({
    ctx: CTX_SECRET,
    expiresAt: iso(NOW + 10 * 60_000),
  }))
  const createFeedback = vi.fn(async (_input: CreateFeedbackRequest) => ({
    ticketNo: TICKET,
    status: 'PENDING' as const,
    createdAt: iso(NOW),
  }))
  const fetchMine = vi.fn(
    async (_query: { page: number; pageSize: number; status?: TicketStatus }) => ({
      items: [] as MyFeedbackItem[],
      page: 1,
      pageSize: 100,
      total: 0,
    }),
  )
  const api: RepairApiAdapter = {
    issueContext: overrides.issueContext ?? issueContext,
    createFeedback: overrides.createFeedback ?? createFeedback,
    fetchMine: overrides.fetchMine ?? fetchMine,
  }
  return {
    api,
    issueContext: (overrides.issueContext ?? issueContext) as unknown as typeof issueContext,
    createFeedback: (overrides.createFeedback ??
      createFeedback) as unknown as typeof createFeedback,
    fetchMine: (overrides.fetchMine ?? fetchMine) as unknown as typeof fetchMine,
  }
}

function makeSession(overrides: Partial<RepairApiAdapter> = {}) {
  const clock = { now: NOW }
  const keyCounters = { ctx: 0, fb: 0 }
  const parts = makeApi(overrides)
  const session = new RepairSession({
    api: parts.api,
    now: () => clock.now,
    keyFactory: prefix => `${prefix}-key-${++keyCounters[prefix === 'ctx' ? 'ctx' : 'fb']}`,
  })
  return { session, clock, ...parts }
}

function readyDraft(
  session: RepairSession,
  seat = SEAT_A,
  type: RepairProblemType = 'DAMAGED',
  description = '椅背断裂，请检修',
) {
  session.openForSeat(seat)
  session.selectType(type)
  session.setDescription(description)
}

function personalTicket(overrides: Partial<MyFeedbackItem> = {}): MyFeedbackItem {
  return {
    ticketNo: TICKET,
    status: 'PENDING',
    type: 'DAMAGED',
    description: '椅背断裂，请检修',
    createdAt: iso(NOW),
    updatedAt: iso(NOW),
    ...overrides,
  }
}

describe('选座与报修共用入口', () => {
  it.each(['椅背断了', '我的桌板松了，其他人别动', '灯不亮', '图上是空的，现场已经有人'])(
    '现场问题先核对草稿 %s', text => expect(isSeatIssueDescription(text)).toBe(true),
  )

  it.each(['四个人靠右', '椅子没有坏', '椅背断了，先不报修', '只换座，椅背断了',
    '如果换到左边', '插座有人在用', '右边插座松了，帮我报修', '椅背断了，帮我换座并报修'])(
    '普通偏好、否定和已有专用命令保留原处理 %s', text => expect(isSeatIssueDescription(text)).toBe(false),
  )

  it('原座再次打开不覆盖已编辑的描述，重新点选另一座才新建草稿', () => {
    const { session } = makeSession()
    expect(canStartIssueAnalysis(session.openForSeat(SEAT_A)!)).toBe(true)
    session.setDescription('原座椅背问题，已核对')
    expect(canStartIssueAnalysis(session.openForSeat(SEAT_A)!)).toBe(false)
    expect(canStartIssueAnalysis(session.openForSeat(SEAT_B)!)).toBe(true)
    expect(session.openForSeat(SEAT_A)?.description).toBe('原座椅背问题，已核对')
    expect(canStartIssueAnalysis(session.openForSeat({ ...SEAT_A, proposalId: 42 })!)).toBe(false)
  })

  it('页面过期后不自动继承故障位置', () => {
    const { session } = makeSession()
    session.openForSeat(SEAT_A)
    session.invalidatePageBinding('STALE')
    expect(canStartIssueAnalysis(session.getView().active!)).toBe(false)
  })
})

describe('AG-06 报修会话：草稿、绑定与原座复用', () => {
  it('拒绝非法打开参数；同一原座复用草稿，不同座位另存任务，不自动改报新座', () => {
    const { session, issueContext, createFeedback, fetchMine } = makeSession()
    expect(session.openForSeat({ ...SEAT_A, seatKey: '' })).toBeNull()
    expect(session.openForSeat({ ...SEAT_A, cellId: '' })).toBeNull()
    expect(session.openForSeat({ ...SEAT_A, pageId: '' })).toBeNull()
    expect(session.openForSeat({ ...SEAT_A, layoutVersion: 0 })).toBeNull()
    expect(session.openForSeat({ ...SEAT_A, layoutVersion: 1.5 })).toBeNull()
    expect(session.hasActiveTask()).toBe(false)

    const first = session.openForSeat(SEAT_A)!
    expect(first).toMatchObject({
      id: 'repair-1',
      originalCellId: '6-15',
      originalLabel: SEAT_A.label,
    })
    session.setInputText('椅背断了')
    session.selectType('DAMAGED')
    session.setDescription('椅背断裂，请检修')
    const revision = session.getView().active!.revision

    const reopened = session.openForSeat({
      ...SEAT_A,
      pageId: 'pg_2',
      seatKey: 'k_615_new',
      label: '新页原座',
    })!
    expect(reopened).toMatchObject({
      id: 'repair-1',
      pageId: 'pg_2',
      originalSeatKey: 'k_615_new',
      originalLabel: '新页原座',
      inputText: '椅背断了',
      type: 'DAMAGED',
      description: '椅背断裂，请检修',
    })
    expect(reopened.revision).toBe(revision + 1)

    const second = session.openForSeat(SEAT_B)!
    expect(second.id).toBe('repair-2')
    expect(second.originalCellId).toBe('6-14')
    expect(second.description).toBe('')
    expect(session.getView()).toMatchObject({ tasksCount: 2, hasActiveTask: true })
    const view = session.getView()
    expect(view.active?.id).toBe('repair-2')

    const back = session.openForSeat({ ...SEAT_A, pageId: 'pg_2', seatKey: 'k_615_new' })!
    expect(back.id).toBe('repair-1')
    expect(back.originalLabel).toBe('新页原座')
    expect(issueContext).not.toHaveBeenCalled()
    expect(createFeedback).not.toHaveBeenCalled()
    expect(fetchMine).not.toHaveBeenCalled()
  })

  it('输入、分类、描述与保留同伴偏好可手动修改并正确标脏；不点击确认零请求零建单', () => {
    const { session, issueContext, createFeedback } = makeSession()
    const opened = session.openForSeat(SEAT_A)!
    expect(opened.draftReady).toBe(false)
    expect(opened.draftValidationMessage).toContain('请选择问题分类')

    expect(session.setInputText('椅背断了')).toBe(true)
    expect(session.setInputText('椅背断了')).toBe(false)
    expect(session.setInputText('字'.repeat(600))).toBe(true)
    expect([...session.getView().active!.inputText].length).toBe(500)
    expect(session.setInputText('椅背断了')).toBe(true)

    expect(session.selectType('OTHER' as RepairProblemType)).toBe(false)
    expect(session.selectType('DAMAGED')).toBe(true)
    expect(session.selectType('DAMAGED')).toBe(false)
    expect(session.getView().active!.type).toBe('DAMAGED')

    expect(session.setDescription('椅背断裂')).toBe(true)
    expect(session.setDescription('椅背断裂')).toBe(false)
    expect(session.setDescription('')).toBe(true)
    expect(session.getView().active!.draftReady).toBe(false)
    expect(session.getView().active!.draftValidationMessage).toBe('请填写问题描述')
    expect(session.setDescription('字'.repeat(MAX_REPAIR_DESCRIPTION_CHARS + 30))).toBe(true)
    expect([...session.getView().active!.description].length).toBe(MAX_REPAIR_DESCRIPTION_CHARS)

    expect(session.setKeepPeers(false)).toBe(true)
    expect(session.setKeepPeers(false)).toBe(false)
    expect(session.setKeepPeers(true)).toBe(true)
    expect(session.getView().active!.keepPeers).toBe(true)

    expect(session.selectType(null)).toBe(true)
    expect(session.selectType(null)).toBe(false)
    expect(session.getView().active!.draftReady).toBe(false)
    expect(session.discardActiveTask()).toBe(true)
    expect(session.getView().active).toBeNull()
    expect(session.getView().tasksCount).toBe(0)
    expect(session.discardActiveTask()).toBe(false)
    expect(issueContext).not.toHaveBeenCalled()
    expect(createFeedback).not.toHaveBeenCalled()
  })
})

describe('R-T01 / AG-04 草稿语义整理与迟到结果保护', () => {
  it('默认规则整理直接生成可编辑草稿，保留同伴偏好但不写进工单描述', async () => {
    const { session } = makeSession()
    session.openForSeat(SEAT_A)
    session.setInputText('椅背断了，另外两个人尽量别动')
    const before = session.getView().active!.revision
    const outcome = await session.analyzeInput()
    expect(outcome?.understanding).toMatchObject({
      intent: 'CREATE_DRAFT',
      type: 'DAMAGED',
      description: '椅背断裂，请检修',
      keepPeers: true,
    })
    const view = session.getView().active!
    expect(view).toMatchObject({
      type: 'DAMAGED',
      description: '椅背断裂，请检修',
      keepPeers: true,
      parserIntent: 'CREATE_DRAFT',
      parserNotice: '已整理为报修草稿，请核对分类和描述；确认前不会上报。',
      clarification: null,
      analysisBusy: false,
      analysisError: null,
      draftReady: true,
    })
    expect(view.description).not.toContain('同伴')
    expect(view.revision).toBe(before + 1)
  })

  it('模型结果迟到时不得覆盖学生已手动修改的分类、描述与偏好', async () => {
    const pending = deferred<AnalysisOutcome>()
    const customParts = makeApi()
    const keyCounters = { ctx: 0, fb: 0 }
    const clock = { now: NOW }
    const custom = new RepairSession({
      api: customParts.api,
      now: () => clock.now,
      keyFactory: prefix => `${prefix}-key-${++keyCounters[prefix === 'ctx' ? 'ctx' : 'fb']}`,
      analyzer: () => pending.promise,
    })
    custom.openForSeat(SEAT_A)
    custom.setInputText('椅背断了')
    const promise = custom.analyzeInput()
    expect(custom.getView().active!.analysisBusy).toBe(true)
    custom.selectType('FACILITY')
    custom.setDescription('插座不通电')
    custom.setKeepPeers(false)
    const revision = custom.getView().active!.revision
    pending.resolve({
      understanding: parseIssueText('椅背断了，另外两个人尽量别动'),
      usedFallback: false,
      notice: null,
      source: 'ADAPTER',
    })
    const outcome = await promise
    expect(outcome?.understanding.type).toBe('DAMAGED')
    const view = custom.getView().active!
    expect(view.type).toBe('FACILITY')
    expect(view.description).toBe('插座不通电')
    expect(view.keepPeers).toBe(false)
    expect(view.revision).toBe(revision)
    expect(view.analysisBusy).toBe(false)
  })

  it('输入变化或草稿被放弃后，迟到的识别结果直接丢弃', async () => {
    const pending = deferred<AnalysisOutcome>()
    const api = makeApi()
    const session = new RepairSession({
      api: api.api,
      now: () => NOW,
      keyFactory: prefix => `${prefix}-key-1`,
      analyzer: () => pending.promise,
    })
    session.openForSeat(SEAT_A)
    session.setInputText('椅背断了')
    const first = session.analyzeInput()
    session.setInputText('插座不通电')
    expect(session.getView().active!.analysisBusy).toBe(false)
    pending.resolve({
      understanding: parseIssueText('椅背断了'),
      usedFallback: false,
      notice: null,
      source: 'ADAPTER',
    })
    expect(await first).toBeNull()
    expect(session.getView().active).toMatchObject({
      type: null,
      description: '',
      inputText: '插座不通电',
    })

    const secondPending = deferred<AnalysisOutcome>()
    const session2 = new RepairSession({
      api: api.api,
      now: () => NOW,
      keyFactory: prefix => `${prefix}-key-1`,
      analyzer: () => secondPending.promise,
    })
    session2.openForSeat(SEAT_A)
    session2.setInputText('椅背断了')
    const second = session2.analyzeInput()
    expect(session2.discardActiveTask()).toBe(true)
    secondPending.resolve({
      understanding: parseIssueText('椅背断了'),
      usedFallback: false,
      notice: null,
      source: 'ADAPTER',
    })
    expect(await second).toBeNull()
    expect(session2.getView().active).toBeNull()
  })

  it('空输入给出提示；识别器抛错时回退本地规则并标记回退提示', async () => {
    const parts = makeApi()
    const session = new RepairSession({
      api: parts.api,
      now: () => NOW,
      keyFactory: prefix => `${prefix}-key-1`,
      analyzer: async () => {
        throw new Error('analyzer down')
      },
    })
    session.openForSeat(SEAT_A)
    expect(await session.analyzeInput()).toBeNull()
    expect(session.getView().active!.analysisError).toContain('请先描述现场问题')
    session.setInputText('椅背断了')
    const outcome = await session.analyzeInput()
    expect(outcome).toMatchObject({ usedFallback: true, source: 'FALLBACK_RULE' })
    expect(session.getView().active).toMatchObject({
      type: 'DAMAGED',
      description: '椅背断裂，请检修',
      parserNotice: '智能整理暂不可用，已回退到本地规则；请核对分类与描述，也可直接手动修改。',
    })
  })

  it('含糊描述只自动追问一次；手选分类或补充新事实即可离开追问', async () => {
    const { session } = makeSession()
    session.openForSeat(SEAT_A)
    session.setInputText('这个位置用不了')
    await session.analyzeInput()
    let view = session.getView().active!
    expect(view.clarification).toBe('是桌椅坏了、周边设施有问题，还是图上与现场不符？')
    expect(view.suggestedTypes).toEqual(['DAMAGED', 'FACILITY', 'STATE_MISMATCH'])
    expect(view.parserIntent).toBe('CLARIFY')
    expect(view.type).toBeNull()
    expect(view.description).toBe('')
    expect(view.draftReady).toBe(false)

    await session.analyzeInput()
    view = session.getView().active!
    expect(view.clarification).toBeNull()
    expect(view.parserNotice).toContain('已提示过该描述的问题分类')
    expect(view.parserIntent).toBe('CLARIFY')

    expect(session.selectType('FACILITY')).toBe(true)
    expect(session.getView().active!.clarification).toBeNull()

    session.setInputText('插座不通电')
    await session.analyzeInput()
    view = session.getView().active!
    expect(view).toMatchObject({
      type: 'FACILITY',
      description: '插座不通电，请检修',
      clarification: null,
      parserIntent: 'CREATE_DRAFT',
    })
  })

  it('仅换座与不上报只给出不建单提示，不生成草稿事实', async () => {
    const { session } = makeSession()
    session.openForSeat(SEAT_A)
    session.setInputText('太靠前了，换一个就好')
    await session.analyzeInput()
    expect(session.getView().active).toMatchObject({
      type: null,
      description: '',
      parserIntent: 'PREFERENCE_ONLY',
      parserNotice: '这条描述属于偏好调整，无需上报；可直接“只换座”或撤销避开。',
      draftReady: false,
    })
    session.setInputText('椅子没坏，别上报')
    await session.analyzeInput()
    expect(session.getView().active).toMatchObject({
      type: null,
      description: '',
      parserIntent: 'NO_REPAIR',
      parserNotice: '已按“无需上报”处理，不会创建工单；如不需要换座可直接关闭。',
      draftReady: false,
    })
  })
})

describe('R-T03 / AG-06 确认前校验与上报状态机', () => {
  it('缺分类、空描述、绑定无效或绑定校验抛错时均不签发上下文、不建单', async () => {
    const { session, issueContext, createFeedback } = makeSession()
    session.openForSeat(SEAT_A)
    expect((await session.confirmAndReport(okValidator)).ok).toBe(false)
    expect(session.getView().active!.submission).toMatchObject({
      status: 'FAILED',
      errorCode: null,
      errorMessage: '未提交：请选择问题分类，或先补充描述并点击“识别并整理”。',
    })
    session.selectType('DAMAGED')
    expect(await session.confirmAndReport(okValidator)).toMatchObject({ ok: false })
    expect(session.getView().active!.submission.errorMessage).toContain('请填写问题描述')
    session.setDescription('   \n  ')
    expect(await session.confirmAndReport(okValidator)).toMatchObject({ ok: false })
    expect(session.getView().active!.submission.errorMessage).toContain('未提交')
    session.setDescription('椅背断裂，请检修')
    expect(
      await session.confirmAndReport(() => {
        throw new Error('boom')
      }),
    ).toMatchObject({ ok: false })
    expect(session.getView().active!.submission.errorMessage).toContain('页面状态校验异常')
    expect(
      await session.confirmAndReport(() => ({
        pageValid: false,
        pageInvalidReason: '页面已换代',
        eligible: false,
      })),
    ).toMatchObject({ ok: false })
    expect(session.getView().active!.submission.errorMessage).toBe('未提交：页面已换代')
    expect(
      await session.confirmAndReport(() => ({
        pageValid: true,
        eligible: false,
        eligibilityReason: '原座已被平台暂停推荐',
      })),
    ).toMatchObject({ ok: false })
    expect(session.getView().active!.submission.errorMessage).toBe('未提交：原座已被平台暂停推荐')
    expect(
      await session.confirmAndReport(() => ({ pageValid: true, eligible: false })),
    ).toMatchObject({ ok: false })
    expect(session.getView().active!.submission.errorMessage).toContain('仅可避开或换座')
    expect(issueContext).not.toHaveBeenCalled()
    expect(createFeedback).not.toHaveBeenCalled()
  })

  it('无活动草稿、识别进行中时确认被拦截；失败后可修正再确认', async () => {
    const pending = deferred<AnalysisOutcome>()
    const parts = makeApi()
    const session = new RepairSession({
      api: parts.api,
      now: () => NOW,
      keyFactory: prefix => `${prefix}-key-1`,
      analyzer: () => pending.promise,
    })
    expect(await session.confirmAndReport(okValidator)).toEqual({ ok: false, reason: 'NO_DRAFT' })
    session.openForSeat(SEAT_A)
    session.selectType('DAMAGED')
    session.setDescription('椅背断裂')
    session.setInputText('椅背断裂')
    const analyzing = session.analyzeInput()
    expect(await session.confirmAndReport(okValidator)).toEqual({ ok: false, reason: 'ANALYZING' })
    pending.resolve({
      understanding: parseIssueText('椅背断了'),
      usedFallback: false,
      notice: null,
      source: 'ADAPTER',
    })
    await analyzing
    const result = await session.confirmAndReport(okValidator)
    expect(result.ok).toBe(true)
  })

  it('成功上报：先 D 签发、复核后以严格三字段调用 E，使用独立幂等键且视图不泄露 ctx', async () => {
    const order: string[] = []
    const api = makeApi()
    api.issueContext.mockImplementation(async input => {
      order.push(`ctx:${input.idempotencyKey}`)
      return { ctx: CTX_SECRET, expiresAt: iso(NOW + 10 * 60_000) }
    })
    api.createFeedback.mockImplementation(async input => {
      order.push(`fb:${input.idempotencyKey}`)
      return { ticketNo: TICKET, status: 'PENDING', createdAt: iso(NOW) }
    })
    const validator = vi.fn((_binding: RepairBindingSnapshot): BindingValidation => {
      order.push('validate')
      return OK_VALIDATION
    })
    const { session } = makeSession({
      issueContext: api.issueContext,
      createFeedback: api.createFeedback,
    })
    readyDraft(session, SEAT_A, 'DAMAGED', '椅背断裂 电话13800138000 学号20231234')
    const result = await session.confirmAndReport(validator)
    expect(result.ok).toBe(true)
    expect(order).toEqual(['validate', 'ctx:ctx-key-1', 'validate', 'fb:fb-key-1'])
    expect(api.issueContext).toHaveBeenCalledWith({
      pageId: 'pg_1',
      roomId: 'B2-B204',
      date: '2026-12-28',
      slot: 'S3',
      layoutVersion: 1,
      seatKey: 'k_615',
      idempotencyKey: 'ctx-key-1',
    })
    const sent = api.createFeedback.mock.calls[0]![0]
    expect(Object.keys(sent).sort()).toEqual(['ctx', 'description', 'idempotencyKey', 'type'])
    expect(sent).toMatchObject({ ctx: CTX_SECRET, type: 'DAMAGED', idempotencyKey: 'fb-key-1' })
    expect(sent.description).not.toContain('13800138000')
    expect(sent.description).not.toContain('20231234')
    expect(sent.description).toContain('椅背断裂')
    expect(sent.idempotencyKey).not.toBe(api.issueContext.mock.calls[0]![0].idempotencyKey)

    const view = session.getView()
    expect(view.active?.submission).toMatchObject({
      status: 'ACCEPTED',
      ticketNo: TICKET,
      ticketStatus: 'PENDING',
      createdAt: iso(NOW),
      acceptedAt: NOW,
      updatedAt: iso(NOW),
      errorCode: null,
      errorMessage: null,
      traceId: null,
      canRetrySame: false,
      canVerifyUnknown: false,
      canStartNewAttempt: false,
      contextExpiresAt: null,
      verifiedNotFound: false,
    })
    expect(view.active?.ticket).toMatchObject({
      ticketNo: TICKET,
      status: 'PENDING',
      type: 'DAMAGED',
      description: sent.description,
    })
    expect(view.myTickets).toHaveLength(1)
    const serialized = JSON.stringify(view)
    expect(serialized).not.toContain(CTX_SECRET)
    expect(serialized).not.toContain('ctx-key-1')
    expect(serialized).not.toContain('fb-key-1')
    expect(serialized).not.toContain('"request"')

    expect(await session.confirmAndReport(validator)).toEqual({
      ok: false,
      reason: 'ALREADY_ACCEPTED',
    })
    expect(await session.retryUnknown()).toEqual({ ok: false, reason: 'NOT_UNKNOWN' })
    expect(await session.verifyUnknown()).toBeNull()
    expect(api.issueContext).toHaveBeenCalledTimes(1)
    expect(api.createFeedback).toHaveBeenCalledTimes(1)
    expect(session.setInputText('新文本')).toBe(false)
    expect(session.selectType('FACILITY')).toBe(false)
    expect(session.setDescription('改描述')).toBe(false)
    expect(session.setKeepPeers(true)).toBe(false)
    expect(await session.analyzeInput()).toBeNull()
    expect(session.discardActiveTask()).toBe(false)
    expect(
      session.openForSeat({ ...SEAT_A, pageId: 'pg_new', label: '新页' })?.submission.status,
    ).toBe('ACCEPTED')
    expect(session.getView().active?.originalLabel).toBe(SEAT_A.label)
  })

  it('重复点击与发送中的第二次确认被拦截，同一确认最多一次签发与一次建单', async () => {
    const ctxDeferred = deferred<{ ctx: string; expiresAt: string }>()
    const fbDeferred = deferred<{ ticketNo: string; status: 'PENDING'; createdAt: string }>()
    const issueContext = vi.fn<RepairApiAdapter['issueContext']>(() => ctxDeferred.promise)
    const createFeedback = vi.fn<RepairApiAdapter['createFeedback']>(() => fbDeferred.promise)
    const { session } = makeSession({ issueContext, createFeedback })
    readyDraft(session)
    const first = session.confirmAndReport(okValidator)
    expect(session.getView().active!.submission.status).toBe('SIGNING')
    expect(await session.confirmAndReport(okValidator)).toEqual({ ok: false, reason: 'IN_FLIGHT' })
    ctxDeferred.resolve({ ctx: CTX_SECRET, expiresAt: iso(NOW + 10 * 60_000) })
    await flush()
    expect(issueContext).toHaveBeenCalledTimes(1)
    expect(createFeedback).toHaveBeenCalledTimes(1)
    expect(session.getView().active!.submission.status).toBe('SENDING')
    expect(await session.confirmAndReport(okValidator)).toEqual({ ok: false, reason: 'IN_FLIGHT' })
    expect(await session.retryUnknown()).toEqual({ ok: false, reason: 'NOT_UNKNOWN' })
    expect(session.discardActiveTask()).toBe(false)
    fbDeferred.resolve({ ticketNo: TICKET, status: 'PENDING', createdAt: iso(NOW) })
    expect(await first).toEqual({ ok: true, reason: undefined })
    expect(issueContext).toHaveBeenCalledTimes(1)
    expect(createFeedback).toHaveBeenCalledTimes(1)
    expect(session.getView().myTickets).toHaveLength(1)
  })

  it('签发失败或返回无效/过期上下文时不向 E 提交，修正后可重新签发', async () => {
    const failingIssue = vi.fn<RepairApiAdapter['issueContext']>(async () => {
      throw new ApiError('仅已确认空闲且未受限的座位可以反馈', 40302, 'trace-ctx', 403)
    })
    const first = makeSession({ issueContext: failingIssue })
    readyDraft(first.session)
    expect(await first.session.confirmAndReport(okValidator)).toEqual({
      ok: false,
      reason: 'CONTEXT_FAILED',
    })
    expect(first.session.getView().active!.submission).toMatchObject({
      status: 'FAILED',
      errorCode: 40302,
      traceId: 'trace-ctx',
      contextExpiresAt: null,
      canRetrySame: false,
      canStartNewAttempt: true,
    })
    expect(first.session.getView().active!.submission.errorMessage).toContain(
      '签发反馈上下文失败，未向 E 提交',
    )
    expect(first.session.getView().active!.submission.errorMessage).toContain('trace-ctx')
    expect(first.createFeedback).not.toHaveBeenCalled()

    const invalidCases: Array<{ ctx: string; expiresAt: string }> = [
      { ctx: '', expiresAt: iso(NOW + 60_000) },
      { ctx: 'x'.repeat(4097), expiresAt: iso(NOW + 60_000) },
      { ctx: CTX_SECRET, expiresAt: 'not-a-date' },
      { ctx: CTX_SECRET, expiresAt: iso(NOW) },
    ]
    for (const value of invalidCases) {
      const parts = makeSession({ issueContext: vi.fn(async () => value) })
      readyDraft(parts.session)
      expect(await parts.session.confirmAndReport(okValidator)).toEqual({
        ok: false,
        reason: 'INVALID_CONTEXT',
      })
      expect(parts.session.getView().active!.submission.status).toBe('FAILED')
      expect(parts.session.getView().active!.submission.errorMessage).toContain('无效或已过期')
      expect(parts.createFeedback).not.toHaveBeenCalled()
    }

    let attempt = 0
    const retryParts = makeApi({
      issueContext: vi.fn(async () => {
        attempt += 1
        if (attempt === 1) throw new ApiError('教室当前不可用', 40302, 'trace-ctx-2', 403)
        return { ctx: CTX_SECRET, expiresAt: iso(NOW + 600_000) }
      }),
    })
    const retryKeys = { ctx: 0, fb: 0 }
    const retry = new RepairSession({
      api: retryParts.api,
      now: () => NOW,
      keyFactory: prefix => `${prefix}-key-${++retryKeys[prefix === 'ctx' ? 'ctx' : 'fb']}`,
    })
    readyDraft(retry)
    await retry.confirmAndReport(okValidator)
    expect(await retry.confirmAndReport(okValidator)).toEqual({ ok: true, reason: undefined })
    expect(retryParts.createFeedback.mock.calls[0]![0].idempotencyKey).toBe('fb-key-2')
  })

  it('签发后再次复核绑定与修订：失效时暂停且不提交；重新点选后可再次确认', async () => {
    let validateCount = 0
    const validator = vi.fn((binding: RepairBindingSnapshot): BindingValidation => {
      validateCount += 1
      if (validateCount === 2)
        return { pageValid: false, pageInvalidReason: '观测已更新，请重新核对', eligible: false }
      return { pageValid: binding.requiresRebind ? false : true, eligible: true }
    })
    const { session, issueContext, createFeedback } = makeSession()
    readyDraft(session)
    expect(await session.confirmAndReport(validator)).toEqual({
      ok: false,
      reason: 'BINDING_CHANGED',
    })
    expect(issueContext).toHaveBeenCalledTimes(1)
    expect(createFeedback).not.toHaveBeenCalled()
    expect(session.getView().active!.submission).toMatchObject({
      status: 'FAILED',
      canRetrySame: false,
      contextExpiresAt: null,
    })
    expect(session.getView().active!.submission.errorMessage).toContain(
      '已暂停首次上报：观测已更新',
    )
    expect(await session.confirmAndReport(validator)).toEqual({ ok: true, reason: undefined })
    expect(issueContext).toHaveBeenCalledTimes(2)
    expect(createFeedback).toHaveBeenCalledTimes(1)
  })

  it('签发期间换版/断流会使任务暂停，迟到的签发响应不向 E 提交；重新点选确认原座后恢复', async () => {
    const ctxDeferred = deferred<{ ctx: string; expiresAt: string }>()
    const issueContext = vi.fn(() => ctxDeferred.promise)
    const { session, createFeedback } = makeSession({ issueContext })
    readyDraft(session)
    const pending = session.confirmAndReport(okValidator)
    expect(session.getView().active!.submission.status).toBe('SIGNING')
    session.invalidatePageBinding('LAYOUT_CHANGED')
    expect(session.getView().active).toMatchObject({
      requiresRebind: true,
      bindingWarning: '布局版本已更新，页面已换代，请按新布局重新点选原故障座位确认。',
      submission: { status: 'FAILED', contextExpiresAt: null },
    })
    expect(session.getView().active!.submission.errorMessage).toContain('已暂停首次上报')
    ctxDeferred.resolve({ ctx: CTX_SECRET, expiresAt: iso(NOW + 600_000) })
    expect(await pending).toEqual({ ok: false, reason: 'PAGE_CHANGED' })
    expect(issueContext).toHaveBeenCalledTimes(1)
    expect(createFeedback).not.toHaveBeenCalled()

    const blocked = await session.confirmAndReport(okValidator)
    expect(blocked.ok).toBe(false)
    expect(blocked.reason).toContain('布局版本已更新')
    expect(session.getView().active!.submission.errorMessage).toContain('未提交：布局版本已更新')
    expect(createFeedback).not.toHaveBeenCalled()

    session.openForSeat({
      ...SEAT_A,
      pageId: 'pg_2',
      seatKey: 'k_615_v2',
      layoutVersion: 2,
      label: '新布局原座',
    })
    expect(session.getView().active!.requiresRebind).toBe(false)
    expect(session.getView().active!.bindingWarning).toBeNull()
  })

  it('改选报修目标时暂停尚未发送的签发请求，不把旧草稿改报成新座位', async () => {
    const ctxDeferred = deferred<{ ctx: string; expiresAt: string }>()
    const issueContext = vi.fn(() => ctxDeferred.promise)
    const { session, createFeedback } = makeSession({ issueContext })
    readyDraft(session, SEAT_A)
    const pending = session.confirmAndReport(okValidator)
    expect(session.getView().active!.submission.status).toBe('SIGNING')
    const next = session.openForSeat(SEAT_B)!
    expect(next.id).toBe('repair-2')
    expect(next.originalCellId).toBe('6-14')
    expect(next.description).toBe('')
    expect(session.getView().tasksCount).toBe(2)
    ctxDeferred.resolve({ ctx: CTX_SECRET, expiresAt: iso(NOW + 600_000) })
    expect(await pending).toEqual({ ok: false, reason: 'PAGE_CHANGED' })
    expect(createFeedback).not.toHaveBeenCalled()
    expect(session.getView().active).toMatchObject({
      id: 'repair-2',
      submission: { status: 'EDITING' },
    })
    const old = session.openForSeat(SEAT_A)!
    expect(old).toMatchObject({
      id: 'repair-1',
      requiresRebind: false,
      submission: {
        status: 'FAILED',
        errorMessage: '已暂停首次上报：已改选其他报修目标，请重新核对原座后再确认。',
      },
    })
  })
})

describe('R-T04 / AG-06 超时、同键重试与明确失败', () => {
  it('超时进入待核实并保留请求；同键同内容重试始终使用同一身份、上下文、分类、描述与幂等键', async () => {
    const firstCall = deferred<never>()
    const createFeedback = vi
      .fn<RepairApiAdapter['createFeedback']>()
      .mockImplementationOnce(() => firstCall.promise)
      .mockImplementationOnce(async () => ({
        ticketNo: TICKET,
        status: 'PENDING',
        createdAt: iso(NOW),
      }))
    const { session, issueContext } = makeSession({ createFeedback })
    readyDraft(session)
    const pending = session.confirmAndReport(okValidator)
    await flush()
    expect(session.getView().active!.submission.status).toBe('SENDING')
    firstCall.reject(new ApiError('提交请求超时，结果待核实', 0, 'trace-timeout', 0))
    expect(await pending).toEqual({ ok: false, reason: 'UNKNOWN' })
    let view = session.getView().active!
    expect(view.submission).toMatchObject({
      status: 'UNKNOWN',
      errorCode: null,
      traceId: 'trace-timeout',
      ticketNo: null,
      contextExpiresAt: iso(NOW + 10 * 60_000),
      canRetrySame: true,
      canVerifyUnknown: true,
      canStartNewAttempt: false,
    })
    expect(view.submission.errorMessage).toContain('提交结果待核实')
    expect(issueContext).toHaveBeenCalledTimes(1)
    expect(createFeedback).toHaveBeenCalledTimes(1)
    expect(await session.confirmAndReport(okValidator)).toEqual({
      ok: false,
      reason: 'UNKNOWN_PENDING_VERIFICATION',
    })
    expect(issueContext).toHaveBeenCalledTimes(1)
    expect(createFeedback).toHaveBeenCalledTimes(1)

    const retry = await session.retryUnknown()
    expect(retry).toEqual({ ok: true, reason: undefined })
    expect(createFeedback).toHaveBeenCalledTimes(2)
    expect(createFeedback.mock.calls[1]![0]).toEqual(createFeedback.mock.calls[0]![0])
    expect(issueContext).toHaveBeenCalledTimes(1)
    view = session.getView().active!
    expect(view.submission).toMatchObject({
      status: 'ACCEPTED',
      ticketNo: TICKET,
      contextExpiresAt: null,
      canRetrySame: false,
      canVerifyUnknown: false,
    })
    expect(session.getView().myTickets).toHaveLength(1)
  })

  it('重试仍超时保持待核实且键不变；返回格式异常也按待核实处理', async () => {
    const createFeedback = vi
      .fn<RepairApiAdapter['createFeedback']>()
      .mockRejectedValueOnce(new TypeError('Failed to fetch'))
      .mockResolvedValueOnce({ ticketNo: '', status: 'PENDING', createdAt: iso(NOW) })
      .mockRejectedValueOnce(new ApiError('服务内部错误', 50001, 'trace-500', 500))
      .mockResolvedValueOnce({ ticketNo: TICKET, status: 'PENDING', createdAt: iso(NOW) })
    const { session } = makeSession({ createFeedback })
    readyDraft(session)
    expect(await session.confirmAndReport(okValidator)).toEqual({ ok: false, reason: 'UNKNOWN' })
    expect(await session.retryUnknown()).toEqual({ ok: false, reason: 'UNKNOWN' })
    expect(session.getView().active!.submission.status).toBe('UNKNOWN')
    expect(session.getView().active!.submission.errorMessage).toContain('格式异常')
    expect(await session.retryUnknown()).toEqual({ ok: false, reason: 'UNKNOWN' })
    expect(session.getView().active!.submission.traceId).toBe('trace-500')
    expect(await session.retryUnknown()).toEqual({ ok: true, reason: undefined })
    expect(createFeedback).toHaveBeenCalledTimes(4)
    for (const call of createFeedback.mock.calls) {
      expect(call[0]).toEqual(createFeedback.mock.calls[0]![0])
    }
  })

  it('明确失败会清除待重试请求并按新确认重新签发，不自行另起新单', async () => {
    const createFeedback = vi
      .fn<RepairApiAdapter['createFeedback']>()
      .mockRejectedValueOnce(new ApiError('原座已被平台暂停推荐', 40302, 'trace-403', 403))
      .mockResolvedValueOnce({ ticketNo: TICKET, status: 'PENDING', createdAt: iso(NOW) })
    const { session, issueContext } = makeSession({ createFeedback })
    readyDraft(session)
    expect(await session.confirmAndReport(okValidator)).toEqual({ ok: false, reason: 'FAILED' })
    let view = session.getView().active!
    expect(view.submission).toMatchObject({
      status: 'FAILED',
      errorCode: 40302,
      traceId: 'trace-403',
      contextExpiresAt: null,
      canRetrySame: false,
      canVerifyUnknown: false,
      canStartNewAttempt: true,
    })
    expect(view.submission.errorMessage).toContain('trace-403')
    expect(await session.retryUnknown()).toEqual({ ok: false, reason: 'NOT_UNKNOWN' })
    expect(createFeedback).toHaveBeenCalledTimes(1)

    const second = await session.confirmAndReport(okValidator)
    expect(second).toEqual({ ok: true, reason: undefined })
    expect(issueContext).toHaveBeenCalledTimes(2)
    expect(createFeedback).toHaveBeenCalledTimes(2)
    expect(createFeedback.mock.calls[1]![0].idempotencyKey).toBe('fb-key-2')
    expect(createFeedback.mock.calls[1]![0].ctx).toBe(CTX_SECRET)
    view = session.getView().active!
    expect(view.submission.status).toBe('ACCEPTED')
  })

  it('无任务或非待核实状态重试被拒绝；普通 Error 视为结果不明', async () => {
    const parts = makeApi()
    const session = new RepairSession({
      api: parts.api,
      now: () => NOW,
      keyFactory: prefix => `${prefix}-key-1`,
    })
    expect(await session.retryUnknown()).toEqual({ ok: false, reason: 'NO_DRAFT' })
    const failParts = makeApi({
      createFeedback: vi.fn(async () => {
        throw new Error('unexpected connection reset')
      }),
    })
    const second = new RepairSession({
      api: failParts.api,
      now: () => NOW,
      keyFactory: prefix => `${prefix}-key-1`,
    })
    readyDraft(second)
    expect(await second.confirmAndReport(okValidator)).toEqual({ ok: false, reason: 'UNKNOWN' })
    expect(second.getView().active!.submission).toMatchObject({
      status: 'UNKNOWN',
      errorCode: null,
      traceId: null,
      canRetrySame: true,
    })
    expect(second.getView().active!.submission.errorMessage).toContain('结果待核实')
  })
})

describe('R-T04 / AG-06 本人记录核实与进度同步', () => {
  it('核实本人记录：匹配本次尝试的新工单并收口为已受理，不另建新单', async () => {
    const matching = personalTicket({
      ticketNo: 'FB-MATCH',
      status: 'PROCESSING',
      createdAt: iso(NOW),
      updatedAt: iso(NOW + 1000),
    })
    const stale = personalTicket({
      ticketNo: 'FB-OLD',
      description: '旧的相同描述',
      createdAt: iso(NOW - 5000),
    })
    const otherDescription = personalTicket({
      ticketNo: 'FB-OTHER',
      description: '别的描述',
      createdAt: iso(NOW),
    })
    const fetchMine = vi.fn(async () => ({
      items: [stale, otherDescription, matching],
      page: 1,
      pageSize: 100,
      total: 3,
    }))
    const createFeedback = vi.fn(async () => {
      throw new ApiError('网络超时', 0, 'trace-t', 0)
    })
    const { session } = makeSession({ fetchMine, createFeedback })
    readyDraft(session)
    await session.confirmAndReport(okValidator)
    expect(session.getView().active!.submission.status).toBe('UNKNOWN')
    const found = await session.verifyUnknown()
    expect(found).toMatchObject({ ticketNo: 'FB-MATCH', status: 'PROCESSING' })
    expect(fetchMine).toHaveBeenCalledWith({ page: 1, pageSize: 100 })
    const view = session.getView()
    expect(view.active!.submission).toMatchObject({
      status: 'ACCEPTED',
      ticketNo: 'FB-MATCH',
      ticketStatus: 'PROCESSING',
      updatedAt: iso(NOW + 1000),
      canRetrySame: false,
      verifiedNotFound: false,
      contextExpiresAt: null,
    })
    expect(view.myTickets).toHaveLength(3)
    expect(createFeedback).toHaveBeenCalledTimes(1)
    expect(await session.verifyUnknown()).toBeNull()
  })

  it('尝试前已存在的同内容工单、时间过早或描述不同均不算本次结果；未核实到会标记', async () => {
    const oldSame = personalTicket({
      ticketNo: 'FB-BEFORE',
      createdAt: iso(NOW),
      updatedAt: iso(NOW),
    })
    const fetchMine = vi
      .fn<RepairApiAdapter['fetchMine']>()
      .mockResolvedValueOnce({ items: [oldSame], page: 1, pageSize: 100, total: 1 })
      .mockResolvedValueOnce({
        items: [
          { ...oldSame, ticketNo: 'FB-EARLY', createdAt: iso(NOW - 5000) },
          { ...oldSame, ticketNo: 'FB-DESC', description: '不同描述' },
        ],
        page: 1,
        pageSize: 100,
        total: 2,
      })
      .mockResolvedValueOnce({ items: [], page: 1, pageSize: 100, total: 0 })
    const createFeedback = vi.fn(async () => {
      throw new ApiError('网络超时', 0, '', 0)
    })
    const { session, clock } = makeSession({ fetchMine, createFeedback })
    await session.refreshMine()
    readyDraft(session)
    clock.now = NOW + 5000
    await session.confirmAndReport(okValidator, NOW + 5000)
    expect(session.getView().active!.submission.status).toBe('UNKNOWN')
    expect(await session.verifyUnknown(NOW + 6000)).toBeNull()
    expect(session.getView().active!.submission).toMatchObject({
      status: 'UNKNOWN',
      verifiedNotFound: true,
    })
    expect(await session.verifyUnknown(NOW + 7000)).toBeNull()
    expect(session.getView().active!.submission).toMatchObject({
      status: 'UNKNOWN',
      verifiedNotFound: true,
    })
    expect(createFeedback).toHaveBeenCalledTimes(1)
  })

  it('刷新本人记录会自动收口待核实任务并同步工单状态变化；请求错误保留已加载列表', async () => {
    const fetchMine = vi.fn<RepairApiAdapter['fetchMine']>(async () => ({
      items: [],
      page: 1,
      pageSize: 100,
      total: 0,
    }))
    const createFeedback = vi.fn(async () => {
      throw new ApiError('网络超时', 0, '', 0)
    })
    const { session } = makeSession({ fetchMine, createFeedback })
    readyDraft(session)
    await session.confirmAndReport(okValidator)
    fetchMine.mockResolvedValueOnce({
      items: [personalTicket({ ticketNo: TICKET, status: 'PROCESSING' })],
      page: 1,
      pageSize: 100,
      total: 1,
    })
    await session.refreshMine()
    let view = session.getView()
    expect(view.active!.submission.status).toBe('ACCEPTED')
    expect(view.active!.submission.ticketStatus).toBe('PROCESSING')
    expect(view.myTickets[0]?.status).toBe('PROCESSING')

    fetchMine.mockResolvedValueOnce({
      items: [personalTicket({ ticketNo: TICKET, status: 'REPAIRED', updatedAt: iso(NOW + 5000) })],
      page: 1,
      pageSize: 100,
      total: 1,
    })
    await session.refreshMine()
    view = session.getView()
    expect(view.active!.submission.ticketStatus).toBe('REPAIRED')
    expect(view.active!.ticket?.status).toBe('REPAIRED')
    expect(view.mineError).toBeNull()
    expect(view.mineLoadedAt).toBe(NOW)

    fetchMine.mockRejectedValueOnce(new Error('网络断开'))
    expect(await session.refreshMine()).toBeNull()
    view = session.getView()
    expect(view.mineError).toContain('读取本人工单进度失败')
    expect(view.myTickets).toHaveLength(1)
    expect(view.mineLoading).toBe(false)
  })

  it('本人记录响应结构异常时给出错误且不污染列表；核实失败不误标未找到', async () => {
    const badCases: unknown[] = [
      null,
      [],
      { items: 'bad', page: 1, pageSize: 100, total: 0 },
      { items: [null], page: 1, pageSize: 100, total: 1 },
      {
        items: [
          {
            ticketNo: '',
            status: 'PENDING',
            type: 'DAMAGED',
            description: 'x',
            createdAt: iso(NOW),
            updatedAt: iso(NOW),
          },
        ],
        page: 1,
        pageSize: 100,
        total: 1,
      },
      {
        items: [
          {
            ticketNo: 'FB-1',
            status: 'NOPE',
            type: 'DAMAGED',
            description: 'x',
            createdAt: iso(NOW),
            updatedAt: iso(NOW),
          },
        ],
        page: 1,
        pageSize: 100,
        total: 1,
      },
      {
        items: [
          {
            ticketNo: 'FB-1',
            status: 'PENDING',
            type: 'OTHER',
            description: 'x',
            createdAt: iso(NOW),
            updatedAt: iso(NOW),
          },
        ],
        page: 1,
        pageSize: 100,
        total: 1,
      },
      {
        items: [
          {
            ticketNo: 'FB-1',
            status: 'PENDING',
            type: 'DAMAGED',
            description: 'x',
            createdAt: 'bad',
            updatedAt: iso(NOW),
          },
        ],
        page: 1,
        pageSize: 100,
        total: 1,
      },
      {
        items: [
          {
            ticketNo: 'FB-1',
            status: 'PENDING',
            type: 'DAMAGED',
            description: 'x',
            createdAt: iso(NOW),
            updatedAt: 1,
          },
        ],
        page: 1,
        pageSize: 100,
        total: 1,
      },
    ]
    for (const payload of badCases) {
      const badFetch = vi.fn<RepairApiAdapter['fetchMine']>(async () => payload as MyFeedbackPage)
      const { session } = makeSession({ fetchMine: badFetch })
      expect(await session.refreshMine()).toBeNull()
      expect(session.getView().mineError).toContain('本人反馈列表')
      expect(session.getView().myTickets).toEqual([])
    }

    const createFeedback = vi.fn(async () => {
      throw new ApiError('网络超时', 0, '', 0)
    })
    const fetchMine = vi
      .fn<RepairApiAdapter['fetchMine']>()
      .mockRejectedValueOnce(new Error('network'))
      .mockResolvedValueOnce({ items: [], page: 1, pageSize: 100, total: 0 })
    const { session } = makeSession({ fetchMine, createFeedback })
    readyDraft(session)
    await session.confirmAndReport(okValidator)
    expect(await session.verifyUnknown()).toBeNull()
    expect(session.getView().active!.submission).toMatchObject({
      status: 'UNKNOWN',
      verifiedNotFound: false,
    })
    expect(session.getView().mineError).toContain('network')
  })
})

describe('R-T04 / 页面切换、迟到响应与失效清理', () => {
  it('已发出的请求结果迟到时只更新原任务，不覆盖新任务；新任务独立继续', async () => {
    const fbDeferred = deferred<{ ticketNo: string; status: 'PENDING'; createdAt: string }>()
    const createFeedback = vi.fn<RepairApiAdapter['createFeedback']>(() => fbDeferred.promise)
    const { session, clock } = makeSession({ createFeedback })
    readyDraft(session, SEAT_A, 'DAMAGED', '椅背断裂，请检修')
    const oldConfirm = session.confirmAndReport(okValidator)
    await flush()
    expect(session.getView().active!.submission.status).toBe('SENDING')

    const newTask = session.openForSeat(SEAT_B)!
    expect(newTask.id).toBe('repair-2')
    session.selectType('FACILITY')
    session.setDescription('插座不通电')
    session.setKeepPeers(true)
    const newRevision = session.getView().active!.revision

    clock.now += 1000
    fbDeferred.resolve({ ticketNo: 'FB-OLDTASK', status: 'PENDING', createdAt: iso(NOW + 1000) })
    expect(await oldConfirm).toEqual({ ok: true, reason: undefined })
    const view = session.getView()
    expect(view.active).toMatchObject({
      id: 'repair-2',
      originalCellId: '6-14',
      type: 'FACILITY',
      description: '插座不通电',
      keepPeers: true,
      revision: newRevision,
      submission: { status: 'EDITING', ticketNo: null },
    })
    expect(view.myTickets).toEqual([
      {
        ticketNo: 'FB-OLDTASK',
        status: 'PENDING',
        type: 'DAMAGED',
        description: '椅背断裂，请检修',
        createdAt: iso(NOW + 1000),
        updatedAt: iso(NOW + 1000),
      },
    ])
    const oldTask = session.openForSeat(SEAT_A)!
    expect(oldTask.submission).toMatchObject({ status: 'ACCEPTED', ticketNo: 'FB-OLDTASK' })
    expect(oldTask.originalCellId).toBe('6-15')
  })

  it('页面绑定失效会暂停未发出草稿并要求重新点选；已发出的待核实请求保留重试能力', async () => {
    const fbDeferred = deferred<never>()
    const createFeedback = vi.fn<RepairApiAdapter['createFeedback']>(() => fbDeferred.promise)
    const { session } = makeSession({ createFeedback })
    readyDraft(session)
    const pending = session.confirmAndReport(okValidator)
    await flush()
    session.invalidatePageBinding('DISCONNECTED')
    expect(session.getView().active!.submission.status).toBe('SENDING')
    expect(session.getView().active!.requiresRebind).toBe(true)
    expect(session.getView().active!.submission.contextExpiresAt).toBe(iso(NOW + 600_000))
    fbDeferred.reject(new ApiError('超时', 0, 't', 0))
    expect(await pending).toEqual({ ok: false, reason: 'UNKNOWN' })
    expect(session.getView().active!.submission).toMatchObject({
      status: 'UNKNOWN',
      canRetrySame: true,
      canVerifyUnknown: true,
    })
    expect(session.getView().active!.requiresRebind).toBe(true)
  })

  it('各类页面失效原因写入提示；刷新/重取/闭室/复绑导致行为一致', () => {
    const warnings: Array<[Parameters<RepairSession['invalidatePageBinding']>[0], string]> = [
      ['DISCONNECTED', '实时连接已断开'],
      ['STALE', '数据已超过 90 秒有效期'],
      ['LAYOUT_CHANGED', '布局版本已更新'],
      ['ROOM_CLOSED', '教室当前不可用'],
      ['REFRESH', '页面已重新获取快照'],
      ['REBOUND', '页面绑定已变化'],
    ]
    for (const [reason, expected] of warnings) {
      const { session } = makeSession()
      readyDraft(session)
      const before = session.getView().active!.revision
      session.invalidatePageBinding(reason)
      const view = session.getView().active!
      expect(view.requiresRebind).toBe(true)
      expect(view.bindingWarning).toContain(expected)
      expect(view.submission.status).toBe('EDITING')
      expect(view.revision).toBe(before)
      const again = session.openForSeat(SEAT_A)!
      expect(again.requiresRebind).toBe(false)
      expect(again.bindingWarning).toBeNull()
      expect(again.revision).toBe(before + 1)
    }
  })

  it('失效后确认被拦截；重新点选原座并绑定新页后可重新确认成功', async () => {
    const { session, issueContext, createFeedback } = makeSession()
    readyDraft(session)
    session.invalidatePageBinding('STALE')
    const blocked = await session.confirmAndReport(okValidator)
    expect(blocked.ok).toBe(false)
    expect(blocked.reason).toContain('数据已超过 90 秒有效期')
    expect(session.getView().active!.submission.errorMessage).toContain(
      '未提交：数据已超过 90 秒有效期',
    )
    expect(issueContext).not.toHaveBeenCalled()
    session.openForSeat({ ...SEAT_A, pageId: 'pg_3', seatKey: 'k_615_p3', label: '刷新后的原座' })
    const result = await session.confirmAndReport(okValidator)
    expect(result.ok).toBe(true)
    expect(issueContext.mock.calls[0]![0]).toMatchObject({ pageId: 'pg_3', seatKey: 'k_615_p3' })
    expect(createFeedback).toHaveBeenCalledTimes(1)
    expect(session.getView().active!.originalLabel).toBe('刷新后的原座')
  })
})

it('同座不同提案与普通反馈各自持有任务，迟到回执只更新原提案', async () => {
  const late = deferred<{ ticketNo: string; status: 'PENDING'; createdAt: string }>()
  const { session } = makeSession({ createFeedback: () => late.promise })
  const first = { ...SEAT_A, proposalId: 1 }
  const second = { ...SEAT_A, proposalId: 2 }
  readyDraft(session, first, 'FACILITY', '插座松了')
  const confirmation = session.confirmAndReport(okValidator)
  await flush()
  expect(session.getView().active?.submission.status).toBe('SENDING')
  readyDraft(session, second, 'FACILITY', '照明灯不亮')
  late.resolve({ ticketNo: TICKET, status: 'PENDING', createdAt: iso(NOW) })
  expect((await confirmation).ok).toBe(true)
  expect(session.getView().active).toMatchObject({
    proposalId: 2, description: '照明灯不亮', submission: { status: 'EDITING', ticketNo: null },
  })
  expect(session.openForSeat(SEAT_A)?.submission.status).toBe('EDITING')
  expect(session.openForSeat(first)?.submission.ticketNo).toBe(TICKET)
  expect(session.openForSeat(second)?.description).toBe('照明灯不亮')
  expect(session.getView().tasksCount).toBe(3)
})
