import { readFileSync } from 'node:fs'
import { fileURLToPath } from 'node:url'
import { describe, expect, it } from 'vitest'
import { SeatGuideAgent } from '../agent'
import { parsePreferenceText } from '../intent'
import { defaultGuideMemory } from '../memory'
import { bindGuideBoard } from '../map'
import { TEMPLATE_V1 } from '../../templates'
import { buildSnapshot, NOW } from '../../__tests__/helpers'
import type { DisplayState } from '../../../rules'
import type { GuideMemory, GuideSnapshotInput } from '../types'

const P1_FREE: ReadonlyArray<readonly [number, number]> = [[4, 14], [6, 14], [7, 1], [7, 2], [7, 3]]
const G8_FREE: ReadonlyArray<readonly [number, number]> = [
  [2, 1], [2, 2], [2, 3], [2, 4], [2, 13], [2, 14], [3, 13], [3, 14],
]
const ALL_COORDS: ReadonlyArray<readonly [number, number]> = TEMPLATE_V1.cells.map((cell) => [cell.row, cell.col] as const)

interface TeamLayoutSeat { posId: string; row: number; col: number; x: number; y: number }
interface TeamLayout { seats: TeamLayoutSeat[] }

function makeAgent(options: {
  roomId?: string
  free?: ReadonlyArray<readonly [number, number]>
  restricted?: ReadonlyArray<readonly [number, number]>
  memory?: GuideMemory
  snapshot?: boolean
  captureAt?: number
} = {}) {
  const clock = { now: NOW }
  const agent = new SeatGuideAgent({
    roomId: options.roomId ?? 'B2-B204',
    date: '2026-12-28',
    slot: 'S3',
    memory: options.memory ?? defaultGuideMemory(),
    now: () => clock.now,
  })
  const applySnapshot = (
    free: ReadonlyArray<readonly [number, number]> = options.free ?? P1_FREE,
    extra: Parameters<typeof buildSnapshot>[1] = {},
  ) => {
    const built = buildSnapshot(TEMPLATE_V1, {
      free,
      restricted: options.restricted ?? [],
      captureAt: options.captureAt === undefined ? clock.now : options.captureAt,
      ...extra,
    })
    return { ok: agent.onSnapshot(built.input, clock.now), built }
  }
  const applySeats = (
    free: ReadonlyArray<readonly [number, number]> = options.free ?? P1_FREE,
    cause: 'state' | 'invalid' | 'restriction' = 'state',
    extra: Parameters<typeof buildSnapshot>[1] = {},
  ) => {
    const built = buildSnapshot(TEMPLATE_V1, {
      free,
      restricted: options.restricted ?? [],
      captureAt: clock.now,
      ...extra,
    })
    return { ok: agent.onSeatsChanged(built.input, cause, clock.now), built }
  }
  if (options.snapshot !== false) applySnapshot()
  return { agent, clock, applySnapshot, applySeats }
}

