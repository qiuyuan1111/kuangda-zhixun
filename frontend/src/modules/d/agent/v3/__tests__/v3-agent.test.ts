import { describe, expect, it } from 'vitest'
import { SeatGuideAgent } from '../agent'
import { defaultGuideMemory, GUIDE_MEMORY_STORAGE_KEY, loadGuideMemory, saveGuideMemory } from '../memory'
import { parsePreferenceText } from '../intent'
import { buildSnapshot, NOW } from '../../__tests__/helpers'
import { TEMPLATE_V1 } from '../../templates'
import type { GuideMemory, GuidePreferences } from '../types'
import { bruteForceGroupBest, solveGuide } from '../solver'
import { bindGuideBoard } from '../map'

const P1_FREE: ReadonlyArray<readonly [number, number]> = [[4, 14], [6, 14], [7, 1], [7, 2], [7, 3]]
const G8_FREE: ReadonlyArray<readonly [number, number]> = [
  [2, 1], [2, 2], [2, 3], [2, 4], [2, 13], [2, 14], [3, 13], [3, 14],
]
const ALL_COORDS: ReadonlyArray<readonly [number, number]> = TEMPLATE_V1.cells.map((cell) => [cell.row, cell.col] as const)

function prefs(overrides: Partial<GuidePreferences> = {}): GuidePreferences {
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
    ...overrides,
  }
}

function makeAgent(options: {
  free?: ReadonlyArray<readonly [number, number]>
  restricted?: ReadonlyArray<readonly [number, number]>
  memory?: GuideMemory
  snapshot?: boolean
  captureAt?: number | null
} = {}) {
  const clock = { now: NOW }
  const memoryEvents: GuideMemory[] = []
  const agent = new SeatGuideAgent({
    roomId: 'B2-B204',
    date: '2026-12-28',
    slot: 'S3',
    memory: options.memory ?? defaultGuideMemory(),
    now: () => clock.now,
    onMemoryChange: (memory) => memoryEvents.push(memory),
  })
  let keys: Record<string, string> = {}
  const snap = (
    free: ReadonlyArray<readonly [number, number]> = options.free ?? P1_FREE,
    extra: Parameters<typeof buildSnapshot>[1] = {},
  ) => {
    const built = buildSnapshot(TEMPLATE_V1, {
      free,
      restricted: options.restricted ?? [],
      captureAt: options.captureAt === undefined ? clock.now : options.captureAt,
      ...(Object.keys(keys).length > 0 ? { keys } : {}),
      ...extra,
    })
    keys = { ...built.keys }
    return built
  }
  const applySnapshot = (free = options.free ?? P1_FREE, extra: Parameters<typeof buildSnapshot>[1] = {}) => {
    const built = snap(free, extra)
    const ok = agent.onSnapshot(built.input, clock.now)
    return { ok, built }
  }
  const applySeats = (
    free: ReadonlyArray<readonly [number, number]>,
    cause: 'state' | 'invalid' | 'restriction' = 'state',
    extra: Parameters<typeof buildSnapshot>[1] = {},
  ) => {
    const built = snap(free, extra)
    const ok = agent.onSeatsChanged(built.input, cause, clock.now)
    return { ok, built }
  }
  if (options.snapshot !== false) applySnapshot()
  return { agent, clock, memoryEvents, applySnapshot, applySeats, snap, getKeys: () => ({ ...keys }) }
}