describe('复核回归 P0-01 落座后换座使用最新数据与时效', () => {
  it('全员已坐好后继续接收状态推送，全部变有人/受限/限制未知后重新换座不得推荐旧方案', () => {
    for (const mode of ['occupied', 'item', 'restricted', 'unknown'] as const) {
      const { agent, clock, applySeats } = makeAgent()
      expect(agent.finishSeated(clock.now).ok).toBe(true)
      expect(agent.getView().state).toBe('SEATED')

      clock.now += 1000
      const free = mode === 'occupied' ? [] : P1_FREE
      const extra = mode === 'restricted'
        ? { restricted: P1_FREE }
        : mode === 'unknown'
          ? { patch: Object.fromEntries(P1_FREE.map(([row, col]) => [`${row}-${col}`, { restricted: null }])) }
          : mode === 'item'
            ? { patch: Object.fromEntries(P1_FREE.map(([row, col]) => [`${row}-${col}`, { displayState: 'RESERVED_BY_ITEM' as const }])) }
            : {}
      const push = applySeats(free, 'state', extra)
      expect(push.ok).toBe(true)
      const seatedView = agent.getView()
      expect(seatedView.state).toBe('SEATED')
      expect(seatedView.counts.available).toBe(0)
      expect(seatedView.primary).toBeNull()
      expect(seatedView.backup).toBeNull()

      const reseat = agent.requestReseat(1, undefined, clock.now)
      expect(reseat.ok).toBe(true)
      const view = agent.getView()
      expect(view.state).toBe('WAITING')
      expect(view.primary).toBeNull()
      expect(view.backup).toBeNull()
      expect(view.objective.needCount).toBe(1)
      expect(view.counts.selectable).toBe(0)
    }
  })

  it('采用方案时再次校验 90 秒有效期，超龄立即撤回且拒绝采用', () => {
    const { agent, clock } = makeAgent()
    agent.applyPreferenceText('只能坐右边')
    const before = agent.getView()
    expect(before.primary?.cellIds).toEqual(['4-14'])
    clock.now += 90_001
    const result = agent.adoptPlan('PRIMARY', before.revision, clock.now)
    expect(result).toMatchObject({ ok: false, reason: 'STALE_DATA' })
    const view = agent.getView()
    expect(view.state).toBe('SUSPENDED')
    expect(view.suspendedReason).toBe('STALE')
    expect(view.primary).toBeNull()
    expect(view.adopted).toBeNull()
  })

  it('断流、布局换版、闭室与超龄时已落座任务不恢复旧推荐；新有效快照后可重新换座', () => {
    const stream = makeAgent()
    stream.agent.finishSeated(stream.clock.now)
    expect(stream.agent.onStreamLost(stream.clock.now)).toBe(true)
    expect(stream.agent.getView().state).toBe('SUSPENDED')
    expect(stream.agent.requestReseat(1, undefined, stream.clock.now)).toMatchObject({ ok: false, reason: 'NOT_READY' })
    expect(stream.agent.getView().primary).toBeNull()
    stream.clock.now += 1000
    expect(stream.applySnapshot(P1_FREE).ok).toBe(true)
    expect(stream.agent.getView().state).toBe('SEATED')
    expect(stream.agent.requestReseat(1, undefined, stream.clock.now).ok).toBe(true)
    expect(stream.agent.getView().primary).not.toBeNull()

    const stale = makeAgent()
    stale.agent.finishSeated(stale.clock.now)
    stale.clock.now += 90_001
    expect(stale.agent.onStale(stale.clock.now)).toBe(true)
    expect(stale.agent.getView().state).toBe('SUSPENDED')
    expect(stale.agent.getView().primary).toBeNull()
    expect(stale.agent.requestReseat(1, undefined, stale.clock.now)).toMatchObject({ ok: false, reason: 'NOT_READY' })

    const layout = makeAgent()
    layout.agent.finishSeated(layout.clock.now)
    expect(layout.agent.onLayoutChanged(2, layout.clock.now)).toBe(true)
    expect(layout.agent.getView().state).toBe('SUSPENDED')
    expect(layout.agent.getView().primary).toBeNull()

    const closed = makeAgent()
    closed.agent.finishSeated(closed.clock.now)
    closed.agent.onClosed('教室当前不可用', closed.clock.now)
    expect(closed.agent.getView().state).toBe('ENDED')
    expect(closed.agent.requestReseat(1, undefined, closed.clock.now)).toMatchObject({ ok: false, reason: 'TASK_ENDED' })
    expect(closed.agent.getView().primary).toBeNull()
  })
})

describe('复核回归 P0-02 硬性偏好修改后撤回不合规旧方案', () => {
  const adoptRight = () => {
    const ctx = makeAgent()
    ctx.agent.applyPreferenceText('我想坐教室右边，最好旁边没人')
    const comparing = ctx.agent.getView()
    expect(ctx.agent.answerQuestion('choose_a', comparing.revision, ctx.clock.now).ok).toBe(true)
    expect(ctx.agent.getView().adopted?.cellIds).toEqual(['4-14'])
    return ctx
  }

  it('文本、手动选项与模型建议确认对硬性区域约束一致：改“只能坐左边”后撤回右侧方案', () => {
    for (const mode of ['text', 'manual', 'model'] as const) {
      const { agent, clock } = adoptRight()
      if (mode === 'text') {
        expect(agent.applyPreferenceText('只能坐左边', clock.now).matched).toBe(true)
      } else if (mode === 'manual') {
        expect(agent.setRegion('LEFT', 'hard', clock.now).ok).toBe(true)
      } else {
        expect(agent.applyPreferenceSuggestion({ patch: { region: 'LEFT', regionLevel: 'hard' } }, clock.now).ok).toBe(true)
      }
      const view = agent.getView()
      expect(view.objective).toMatchObject({ region: 'LEFT', regionLevel: 'hard' })
      expect(view.adopted).toBeNull()
      expect(view.primary).not.toBeNull()
      expect(view.primary!.regionMatches).toBe(true)
      expect(view.primary!.cellIds).not.toContain('4-14')
      expect(view.backup?.cellIds ?? []).not.toContain('4-14')
    }
  })

  it('新硬约束无可行方案时明确说明且不放宽硬条件、不保留旧方案', () => {
    const { agent, clock } = makeAgent({ free: [[4, 14], [6, 14]] })
    agent.applyPreferenceText('只能坐右边')
    const before = agent.getView()
    expect(agent.adoptPlan('PRIMARY', before.revision, clock.now).ok).toBe(true)
    expect(agent.applyPreferenceText('只能坐左边', clock.now).matched).toBe(true)
    const view = agent.getView()
    expect(view.state).toBe('WAITING')
    expect(view.adopted).toBeNull()
    expect(view.primary).toBeNull()
    expect(view.backup).toBeNull()
    expect(view.objective.regionLevel).toBe('hard')
    expect(view.explanation.title).toContain('左侧暂时没有可行方案')
  })

  it('硬性邻座条件不满足时撤回旧方案，且不把不合规方案作为对比项', () => {
    const emptyNeighbor = makeAgent({ free: [[4, 14], [6, 14]] })
    emptyNeighbor.agent.applyPreferenceText('只能坐右边')
    const before = emptyNeighbor.agent.getView()
    expect(emptyNeighbor.agent.adoptPlan('PRIMARY', before.revision, emptyNeighbor.clock.now).ok).toBe(true)
    expect(emptyNeighbor.agent.setNeighborPreference(true, 'hard', emptyNeighbor.clock.now).ok).toBe(true)
    const waiting = emptyNeighbor.agent.getView()
    expect(waiting.adopted).toBeNull()
    expect(waiting.primary).toBeNull()
    expect(waiting.state).toBe('WAITING')
    expect(waiting.explanation.title).toContain('硬性邻座条件')

    const conflict = adoptRight()
    expect(conflict.agent.setNeighborPreference(true, 'hard', conflict.clock.now).ok).toBe(true)
    const view = conflict.agent.getView()
    expect(view.adopted).toBeNull()
    expect(view.primary).toBeNull()
    expect(view.state).toBe('NEGOTIATING')
    expect(view.question?.map((item) => item.id)).toEqual(['allow_cross_region', 'refuse_cross_region'])
  })
})

describe('复核回归 P0-03 采用首选/备选后立即返回一致视图', () => {
  it('采用首选后视图立即变为已采用；重复点击旧修订号被拒绝', () => {
    const { agent, clock } = makeAgent()
    const initial = agent.getView()
    expect(initial.primary).not.toBeNull()
    const oldRevision = initial.revision
    const oldPlan = initial.primary!
    expect(agent.adoptPlan('PRIMARY', oldRevision, clock.now).ok).toBe(true)
    const adopted = agent.getView()
    expect(adopted.primary).toMatchObject({ role: 'ADOPTED', status: 'accepted' })
    expect(adopted.adopted?.cellIds).toEqual(oldPlan.cellIds)
    expect(adopted.explanation.title).toBe('已采用方案')
    expect(adopted.revision).toBeGreaterThan(oldRevision)
    expect(agent.adoptPlan('PRIMARY', oldRevision, clock.now)).toMatchObject({ ok: false, reason: 'STALE_PLAN' })
  })

  it('对比选 A 后改用备选立即切换已采用与首选，不保留旧采用卡片', () => {
    const { agent, clock } = makeAgent()
    agent.applyPreferenceText('我想坐教室右边，最好旁边没人')
    const comparing = agent.getView()
    expect(agent.answerQuestion('choose_a', comparing.revision, clock.now).ok).toBe(true)
    const afterA = agent.getView()
    expect(afterA.adopted?.cellIds).toEqual(['4-14'])
    const backup = afterA.backup
    expect(backup?.cellIds).toEqual(['6-14'])
    expect(agent.adoptPlan('BACKUP', backup!.revision, clock.now).ok).toBe(true)
    const afterBackup = agent.getView()
    expect(afterBackup.adopted?.cellIds).toEqual(['6-14'])
    expect(afterBackup.primary).toMatchObject({ role: 'ADOPTED', status: 'accepted' })
    expect(afterBackup.primary?.cellIds).toEqual(['6-14'])
    expect(afterBackup.backup).toBeNull()
    expect(afterBackup.explanation.title).toBe('已采用方案')
  })
})