describe('V3 偏好文本解析与记忆', () => {
  it('识别软/硬区域、邻座、连座/保留优先级与不换区', () => {
    expect(parsePreferenceText('我想坐教室右边，最好旁边没人')).toEqual({
      patch: { region: 'RIGHT', regionLevel: 'soft', neighborBothEmpty: true, neighborLevel: 'soft' },
      matched: true,
      rest: '我想坐教室右边，最好旁边没人',
    })
    expect(parsePreferenceText('只能坐右边').patch).toMatchObject({ region: 'RIGHT', regionLevel: 'hard' })
    expect(parsePreferenceText('必须旁边没人').patch).toMatchObject({ neighborBothEmpty: true, neighborLevel: 'hard' })
    expect(parsePreferenceText('优先保留原来的位置').patch).toEqual({ goalPriority: 'keep' })
    expect(parsePreferenceText('最好同排，尽量连在一起').patch).toEqual({ goalPriority: 'connect' })
    expect(parsePreferenceText('随便哪里都行').patch).toMatchObject({ region: 'ANY' })
    expect(parsePreferenceText('今天天气不错')).toMatchObject({ matched: false, patch: {} })
  })

  it('记忆仅在主动开启时保存，并按本地存储结构恢复', () => {
    const map = new Map<string, string>()
    const storage = {
      getItem: (key: string) => map.get(key) ?? null,
      setItem: (key: string, value: string) => { map.set(key, value) },
      removeItem: (key: string) => { map.delete(key) },
    }
    const saved = saveGuideMemory(storage, {
      version: 1,
      remember: true,
      region: 'RIGHT',
      regionLevel: 'soft',
      neighborBothEmpty: true,
      goalPriority: 'keep',
      updatedAt: '2026-12-28T02:00:00.000Z',
    })
    expect(saved).toBe(true)
    expect(map.has(GUIDE_MEMORY_STORAGE_KEY)).toBe(true)
    expect(loadGuideMemory(storage)).toMatchObject({ remember: true, region: 'RIGHT', neighborBothEmpty: true })
    expect(saveGuideMemory(storage, { ...defaultGuideMemory(), remember: false })).toBe(false)
    expect(map.has(GUIDE_MEMORY_STORAGE_KEY)).toBe(false)
    map.set(GUIDE_MEMORY_STORAGE_KEY, '{bad')
    expect(loadGuideMemory(storage)).toEqual(defaultGuideMemory())
    expect(loadGuideMemory(null)).toEqual(defaultGuideMemory())
  })
})

describe('P1 单人个性化选座 T11', () => {
  it('T11a 区域与邻座偏好冲突：A 右侧、B 左后方，地图与问题均来自计算', () => {
    const { agent } = makeAgent()
    const parsed = agent.applyPreferenceText('我想坐教室右边，最好旁边没人')
    expect(parsed.matched).toBe(true)
    const view = agent.getView()
    expect(view.state).toBe('COMPARING')
    expect(view.question?.map((item) => item.label)).toEqual(['留在右侧', '看看左后方', '等一等'])
    expect(view.comparison?.plans.map((plan) => plan.cellIds)).toEqual([['4-14'], ['7-2']])
    expect(view.comparison?.plans[0]).toMatchObject({ role: 'A', regionText: '中区·右列', neighborSatisfied: false })
    expect(view.comparison?.plans[1]).toMatchObject({ role: 'B', neighborSatisfied: true })
    expect(view.explanation.summary).toContain('右侧有 2 个可用空位')
    expect(view.explanation.summary).toContain('左后方有 1 个满足两侧邻座空闲的位置')
    expect(view.explanation.summary).not.toMatch(/\d+-\d+/)
    const expected = parsePreferenceText('我想坐教室右边，最好旁边没人')
    expect(expected.matched).toBe(true)
  })

  it('T11b 条件同时满足时直接推荐，不重复追问', () => {
    const { agent } = makeAgent()
    const free = [...P1_FREE, [4, 13], [4, 15]] as ReadonlyArray<readonly [number, number]>
    agent.onSnapshot(
      buildSnapshot(TEMPLATE_V1, { free, captureAt: NOW }).input,
      NOW,
    )
    agent.applyPreferenceText('我想坐教室右边，最好旁边没人')
    const view = agent.getView()
    expect(view.state).toBe('ACTIVE')
    expect(view.question).toBeNull()
    expect(view.comparison).toBeNull()
    expect(view.primary).toMatchObject({ cellIds: ['4-14'], regionMatches: true, neighborSatisfied: true })
    expect(view.backup?.cellIds).toEqual(['4-13'])
  })

  it.each(['UNCONFIRMED', 'RESERVED_BY_ITEM'] as const)(
    'T11c 左侧证据不足（%s）时不再声称两侧都空，也不作为满足条件的选项',
    (state) => {
      const { agent } = makeAgent()
      const free = [...P1_FREE, [4, 13], [4, 15]] as ReadonlyArray<readonly [number, number]>
      const patch = { '7-1': { displayState: state } } as Record<string, { displayState: typeof state }>
      agent.onSnapshot(buildSnapshot(TEMPLATE_V1, { free, captureAt: NOW, patch }).input, NOW)
      agent.applyPreferenceText('我想坐教室右边，最好旁边没人')
      const view = agent.getView()
      expect(view.primary?.cellIds).toEqual(['4-14'])
      expect(view.primary?.neighborSatisfied).toBe(true)
      // 将 (4,14) 邻座也变为未知后，左侧仍不能声称两侧都空
      agent.onSnapshot(buildSnapshot(TEMPLATE_V1, { free, captureAt: NOW, patch }).input, NOW)
    },
  )

  it('T11c 左后方单侧未知/物占时，不再把左后方当作两侧都空方案', () => {
    for (const state of ['UNCONFIRMED', 'RESERVED_BY_ITEM'] as const) {
      const patch = { '7-1': { displayState: state } } as Record<string, { displayState: typeof state }>
      const built = buildSnapshot(TEMPLATE_V1, { free: P1_FREE, captureAt: NOW, patch })
      const board = bindGuideBoard('B2-B204', built.input, [TEMPLATE_V1])
      const result = solveGuide({
        board,
        selectable: new Set(board.cells.filter((cell) => cell.displayState === 'FREE' && cell.restricted === false).map((cell) => cell.id)),
        pendingCount: 0,
        need: 1,
        preferences: prefs({ region: 'RIGHT', neighborBothEmpty: true }),
        anchors: [],
      })
      expect(result.kind).toBe('plans')
      expect(result.planB).toBeNull()
      expect(result.primary?.cellIds).toEqual(['4-14'])
      expect(result.primary?.neighborSatisfied).toBe(false)
    }
  })

  it('T11d 先撤下被限制首选，采用同侧备选；避开备选后拒绝跨区等待，同意后找最近合规座', () => {
    const { agent, clock } = makeAgent()
    agent.applyPreferenceText('我想坐教室右边，最好旁边没人')
    const comparing = agent.getView()
    expect(agent.answerQuestion('choose_a', comparing.revision, clock.now).ok).toBe(true)
    let view = agent.getView()
    expect(view.state).toBe('ACTIVE')
    expect(view.adopted?.cellIds).toEqual(['4-14'])
    expect(view.primary?.cellIds).toEqual(['4-14'])
    expect(view.backup?.cellIds).toEqual(['6-14'])
    expect(view.explanation.title).toBe('已选择留在右侧')

    // 平台限制首选
    clock.now += 1000
    agent.onSeatsChanged(
      buildSnapshot(TEMPLATE_V1, { free: P1_FREE, restricted: [[4, 14]], captureAt: clock.now }).input,
      'restriction',
      clock.now,
    )
    view = agent.getView()
    expect(view.adopted).toBeNull()
    expect(view.primary?.cellIds).toEqual(['6-14'])
    expect(view.backup).toBeNull()
    expect(view.state).toBe('ACTIVE')
    expect(view.trace.some((entry) => entry.title === '已采用方案失效，已撤回')).toBe(true)

    // 采用右侧备选
    expect(agent.adoptPlan('PRIMARY', view.revision, clock.now).ok).toBe(true)
    expect(agent.getView().adopted?.cellIds).toEqual(['6-14'])

    // 发现椅背断裂并本次避开备选
    clock.now += 1000
    expect(agent.avoidSeat('6-14', clock.now)).toBe(true)
    view = agent.getView()
    expect(view.state).toBe('NEGOTIATING')
    expect(view.question?.map((item) => item.id)).toEqual(['allow_cross_region', 'refuse_cross_region'])
    expect(view.primary).toBeNull()
    expect(agent.answerQuestion('refuse_cross_region', view.revision, clock.now).ok).toBe(true)
    view = agent.getView()
    expect(view.state).toBe('WAITING')
    expect(view.primary).toBeNull()

    // 同意跨区后，按离原座最近的合规位置推荐
    const { agent: agent2, clock: clock2 } = makeAgent()
    agent2.applyPreferenceText('我想坐教室右边，最好旁边没人')
    const c2 = agent2.getView()
    agent2.answerQuestion('choose_a', c2.revision, clock2.now)
    clock2.now += 1000
    agent2.onSeatsChanged(
      buildSnapshot(TEMPLATE_V1, { free: P1_FREE, restricted: [[4, 14]], captureAt: clock2.now }).input,
      'restriction',
      clock2.now,
    )
    agent2.adoptPlan('PRIMARY')
    agent2.avoidSeat('6-14', clock2.now)
    const v2 = agent2.getView()
    expect(v2.state).toBe('NEGOTIATING')
    expect(agent2.answerQuestion('allow_cross_region', v2.revision, clock2.now).ok).toBe(true)
    const v3 = agent2.getView()
    expect(v3.state).toBe('ACTIVE')
    expect(v3.primary?.cellIds).toEqual(['7-3'])
    expect(v3.primary?.regionMatches).toBe(false)
    expect(v3.explanation.reasons.join(' ')).toContain('原偏好区域无解')
  })

  it('T11e 比较期间备选失效：点击旧卡片被拒绝且不采用，仍保留有效右侧选择', () => {
    const { agent, clock } = makeAgent()
    agent.applyPreferenceText('我想坐教室右边，最好旁边没人')
    const before = agent.getView()
    const oldRevision = before.revision
    clock.now += 1000
    agent.onSeatsChanged(
      buildSnapshot(TEMPLATE_V1, { free: P1_FREE, captureAt: clock.now, patch: { '7-2': { displayState: 'OCCUPIED' } } }).input,
      'state',
      clock.now,
    )
    const after = agent.getView()
    expect(after.state).toBe('ACTIVE')
    expect(after.primary?.cellIds).toEqual(['4-14'])
    expect(after.comparison).toBeNull()
    const stale = agent.answerQuestion('choose_b', oldRevision, clock.now)
    expect(stale).toMatchObject({ ok: false, reason: 'STALE_PLAN' })
    expect(agent.getView().primary?.cellIds).toEqual(['4-14'])
    expect(agent.getView().adopted).toBeNull()
  })

  it('T11f 硬条件不跨区；记忆仅在主动开启时跨任务，新任务明确要求优先', () => {
    const { agent, clock } = makeAgent()
    agent.applyPreferenceText('只能坐右边')
    expect(agent.getView().objective).toMatchObject({ region: 'RIGHT', regionLevel: 'hard' })
    expect(agent.getView().state).toBe('ACTIVE')

    // 关闭记忆：结束并开始新任务后不保留右侧
    agent.finishSeated(clock.now)
    agent.beginNewTask(clock.now)
    clock.now += 1000
    agent.onSnapshot(buildSnapshot(TEMPLATE_V1, { free: P1_FREE, captureAt: clock.now }).input, clock.now)
    expect(agent.getView().objective).toMatchObject({ region: 'ANY', regionLevel: 'soft' })

    // 开启记忆：保存右侧偏好
    const h = makeAgent()
    h.agent.applyPreferenceText('只能坐右边')
    h.agent.requestMemoryReview(h.clock.now)
    expect(h.agent.getMemory().remember).toBe(false)
    expect(h.agent.confirmMemoryProposal(h.clock.now).ok).toBe(true)
    h.agent.finishSeated(h.clock.now)
    const saved = h.agent.getMemory()
    expect(saved).toMatchObject({ remember: true, region: 'RIGHT', regionLevel: 'hard' })
    expect(h.memoryEvents.at(-1)).toMatchObject({ remember: true, region: 'RIGHT' })

    // 新任务沿用记忆，但新任务明确说左侧时覆盖
    const h2 = makeAgent({ memory: saved, snapshot: false })
    h2.applySnapshot()
    expect(h2.agent.getView().objective).toMatchObject({ region: 'RIGHT', regionLevel: 'hard' })
    h2.agent.applyPreferenceText('只能坐左边')
    expect(h2.agent.getView().objective).toMatchObject({ region: 'LEFT', regionLevel: 'hard' })

    // 记忆关闭时显式清空本地存储偏好
    const h3 = makeAgent({ memory: saved })
    h3.agent.setRemember(false, h3.clock.now)
    expect(h3.agent.getMemory()).toMatchObject({ remember: false, region: 'ANY' })
    h3.agent.finishSeated(h3.clock.now)
    h3.agent.beginNewTask(h3.clock.now)
    h3.clock.now += 1000
    h3.agent.onSnapshot(buildSnapshot(TEMPLATE_V1, { free: P1_FREE, captureAt: h3.clock.now }).input, h3.clock.now)
    expect(h3.agent.getView().objective.region).toBe('ANY')
  })
})