describe('复核回归 P1-01 团队10间教室布局兼容与异常数据', () => {
  const layoutsPath = fileURLToPath(new URL('../../../../../../../deploy/local/layouts.json', import.meta.url))
  const layouts = JSON.parse(readFileSync(layoutsPath, 'utf8')) as Record<string, TeamLayout>

  it('团队10间布局均可单人推荐、区域偏好、避开，仅 B204 展示布局启用连座与参考点', () => {
    const entries = Object.entries(layouts)
    expect(entries).toHaveLength(10)
    for (const [roomId, layout] of entries) {
      const snapshot: GuideSnapshotInput = {
        layoutVersion: 1,
        latestCaptureTime: new Date(NOW).toISOString(),
        seats: layout.seats.map((seat, index) => ({
          seatKey: `anon_${roomId}_${index}`,
          x: seat.x,
          y: seat.y,
          displayState: 'FREE' as DisplayState,
          restricted: false,
        })),
      }
      const agent = new SeatGuideAgent({ roomId, date: '2026-12-28', slot: 'S3', memory: defaultGuideMemory(), now: () => NOW })
      expect(agent.onSnapshot(snapshot, NOW)).toBe(true)
      let view = agent.getView()
      expect(view.state).toBe('ACTIVE')
      expect(view.mappingError).toBeNull()
      expect(view.trustedAdjacency).toBe(roomId === 'B2-B204')
      expect(view.counts.free).toBe(layout.seats.length)
      expect(view.primary).not.toBeNull()
      expect(view.primary!.cellIds).toHaveLength(1)
      expect(view.power.points).toHaveLength(roomId === 'B2-B204' ? 2 : 0)

      expect(agent.setRegion('RIGHT', 'soft', NOW).ok).toBe(true)
      view = agent.getView()
      expect(view.primary?.regionMatches).toBe(true)

      const avoidId = view.primary!.cellIds[0]!
      expect(agent.avoidSeat(avoidId, NOW)).toBe(true)
      expect(agent.getView().avoidedCellIds).toContain(avoidId)
      expect(agent.getView().primary?.cellIds ?? []).not.toContain(avoidId)

      // 合法普通布局也支持全员落座后的换座。
      expect(agent.finishSeated(NOW).ok).toBe(true)
      expect(agent.requestReseat(1, undefined, NOW).ok).toBe(true)
      expect(agent.getView().primary).not.toBeNull()

      // 学生端视图不暴露内部 posId。
      const serialized = JSON.stringify(agent.getView())
      expect(serialized).not.toContain('P-B3B102')
      expect(serialized).not.toContain('P-B2B204')
    }
  })

  it('普通坐标地图多人须先同意不保证相邻，同意后给出区域方案', () => {
    for (const [roomId, layout] of Object.entries(layouts)) {
      const agent = new SeatGuideAgent({ roomId, date: '2026-12-28', slot: 'S3', memory: defaultGuideMemory(), now: () => NOW })
      const snapshot: GuideSnapshotInput = {
        layoutVersion: 1,
        latestCaptureTime: new Date(NOW).toISOString(),
        seats: layout.seats.map((seat, index) => ({
          seatKey: `tmp_${index}`,
          x: seat.x,
          y: seat.y,
          displayState: 'FREE' as DisplayState,
          restricted: false,
        })),
      }
      expect(agent.onSnapshot(snapshot, NOW)).toBe(true)
      expect(agent.setGroupSize(2, NOW).ok).toBe(true)
      let view = agent.getView()
      if (roomId === 'B2-B204') {
        expect(view.state).toBe('ACTIVE')
        expect(view.primary?.segmentCount).toBe(1)
        expect(view.primary?.cellIds).toHaveLength(2)
        continue
      }
      expect(view.state).toBe('NEGOTIATING')
      expect(view.question?.map((item) => item.id)).toEqual(['allow_non_adjacent', 'wait'])
      expect(view.primary).toBeNull()
      expect(agent.answerQuestion('allow_non_adjacent', view.revision, NOW).ok).toBe(true)
      view = agent.getView()
      expect(view.state).toBe('ACTIVE')
      expect(view.primary?.cellIds).toHaveLength(2)
      expect(view.explanation.title).toContain('不保证相邻')
      expect(view.primary?.neighborSummary).toContain('仅按区域和图上相对位置评估')
    }
  })

  it('重复坐标、重复临时键与非法坐标仍安全拒绝，不被当作合法未校准布局', () => {
    const team = layouts['B2-B204']!
    const base = team.seats.map((seat, index) => ({
      seatKey: `k_${index}`,
      x: seat.x,
      y: seat.y,
      displayState: 'FREE' as DisplayState,
      restricted: false,
    }))
    const cases: GuideSnapshotInput[] = [
      { layoutVersion: 1, latestCaptureTime: new Date(NOW).toISOString(), seats: base.map((seat, index) => index === 1 ? { ...seat, x: base[0]!.x, y: base[0]!.y } : seat) },
      { layoutVersion: 1, latestCaptureTime: new Date(NOW).toISOString(), seats: base.map((seat, index) => index === 1 ? { ...seat, seatKey: base[0]!.seatKey } : seat) },
      { layoutVersion: 1, latestCaptureTime: new Date(NOW).toISOString(), seats: base.map((seat, index) => index === 1 ? { ...seat, x: Number.NaN } : seat) },
    ]
    for (const snapshot of cases) {
      const agent = new SeatGuideAgent({ roomId: 'B2-B204', date: '2026-12-28', slot: 'S3', memory: defaultGuideMemory(), now: () => NOW })
      expect(agent.onSnapshot(snapshot, NOW)).toBe(false)
      expect(agent.getView().state).toBe('LAYOUT_UNSUPPORTED')
      expect(agent.getView().primary).toBeNull()
      expect(() => bindGuideBoard('B2-B204', snapshot, [TEMPLATE_V1])).toThrow()
    }
  })
})