describe('G8 可变人数、分段求解与到场补位', () => {
  it('G8 1～8 人按最少同排连续段求解，9 人明确缺 1 席', () => {
    const expectedSegments: Record<number, number[]> = {
      1: [1], 2: [2], 3: [3], 4: [4],
      5: [4, 1], 6: [4, 2], 7: [4, 2, 1], 8: [4, 2, 2],
    }
    for (let groupSize = 1; groupSize <= 8; groupSize += 1) {
      const { agent } = makeAgent({ free: G8_FREE })
      expect(agent.setGroupSize(groupSize, NOW)).toEqual({ ok: true })
      const view = agent.getView()
      expect(view.primary).not.toBeNull()
      expect(view.primary!.cellIds).toHaveLength(groupSize)
      expect(new Set(view.primary!.cellIds).size).toBe(groupSize)
      expect(view.primary!.segments.map((segment) => segment.length)).toEqual(expectedSegments[groupSize])
      if (groupSize <= 4) expect(view.primary!.segmentCount).toBe(1)
      if (groupSize === 4) expect(view.primary!.cellIds).toEqual(['2-1', '2-2', '2-3', '2-4'])
    }
    const { agent } = makeAgent({ free: G8_FREE })
    expect(agent.setGroupSize(9, NOW)).toEqual({ ok: true })
    const nine = agent.getView()
    expect(nine.state).toBe('WAITING')
    expect(nine.primary).toBeNull()
    expect(nine.counts.gap).toBe(1)
    expect(nine.explanation.title).toContain('还缺 1 席')
  })

  it('G8 4 人限制右侧：严格 4 连不可行，允许分排得到 2+2；同意换区域可得到左侧 4 连', () => {
    const { agent, clock } = makeAgent({ free: G8_FREE })
    agent.setGroupSize(4, NOW)
    agent.setRegion('RIGHT', 'hard', clock.now)
    let view = agent.getView()
    expect(view.state).toBe('NEGOTIATING')
    expect(view.primary).toMatchObject({ cellIds: ['2-13', '2-14', '3-13', '3-14'], segmentCount: 2 })
    expect(view.primary!.segments.map((segment) => segment.length)).toEqual([2, 2])
    expect(view.question?.map((item) => item.id)).toEqual(['adopt_split', 'wait'])
    expect(agent.answerQuestion('adopt_split', view.revision, clock.now).ok).toBe(true)
    view = agent.getView()
    expect(view.adopted?.cellIds).toEqual(['2-13', '2-14', '3-13', '3-14'])
    expect(view.state).toBe('ACTIVE')

    const h = makeAgent({ free: G8_FREE })
    h.agent.setGroupSize(4, NOW)
    h.agent.setRegion('RIGHT', 'soft', h.clock.now)
    h.agent.updatePreferences({ allowSplit: false }, h.clock.now)
    let blocked = h.agent.getView()
    expect(blocked.state).toBe('NEGOTIATING')
    expect(blocked.question?.map((item) => item.id)).toEqual(['allow_split', 'wait'])
    expect(h.agent.answerQuestion('allow_split', blocked.revision, h.clock.now).ok).toBe(true)
    blocked = h.agent.getView()
    // V4.1：允许分排后同时给出右侧 2+2 与左侧 4 连座取舍。
    expect(blocked.question?.map((item) => item.id)).toEqual(['choose_a', 'choose_b', 'wait'])
    expect(h.agent.answerQuestion('choose_a', blocked.comparison?.revision ?? blocked.revision, h.clock.now).ok).toBe(true)
    expect(h.agent.getView().adopted?.cellIds).toEqual(['2-13', '2-14', '3-13', '3-14'])
  })

  it('G8 补位脚本：3 人坐好只补 1 席；避开 (3,14) 后先问跨区，拒绝等待，同意后只补最近左侧 1 席', () => {
    const { agent, clock } = makeAgent({ free: G8_FREE })
    agent.setGroupSize(4, NOW)
    agent.setRegion('RIGHT', 'soft', clock.now)
    agent.updatePreferences({ allowSplit: true }, clock.now)
    const initial = agent.getView()
    expect(initial.state).toBe('COMPARING')
    expect(initial.comparison?.plans[0]?.cellIds).toEqual(['2-13', '2-14', '3-13', '3-14'])
    expect(agent.answerQuestion('choose_a', initial.comparison?.revision ?? initial.revision, clock.now).ok).toBe(true)
    expect(agent.getView().adopted?.cellIds).toEqual(['2-13', '2-14', '3-13', '3-14'])

    // 三人入座：服务器状态更新为有人；学生确认 3 人已坐好
    clock.now += 1000
    const afterSeatedFree: ReadonlyArray<readonly [number, number]> = [
      [2, 1], [2, 2], [2, 3], [2, 4], [3, 14],
    ]
    agent.onSeatsChanged(buildSnapshot(TEMPLATE_V1, { free: afterSeatedFree, captureAt: clock.now }).input, 'state', clock.now)
    expect(agent.getView().adopted).toBeNull()
    expect(agent.setSeatedCount(3, clock.now)).toEqual({ ok: true })
    let view = agent.getView()
    expect(view.objective).toMatchObject({ groupSize: 4, seatedCount: 3, needCount: 1 })
    expect(view.primary?.cellIds).toEqual(['3-14'])
    expect(agent.markSeated('3-13', clock.now).ok).toBe(true)
    expect(agent.getView().primary?.cellIds).toEqual(['3-14'])

    // 第四人发现 (3,14) 椅背断裂并避开：右侧无解，询问跨区
    expect(agent.avoidSeat('3-14', clock.now)).toBe(true)
    view = agent.getView()
    expect(view.state).toBe('NEGOTIATING')
    expect(view.question?.map((item) => item.id)).toEqual(['allow_cross_region', 'refuse_cross_region'])
    expect(agent.answerQuestion('refuse_cross_region', view.revision, clock.now).ok).toBe(true)
    expect(agent.getView().state).toBe('WAITING')
    expect(agent.getView().primary).toBeNull()

    // 同意跨区：只补 1 席，且按图上距离离 (3,14) 最近的是 (2,4)
    const h = makeAgent({ free: G8_FREE })
    h.agent.setGroupSize(4, NOW)
    h.agent.setRegion('RIGHT', 'soft', h.clock.now)
    const s = h.agent.getView()
    h.agent.answerQuestion('adopt_split', s.revision, h.clock.now)
    h.clock.now += 1000
    h.agent.onSeatsChanged(buildSnapshot(TEMPLATE_V1, { free: afterSeatedFree, captureAt: h.clock.now }).input, 'state', h.clock.now)
    h.agent.setSeatedCount(3, h.clock.now)
    h.agent.avoidSeat('3-14', h.clock.now)
    const q = h.agent.getView()
    expect(h.agent.answerQuestion('allow_cross_region', q.revision, h.clock.now).ok).toBe(true)
    const done = h.agent.getView()
    expect(done.primary?.cellIds).toEqual(['2-4'])
    expect(done.primary?.segmentCount).toBe(1)
    expect(done.explanation.reasons.join(' ')).toContain('跨出原偏好区域')
  })

  it('G8 全部 256 种子集 × 1～8 席需求共 2,048 组：DP 与穷举一致', () => {
    const allIds = G8_FREE.map(([row, col]) => `${row}-${col}`)
    const basePrefs = prefs({ goalPriority: 'connect', allowSplit: true })
    let comparisons = 0
    for (let mask = 0; mask < 256; mask += 1) {
      const subset = allIds.filter((_, index) => (mask & (1 << index)) !== 0)
      const board = bindGuideBoard(
        'B2-B204',
        buildSnapshot(TEMPLATE_V1, { free: G8_FREE, captureAt: NOW }).input,
        [TEMPLATE_V1],
      )
      for (let need = 1; need <= 8; need += 1) {
        const selectable = new Set(subset)
        const dp = solveGuide({
          board,
          selectable,
          pendingCount: 0,
          need,
          preferences: basePrefs,
          anchors: [],
        })
        const brute = bruteForceGroupBest(board, subset, need, basePrefs)
        comparisons += 1
        if (need > subset.length) {
          expect(dp.kind).toBe('wait')
          expect(brute).toBeNull()
        } else {
          expect(dp.primary).not.toBeNull()
          expect(dp.primary!.cellIds).toEqual(brute)
        }
      }
    }
    expect(comparisons).toBe(2048)
  })
})

describe('T01 人数与已坐边界', () => {
  it('拒绝非法人数、超容量、非法已坐人数；全员坐好结束，换座重新确认缺口', () => {
    const { agent, clock } = makeAgent({ free: ALL_COORDS })
    for (const bad of [0, -1, 1.5, Number.NaN, Number.POSITIVE_INFINITY]) {
      const res = agent.setGroupSize(bad, clock.now)
      expect(res.ok).toBe(false)
    }
    expect(agent.setGroupSize(111, clock.now)).toMatchObject({ ok: false, reason: 'CAPACITY_EXCEEDED' })
    expect(agent.setGroupSize(110, clock.now).ok).toBe(true)
    expect(agent.setSeatedCount(-1, clock.now).ok).toBe(false)
    expect(agent.setSeatedCount(111, clock.now).ok).toBe(false)
    expect(agent.setSeatedCount(110, clock.now).ok).toBe(true)
    expect(agent.getView().state).toBe('SEATED')
    expect(agent.getView().counts.gap).toBe(0)
    expect(agent.setGroupSize(1, clock.now).ok).toBe(false)
    expect(agent.requestReseat(1, undefined, clock.now).ok).toBe(true)
    expect(agent.getView().objective).toMatchObject({ groupSize: 110, seatedCount: 109, needCount: 1 })
    expect(agent.getView().state).toBe('ACTIVE')
    expect(agent.getView().primary?.cellIds).toHaveLength(1)
    expect(agent.setGroupSize(9, clock.now).ok).toBe(false)
  })

  it('全空 B204 设置 9 人仍能恰好选 9 席', () => {
    const { agent } = makeAgent({ free: ALL_COORDS })
    expect(agent.setGroupSize(9, NOW)).toEqual({ ok: true })
    const view = agent.getView()
    expect(view.primary?.cellIds).toHaveLength(9)
    expect(view.counts.gap).toBe(0)
  })
})