describe('复核回归 P1-02 自然语言人数/到场/缺口/换座区分', () => {
  it('仅更新明确字段：总人数、已坐好、缺口与换座人数互不串改', () => {
    expect(parsePreferenceText('我们一共4个人')).toMatchObject({ groupSize: 4, matched: true })
    const seatedOnly = parsePreferenceText('已经坐好3人')
    expect(seatedOnly).toMatchObject({ seatedCount: 3, matched: true })
    expect(seatedOnly.groupSize).toBeUndefined()
    expect(parsePreferenceText('四个人，已经坐好三个人')).toMatchObject({ groupSize: 4, seatedCount: 3, matched: true })
    expect(parsePreferenceText('我们4个人，还差一个位置')).toMatchObject({ groupSize: 4, gap: 1, seatedCount: 3, matched: true })
    const reseat = parsePreferenceText('只有1个人需要换座')
    expect(reseat).toMatchObject({ reseatCount: 1, matched: true })
    expect(reseat.groupSize).toBeUndefined()
    expect(parsePreferenceText('我们十二个人，尽量坐在一起')).toMatchObject({ groupSize: 12, patch: { goalPriority: 'connect' }, matched: true })
    expect(parsePreferenceText('现在不需要旁边没人了').patch).toMatchObject({ neighborBothEmpty: false })
    expect(parsePreferenceText('不要右边，优先左边').patch).toMatchObject({ region: 'LEFT', regionLevel: 'soft' })
  })

  it('G8 已设4人后输入“已经坐好3人”保留总人数4并只补1席，不提前结束', () => {
    const { agent, clock } = makeAgent({ free: G8_FREE })
    expect(agent.setGroupSize(4, clock.now).ok).toBe(true)
    expect(agent.applyPreferenceText('已经坐好3人', clock.now).matched).toBe(true)
    const view = agent.getView()
    expect(view.objective).toMatchObject({ groupSize: 4, seatedCount: 3, needCount: 1 })
    expect(view.state).not.toBe('SEATED')
    expect(view.primary?.cellIds).toHaveLength(1)
  })

  it('全员已坐好后“只有1个人需要换座”只重开1席；“还差一个位置”按当前总人数换算', () => {
    const { agent, clock } = makeAgent({ free: G8_FREE })
    agent.setGroupSize(4, clock.now)
    expect(agent.finishSeated(clock.now).ok).toBe(true)
    expect(agent.applyPreferenceText('只有1个人需要换座', clock.now).matched).toBe(true)
    let view = agent.getView()
    expect(view.objective).toMatchObject({ groupSize: 4, seatedCount: 3, needCount: 1 })
    expect(view.state).not.toBe('SEATED')
    expect(view.primary?.cellIds).toHaveLength(1)

    const gap = makeAgent({ free: ALL_COORDS })
    gap.agent.setGroupSize(4, gap.clock.now)
    expect(gap.agent.applyPreferenceText('还差一个位置', gap.clock.now).matched).toBe(true)
    view = gap.agent.getView()
    expect(view.objective).toMatchObject({ groupSize: 4, seatedCount: 3, needCount: 1 })
  })

  it('十二人连座、取消邻座偏好、不要右边优先左边与歧义澄清', () => {
    const { agent, clock } = makeAgent({ free: ALL_COORDS })
    expect(agent.applyPreferenceText('我们十二个人，尽量坐在一起', clock.now).matched).toBe(true)
    let view = agent.getView()
    expect(view.objective.groupSize).toBe(12)
    expect(view.objective.goalPriority).toBe('connect')
    expect(view.primary?.cellIds).toHaveLength(12)

    agent.applyPreferenceText('最好旁边没人', clock.now)
    expect(agent.getView().objective.neighborBothEmpty).toBe(true)
    agent.applyPreferenceText('现在不需要旁边没人了', clock.now)
    expect(agent.getView().objective.neighborBothEmpty).toBe(false)

    agent.applyPreferenceText('不要右边，优先左边', clock.now)
    view = agent.getView()
    expect(view.objective).toMatchObject({ region: 'LEFT', regionLevel: 'soft' })

    const before = view.revision
    const ambiguous = agent.applyPreferenceText('我们4个人，已经坐好3人，还差2个位置', clock.now)
    expect(ambiguous.matched).toBe(false)
    expect(agent.getLastError()).toContain('不等于')
    expect(agent.getView().revision).toBe(before)
    expect(agent.getView().objective.groupSize).toBe(12)
  })
})

describe('复核回归 P1-04 等待后不重复追问相同问题', () => {
  it('P1 比较选择等待后无关变化/相同快照不重问；新增可行条件时直接推荐', () => {
    const { agent, clock, applySeats } = makeAgent()
    agent.applyPreferenceText('我想坐教室右边，最好旁边没人')
    let view = agent.getView()
    expect(view.state).toBe('COMPARING')
    expect(agent.answerQuestion('wait', view.revision, clock.now).ok).toBe(true)
    view = agent.getView()
    expect(view.state).toBe('WAITING')
    expect(view.question).toBeNull()

    clock.now += 1000
    applySeats(P1_FREE, 'state', { patch: { '1-1': { displayState: 'RESERVED_BY_ITEM' } } })
    view = agent.getView()
    expect(view.state).toBe('WAITING')
    expect(view.question).toBeNull()
    expect(view.comparison).toBeNull()
    expect(view.primary).toBeNull()

    applySeats(P1_FREE, 'state')
    expect(agent.getView().state).toBe('WAITING')
    expect(agent.getView().question).toBeNull()

    clock.now += 1000
    applySeats([...P1_FREE, [4, 13], [4, 15]], 'state')
    view = agent.getView()
    expect(view.state).toBe('ACTIVE')
    expect(view.primary).toMatchObject({ cellIds: ['4-14'], regionMatches: true, neighborSatisfied: true })
    expect(view.question).toBeNull()
  })

  it('G8 分排方案选择等待后相同/无关变化不重问；出现连续方案时直接推荐', () => {
    const { agent, clock, applySeats } = makeAgent({ free: G8_FREE })
    agent.setGroupSize(4, clock.now)
    agent.setRegion('RIGHT', 'hard', clock.now)
    let view = agent.getView()
    expect(view.state).toBe('NEGOTIATING')
    expect(view.question?.map((item) => item.id)).toEqual(['adopt_split', 'wait'])
    expect(agent.answerQuestion('wait', view.revision, clock.now).ok).toBe(true)
    view = agent.getView()
    expect(view.state).toBe('WAITING')
    expect(view.primary).toBeNull()

    clock.now += 1000
    applySeats(G8_FREE, 'state', { patch: { '1-1': { displayState: 'RESERVED_BY_ITEM' } } })
    view = agent.getView()
    expect(view.state).toBe('WAITING')
    expect(view.question).toBeNull()
    expect(view.primary).toBeNull()

    clock.now += 1000
    applySeats([...G8_FREE, [4, 13], [4, 14], [4, 15], [4, 16]], 'state')
    view = agent.getView()
    expect(view.state).toBe('ACTIVE')
    expect(view.primary?.cellIds).toEqual(['4-13', '4-14', '4-15', '4-16'])
    expect(view.question).toBeNull()
  })

  it('新任务清除等待记录；拒绝跨区在相同快照下保持等待', () => {
    const { agent, clock, applySnapshot } = makeAgent()
    agent.applyPreferenceText('我想坐教室右边，最好旁边没人')
    let view = agent.getView()
    agent.answerQuestion('wait', view.revision, clock.now)
    expect(agent.getView().state).toBe('WAITING')

    agent.finishSeated(clock.now)
    expect(agent.beginNewTask(clock.now)).toBe(true)
    clock.now += 1000
    applySnapshot(P1_FREE)
    expect(agent.getView().objective.region).toBe('ANY')
    agent.applyPreferenceText('我想坐教室右边，最好旁边没人', clock.now)
    expect(agent.getView().state).toBe('COMPARING')

    const h = makeAgent()
    h.agent.applyPreferenceText('我想坐教室右边，最好旁边没人')
    const c = h.agent.getView()
    h.agent.answerQuestion('choose_a', c.revision, h.clock.now)
    h.clock.now += 1000
    h.applySeats(P1_FREE, 'restriction', { restricted: [[4, 14]] })
    const remaining = h.agent.getView()
    expect(remaining.primary?.cellIds).toEqual(['6-14'])
    expect(h.agent.adoptPlan('PRIMARY', remaining.revision, h.clock.now).ok).toBe(true)
    h.agent.avoidSeat('6-14', h.clock.now)
    const cross = h.agent.getView()
    expect(cross.question?.map((item) => item.id)).toEqual(['allow_cross_region', 'refuse_cross_region'])
    h.agent.answerQuestion('refuse_cross_region', cross.revision, h.clock.now)
    h.clock.now += 1000
    h.applySeats(P1_FREE, 'state', { restricted: [[4, 14]] })
    expect(h.agent.getView().state).toBe('WAITING')
    expect(h.agent.getView().question).toBeNull()
    expect(h.agent.getView().primary).toBeNull()
  })
})

describe('结构化建议：reseatCount 与 gap 统一支持（在线/离线对齐）', () => {
  it('全员落座后模型建议 reseatCount=1 可按最新快照重开 1 席，超龄则拒绝', () => {
    const { agent, clock } = makeAgent({ free: G8_FREE })
    agent.setGroupSize(4, clock.now)
    expect(agent.finishSeated(clock.now).ok).toBe(true)
    expect(agent.applyPreferenceSuggestion({ reseatCount: 1, patch: {}, clarification: null }, clock.now).ok).toBe(true)
    const view = agent.getView()
    expect(view.state).toBe('ACTIVE')
    expect(view.objective).toMatchObject({ groupSize: 4, seatedCount: 3, needCount: 1 })
    expect(view.primary?.cellIds).toHaveLength(1)

    const stale = makeAgent({ free: G8_FREE })
    stale.agent.setGroupSize(4, stale.clock.now)
    stale.agent.finishSeated(stale.clock.now)
    stale.clock.now += 90_001
    const blocked = stale.agent.applyPreferenceSuggestion({ reseatCount: 1, patch: {}, clarification: null }, stale.clock.now)
    expect(blocked).toMatchObject({ ok: false, reason: 'STALE_DATA' })
    expect(stale.agent.getView().state).toBe('SUSPENDED')
  })

  it('模型建议 gap=2 按当前总人数换算已坐好人数，冲突或越界时拒绝', () => {
    const { agent, clock } = makeAgent({ free: G8_FREE })
    agent.setGroupSize(4, clock.now)
    expect(agent.applyPreferenceSuggestion({ gap: 2, patch: {}, clarification: null }, clock.now).ok).toBe(true)
    expect(agent.getView().objective).toMatchObject({ groupSize: 4, seatedCount: 2, needCount: 2 })
    expect(agent.applyPreferenceSuggestion({ gap: 5, patch: {}, clarification: null }, clock.now)).toMatchObject({
      ok: false, reason: 'SEATED_EXCEEDS_GROUP',
    })
    expect(agent.applyPreferenceSuggestion({ reseatCount: 1, gap: 2, patch: {}, clarification: null }, clock.now)).toMatchObject({
      ok: false, reason: 'CONFLICTING_NUMBERS',
    })
  })
})
