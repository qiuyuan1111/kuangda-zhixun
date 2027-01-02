import { describe, expect, it } from 'vitest'
import { SeatGuideAgent } from '../agent'
import { defaultGuideMemory, sanitizeGuideMemory } from '../memory'
import { parsePreferenceText } from '../intent'
import { bindGuideBoard } from '../map'
import { FACILITY_CONFIGS, powerPointViews, resolvePowerMap } from '../facilities'
import { resetSolverStats, getSolverStats } from '../solver'
import { TEMPLATE_V1, TEMPLATE_V2 } from '../../templates'
import { LayoutMappingError } from '../../types'
import { buildSnapshot, NOW } from '../../__tests__/helpers'
import type { GuideMemory, GuideSnapshotInput } from '../types'

const P1_FREE: ReadonlyArray<readonly [number, number]> = [[4, 14], [6, 14], [7, 1], [7, 2], [7, 3]]
const G8_FREE: ReadonlyArray<readonly [number, number]> = [
  [2, 1], [2, 2], [2, 3], [2, 4], [2, 13], [2, 14], [3, 13], [3, 14],
]
const POWER_FREE: ReadonlyArray<readonly [number, number]> = [[9, 6], [9, 7], [9, 8], [9, 9], [9, 11]]

function snapshotOf(free: ReadonlyArray<readonly [number, number]>, now = NOW, extra: Parameters<typeof buildSnapshot>[1] = {}): GuideSnapshotInput {
  return buildSnapshot(TEMPLATE_V1, { free, captureAt: now, ...extra }).input
}

function makeAgent(options: { free?: ReadonlyArray<readonly [number, number]>; memory?: GuideMemory; snapshot?: boolean; templates?: typeof TEMPLATE_V1[] } = {}) {
  const clock = { now: NOW }
  const memoryEvents: GuideMemory[] = []
  const agent = new SeatGuideAgent({
    roomId: 'B2-B204',
    date: '2026-12-28',
    slot: 'S3',
    memory: options.memory ?? defaultGuideMemory(),
    now: () => clock.now,
    onMemoryChange: (memory) => memoryEvents.push(memory),
    ...(options.templates ? { templates: options.templates } : {}),
  })
  const applySnapshot = (free = options.free ?? P1_FREE, extra: Parameters<typeof buildSnapshot>[1] = {}) => {
    const ok = agent.onSnapshot(snapshotOf(free, clock.now, extra), clock.now)
    return ok
  }
  const applySeats = (free = options.free ?? P1_FREE, cause: 'state' | 'invalid' | 'restriction' = 'state', extra: Parameters<typeof buildSnapshot>[1] = {}) => {
    return agent.onSeatsChanged(snapshotOf(free, clock.now, extra), cause, clock.now)
  }
  if (options.snapshot !== false) applySnapshot()
  return { agent, clock, memoryEvents, applySnapshot, applySeats }
}

describe('AG-17 后墙插座参考位置与地图数据', () => {
  it('B2-B204 v1 两参考点固定在中间座区最后一排左右端，端席有人/受限/状态变化不移动', () => {
    const real = makeAgent({ free: POWER_FREE })
    const view = real.agent.getView()
    expect(view.power.available).toBe(true)
    expect(view.power.points.map((point) => [point.side, point.row, point.col, point.frontCellId])).toEqual([
      ['LEFT', 9, 6, '9-6'],
      ['RIGHT', 9, 11, '9-11'],
    ])
    expect(view.power.points.every((point) => point.status === 'COMMON_UNVERIFIED')).toBe(true)
    expect(view.power.points.every((point) => point.statusLabel.includes('待现场确认'))).toBe(true)
    expect(view.power.points.map((point) => point.nearCellIds)).toEqual([['9-7'], ['9-10']])
    expect(view.power.points.map((point) => point.label)).toEqual(['中间座区后墙左端', '中间座区后墙右端'])
    expect(view.power.sourceNote).toContain('待现场确认')

    real.clock.now += 1000
    real.applySeats(POWER_FREE, 'state', { restricted: [[9, 6]] })
    const restricted = real.agent.getView()
    expect(restricted.power.points.map((point) => [point.row, point.col])).toEqual([[9, 6], [9, 11]])
    expect(restricted.power.points[0]!.frontStateLabel).toContain('暂停推荐')
    real.clock.now += 1000
    real.applySeats([[9, 7], [9, 8], [9, 9], [9, 11]], 'state')
    const occupied = real.agent.getView()
    expect(occupied.power.points.map((point) => [point.row, point.col])).toEqual([[9, 6], [9, 11]])
    expect(occupied.power.points[0]!.frontStateLabel).toContain('有人')
    expect(occupied.counts.available).toBe(4)
  })

  it('未配置版本、普通坐标地图和重复坐标不猜插座；v2 与普通图均无位置资料', () => {
    const boardV2 = bindGuideBoard('B2-B204', { ...snapshotOf(POWER_FREE), layoutVersion: 2 }, [TEMPLATE_V2])
    expect(resolvePowerMap(boardV2).available).toBe(false)
    const generic = bindGuideBoard('B2-B204', snapshotOf(POWER_FREE), [])
    expect(generic.trustedAdjacency).toBe(false)
    expect(resolvePowerMap(generic).available).toBe(false)
    expect(resolvePowerMap(null).available).toBe(false)
    const noConfig = resolvePowerMap(bindGuideBoard('B2-B204', snapshotOf(POWER_FREE), [TEMPLATE_V1]), [])
    expect(noConfig.available).toBe(false)
    expect(noConfig.reason).toContain('暂无插座位置资料')
    const dup = snapshotOf(POWER_FREE)
    dup.seats = [...dup.seats.slice(0, -1), { ...dup.seats[0]! }]
    expect(() => bindGuideBoard('B2-B204', dup, [TEMPLATE_V1])).toThrow(LayoutMappingError)
  })

  it('配置仅含常见位置来源，不标记已核对；单列/无中区不生成虚假点位', () => {
    expect(FACILITY_CONFIGS.every((config) => config.status === 'COMMON_UNVERIFIED')).toBe(true)
    const board = bindGuideBoard('B2-B204', snapshotOf(POWER_FREE), [TEMPLATE_V1])
    const map = resolvePowerMap(board)
    expect(map.available).toBe(true)
    expect(map.relations.get('9-6')).toMatchObject({ relation: 'tight', pointSide: 'LEFT' })
    expect(map.relations.get('9-7')?.relation).toBe('near')
    expect(map.relations.get('9-10')?.relation).toBe('near')
    expect(map.relations.get('9-11')).toMatchObject({ relation: 'tight', pointSide: 'RIGHT' })
    expect(map.relations.get('9-8')?.relation).toBe('none')
    expect(map.relations.get('2-13')?.relation).toBe('none')
    const views = powerPointViews(map, board, new Map())
    expect(views.map((item) => item.side)).toEqual(['LEFT', 'RIGHT'])
  })
})

describe('AG-18 识别用电需求与按条件选座', () => {
  it('文本解析区分插座偏好、人数、区域、故障、取消与试算', () => {
    expect(parsePreferenceText('电脑快没电了，想坐在插座旁边').power).toMatchObject({ mode: 'soft', count: 1, assignment: 'ME' })
    expect(parsePreferenceText('电脑快没电了，想坐在插座旁边').patch).toEqual({})
    expect(parsePreferenceText('带电脑').matched).toBe(false)
    expect(parsePreferenceText('靠后墙右边的插座')).toMatchObject({
      matched: true,
      patch: {},
      power: { mode: 'soft', side: 'RIGHT', count: 1, assignment: 'ME' },
    })
    expect(parsePreferenceText('我想坐教室右边').power).toBeUndefined()
    expect(parsePreferenceText('我想坐教室右边').patch).toMatchObject({ region: 'RIGHT' })
    expect(parsePreferenceText('四个人，就我想充电')).toMatchObject({
      groupSize: 4,
      power: { mode: 'soft', count: 1, assignment: 'ME' },
    })
    const two = parsePreferenceText('两个人想靠电源')
    expect(two.groupSize).toBeUndefined()
    expect(two.power).toMatchObject({ mode: 'soft', count: 2, assignment: 'SPECIFIED' })
    expect(parsePreferenceText('这次不用充电了').power).toMatchObject({ mode: 'off', count: 0 })
    expect(parsePreferenceText('如果不考虑充电呢')).toMatchObject({ whatIf: true, power: { mode: 'off', count: 0 } })
    expect(parsePreferenceText('插座没问题')).toMatchObject({ noRepair: true })
    expect(parsePreferenceText('插座没电').powerFault).toBe(true)
    expect(parsePreferenceText('插座没电').power).toBeUndefined()
    const consent = parsePreferenceText('一定要能充上电')
    expect(consent.powerConsentNeeded).toBe(true)
    expect(consent.power).toMatchObject({ mode: 'hard', count: 1 })
    expect(parsePreferenceText('现在还有空插孔吗').powerConsentNeeded).toBe(true)
    expect(parsePreferenceText('能不能充电').powerConsentNeeded).toBe(true)
    expect(parsePreferenceText('这里没有空插座').powerConsentNeeded).toBeFalsy()
  })

  it('四人同行一人充电：生成含靠后墙左端席位的 4 连座并标注位置依据', () => {
    const { agent } = makeAgent({ free: POWER_FREE })
    const parsed = agent.applyPreferenceText('我们四个人想坐一起，只有我电脑快没电了。')
    expect(parsed.matched).toBe(true)
    const view = agent.getView()
    expect(view.state).toBe('ACTIVE')
    expect(view.objective).toMatchObject({ groupSize: 4, powerMode: 'soft', powerCount: 1 })
    expect(view.primary?.cellIds).toEqual(['9-6', '9-7', '9-8', '9-9'])
    expect(view.primary?.segmentCount).toBe(1)
    expect(view.primary?.powerMatched).toBe(1)
    expect(view.primary?.powerTightCellIds).toEqual(['9-6'])
    expect(view.primary?.powerNote).toContain('左端')
    expect(view.explanation.reasons.join(' ')).toContain('到场确认')
    expect(view.power.points.every((point) => point.frontStateLabel.includes('不代表插孔空闲或有电'))).toBe(true)
  })

  it('第2节反例：靠后墙右边的插座优先绑定右端 (9,11)，不误改教室右区', () => {
    const { agent } = makeAgent({ free: [[9, 6], [9, 11], [9, 13], [4, 14]] })
    agent.applyPreferenceText('靠后墙右边的插座')
    const view = agent.getView()
    expect(view.objective.region).toBe('ANY')
    expect(view.objective.powerSide).toBe('RIGHT')
    expect(view.primary?.cellIds).toEqual(['9-11'])
    expect(view.primary?.powerMatched).toBe(1)
  })

  it('四人中一人/两人/全员靠电与超过待安排人数校验；进度变化询问剩余需求', () => {
    const { agent, clock } = makeAgent({ free: POWER_FREE })
    agent.setGroupSize(4, clock.now)
    agent.applyPreferenceText('四个人，就我想充电', clock.now)
    expect(agent.getView().objective).toMatchObject({ powerMode: 'soft', powerCount: 1, powerAssignment: 'ME' })
    agent.applyPreferenceText('两个人想靠电源', clock.now)
    expect(agent.getView().objective).toMatchObject({ powerMode: 'soft', powerCount: 2, powerAssignment: 'SPECIFIED', groupSize: 4 })
    const bad = agent.updatePreferences({ powerCount: 5 }, clock.now)
    expect(bad).toMatchObject({ ok: false, reason: 'POWER_COUNT_EXCEEDS_NEED' })
    expect(agent.getView().objective.powerCount).toBe(2)
    expect(agent.updatePreferences({ powerCount: -1 }, clock.now)).toMatchObject({ ok: false, reason: 'INVALID_POWER_COUNT' })
    agent.setSeatedCount(3, clock.now)
    const view = agent.getView()
    expect(view.objective.powerCount).toBe(1)
    expect(view.askPowerCount).toBe(true)
    expect(view.power.note).toContain('有几位需要靠电源')
    expect(view.objective.groupSize).toBe(4)
  })

  it('需要澄清“一定/空插孔”时不先改条件；同意按图上位置后才继续', () => {
    const { agent, clock } = makeAgent({ free: POWER_FREE })
    const parsed = agent.applyPreferenceText('一定要能充上电', clock.now)
    expect(parsed.matched).toBe(true)
    let view = agent.getView()
    expect(view.state).toBe('NEGOTIATING')
    expect(view.question?.map((item) => item.id)).toEqual(['allow_power_position', 'wait'])
    expect(view.objective.powerMode).toBe('off')
    expect(view.explanation.summary).toContain('可以先按图上靠近插座的位置找')
    expect(agent.answerQuestion('allow_power_position', view.revision, clock.now).ok).toBe(true)
    view = agent.getView()
    expect(view.objective.powerMode).toBe('hard')
    expect(view.primary?.cellIds).toEqual(['9-6'])
    expect(view.primary?.powerMatched).toBe(1)

    const refused = makeAgent({ free: POWER_FREE })
    const r = refused.agent.applyPreferenceText('现在还有空插孔吗')
    expect(r.matched).toBe(true)
    const before = refused.agent.getView()
    expect(refused.agent.answerQuestion('wait', before.revision, refused.clock.now).ok).toBe(true)
    expect(refused.agent.getView().objective.powerMode).toBe('off')
    expect(refused.agent.getView().power.note).toBe('')
  })

  it('充电澄清期间撤下旧方案，旧按钮、备选、序号和试算不能跳过确认', () => {
    const { agent, clock } = makeAgent({ free: POWER_FREE })
    const old = agent.getView()
    expect(old.primary).not.toBeNull()
    expect(old.backup).not.toBeNull()
    agent.applyPreferenceText('如果换到左边', clock.now)
    expect(agent.getView().whatIf?.active).toBe(true)
    agent.applyPreferenceText('必须能充电', clock.now)
    const pending = agent.getView()
    expect(pending.primary).toBeNull()
    expect(pending.backup).toBeNull()
    expect(agent.shouldHandleLocally('想坐右侧')).toBe(true)
    expect(agent.applyPreferenceSuggestion({ patch: { region: 'RIGHT' } }).reason).toBe('POWER_CONSENT_REQUIRED')
    expect(pending.whatIf?.active).toBeFalsy()
    expect(agent.adoptPlan('PRIMARY', old.revision, clock.now).reason).toBe('STALE_PLAN')
    for (const role of ['PRIMARY', 'BACKUP', 'A', 'B'] as const) {
      expect(agent.adoptPlan(role, pending.revision, clock.now).reason).toBe('POWER_CONSENT_REQUIRED')
    }
    expect(agent.applyWhatIf(true, clock.now).reason).toBe('POWER_CONSENT_REQUIRED')
    agent.applyPreferenceText('采用第二个', clock.now)
    expect(agent.getView().adopted).toBeNull()
    expect(agent.getView().power.needsPositionConsent).toBe(true)
    expect(agent.answerQuestion('allow_power_position', pending.revision, clock.now).ok).toBe(true)
    expect(agent.getView().primary?.powerMatched).toBe(1)
    expect(agent.adoptPlan('PRIMARY', agent.getView().revision, clock.now).ok).toBe(true)
  })

  it('没有插座位置资料时，充电澄清前后都不能采用原先的普通席', () => {
    const { agent, clock } = makeAgent({ free: POWER_FREE, templates: [] })
    expect(agent.getView().primary).not.toBeNull()
    agent.applyPreferenceText('必须能充电', clock.now)
    expect(agent.adoptPlan('PRIMARY', undefined, clock.now).ok).toBe(false)
    expect(agent.answerQuestion('allow_power_position', agent.getView().revision, clock.now).ok).toBe(true)
    expect(agent.getView().state).toBe('WAITING')
    expect(agent.adoptPlan('PRIMARY', undefined, clock.now).ok).toBe(false)
    expect(agent.getView().adopted).toBeNull()
  })

  it('否定、疑问和提前答复不会授权，按钮与文字只确认当前请求', () => {
    const { agent } = makeAgent({ free: POWER_FREE })
    expect(agent.applyPreferenceText('同意按图上位置找').matched).toBe(false)
    agent.applyPreferenceText('必须能充上电')
    expect(agent.getView().power.needsPositionConsent).toBe(true)
    agent.applyPreferenceText('可以先按图上位置找吗？')
    expect(agent.getView().power.needsPositionConsent).toBe(true)
    agent.applyPreferenceText('我不同意按图上位置找')
    expect(agent.getView().state).toBe('WAITING')
    expect(agent.getView().objective.powerMode).toBe('off')
    expect(agent.applyPreferenceText('可以先按图上位置找').matched).toBe(false)
    agent.applyPreferenceText('必须能充电')
    expect(agent.applyPreferenceText('可以先按图上位置找').matched).toBe(true)
    expect(agent.getView().primary?.powerMatched).toBe(1)
  })

  it('取消充电能清除待确认的条件，重新选座且旧按钮失效', () => {
    const { agent } = makeAgent({ free: POWER_FREE })
    agent.applyPreferenceText('必须能充电')
    const revision = agent.getView().revision
    agent.applyPreferenceText('取消充电')
    expect(agent.getView().power.needsPositionConsent).toBe(false)
    expect(agent.getView().primary?.cellCount).toBe(1)
    expect(agent.answerQuestion('allow_power_position', revision).ok).toBe(false)
    agent.applyPreferenceText('有没有空插座？')
    expect(agent.getView().power.needsPositionConsent).toBe(true)
    agent.updatePreferences({ powerMode: 'off' })
    expect(agent.getView().primary?.cellCount).toBe(1)
  })

  it('缺少位置资料：软偏好给普通方案并提示缺资料，硬偏好等待重新选择，硬条件不会误判满足', () => {
    const soft = makeAgent({ free: POWER_FREE, templates: [] })
    soft.agent.updatePreferences({ powerMode: 'soft', powerAssignment: 'ME', powerCount: 1 })
    let view = soft.agent.getView()
    expect(view.state).toBe('ACTIVE')
    expect(view.power.available).toBe(false)
    expect(view.primary?.powerMatched).toBe(0)
    expect(view.explanation.summary + view.explanation.reasons.join(' ')).toContain('暂无插座位置资料')

    const hard = makeAgent({ free: POWER_FREE, templates: [] })
    hard.agent.updatePreferences({ powerMode: 'hard', powerAssignment: 'ME', powerCount: 1 })
    view = hard.agent.getView()
    expect(view.state).toBe('WAITING')
    expect(view.primary).toBeNull()
    expect(view.explanation.title).toContain('暂无插座位置资料')
  })

  it('必须紧靠参考位置时附近席不能冒充满足；两端被占/受限期明确说明缺口', () => {
    const { agent, clock } = makeAgent({ free: [[9, 7], [9, 8], [9, 9], [9, 10]] })
    agent.updatePreferences({ powerMode: 'hard', powerAssignment: 'ME', powerCount: 1 }, clock.now)
    const view = agent.getView()
    expect(view.state).toBe('WAITING')
    expect(view.explanation.title).toContain('必须紧靠')
    expect(view.primary).toBeNull()
  })

  it('优先连座与优先靠近电源不同：给出两张去重卡片，试算不改正式状态', () => {
    const { agent, clock } = makeAgent({ free: POWER_FREE })
    agent.applyPreferenceText('我们四个人想坐一起，只有我电脑快没电了。', clock.now)
    const before = agent.getView()
    const parsed = agent.applyPreferenceText('如果有两个人都想紧靠插座呢？', clock.now)
    expect(parsed.whatIf).toBe(true)
    const after = agent.getView()
    expect(after.revision).toBe(before.revision)
    expect(after.objective).toEqual(before.objective)
    expect(after.primary?.cellIds).toEqual(before.primary?.cellIds)
    expect(after.whatIf?.active).toBe(true)
    expect(after.whatIf?.comparison?.kind).toBe('power_vs_connect')
    expect(after.whatIf?.comparison?.plans).toHaveLength(2)
    const [a, b] = after.whatIf!.comparison!.plans
    expect(a!.powerMatched).toBe(2)
    expect(b!.powerMatched).toBe(1)
    expect(a!.signature).not.toBe(b!.signature)
    expect(after.whatIf?.summary).toContain('不承诺有两个空插孔')
    expect(after.whatIf?.adoptable).toBe(false)
    // 回到原方案
    expect(agent.applyPreferenceText('回到刚才的方案', clock.now).revertPreview).toBe(true)
    expect(agent.getView().whatIf).toBeNull()
  })
})

describe('AG-10 多人方案比较与选择授权', () => {
  it('已校准地图按整排从左计座，跳过过道且不会因有人而重新编号', () => {
    const { agent } = makeAgent({ free: G8_FREE })
    agent.applyPreferenceText('四个人，尽量坐右边，最好坐同一排')
    const [right, left] = agent.getView().comparison!.plans
    expect(agent.seatOrderInRow(right!.seatKeys[0]!)).toBe(11)
    expect(agent.seatOrderInRow(left!.seatKeys[0]!)).toBe(1)
    expect(agent.seatOrderInRow('unknown')).toBeNull()
    expect(makeAgent({ snapshot: false }).agent.seatOrderInRow(left!.seatKeys[0]!)).toBeNull()
  })

  it('G8 4 人软右侧：同时给出右侧 2+2 与左侧 4 连座，左案仅预览，确认跨区后才采用', () => {
    const { agent, clock } = makeAgent({ free: G8_FREE })
    agent.setGroupSize(4, clock.now)
    agent.applyPreferenceText('四个人，尽量坐右边，最好坐同一排', clock.now)
    let view = agent.getView()
    expect(view.state).toBe('COMPARING')
    expect(view.comparison?.kind).toBe('region_vs_connect')
    expect(view.comparison?.plans.map((plan) => plan.cellIds)).toEqual([
      ['2-13', '2-14', '3-13', '3-14'],
      ['2-1', '2-2', '2-3', '2-4'],
    ])
    expect(view.comparison?.plans.map((plan) => plan.segmentCount)).toEqual([2, 1])
    expect(view.comparison?.plans.map((plan) => plan.regionMatches)).toEqual([true, false])
    expect(view.adopted).toBeNull()
    // 选“先看左侧”只预览
    expect(agent.answerQuestion('choose_b', view.revision, clock.now).ok).toBe(true)
    view = agent.getView()
    expect(view.adopted).toBeNull()
    expect(view.whatIf?.active).toBe(true)
    expect(view.whatIf?.plans[0]?.cellIds).toEqual(['2-1', '2-2', '2-3', '2-4'])
    // 确认跨区并采用
    expect(view.whatIf?.adoptLabel).toContain('同意本次跨区并采用')
    expect(agent.applyWhatIf(true, clock.now).ok).toBe(true)
    view = agent.getView()
    expect(view.adopted?.cellIds).toEqual(['2-1', '2-2', '2-3', '2-4'])
    expect(view.state).toBe('ACTIVE')
  })

  it('G8 选择“采用右侧分两排”只授权该方案分排，不把软右侧变硬也不改左侧', () => {
    const { agent, clock } = makeAgent({ free: G8_FREE })
    agent.setGroupSize(4, clock.now)
    agent.setRegion('RIGHT', 'soft', clock.now)
    const view = agent.getView()
    expect(agent.answerQuestion('choose_a', view.revision, clock.now).ok).toBe(true)
    const adopted = agent.getView()
    expect(adopted.adopted?.cellIds).toEqual(['2-13', '2-14', '3-13', '3-14'])
    expect(adopted.objective).toMatchObject({ region: 'RIGHT', regionLevel: 'soft', allowCrossRegion: false })
    expect(adopted.objective.allowSplit).toBe(true)
  })

  it('硬条件“只能右侧”绝不出现左案；“必须同排”绝无分排方案', () => {
    const hard = makeAgent({ free: G8_FREE })
    hard.agent.setGroupSize(4, hard.clock.now)
    hard.agent.setRegion('RIGHT', 'hard', hard.clock.now)
    let view = hard.agent.getView()
    expect(view.state).toBe('NEGOTIATING')
    expect(view.question?.map((item) => item.id)).toEqual(['adopt_split', 'wait'])
    expect(view.primary?.segmentCount).toBe(2)
    expect(view.primary?.cellIds.every((id) => Number(id.split('-')[1]) >= 13)).toBe(true)

    const noSplit = makeAgent({ free: G8_FREE })
    noSplit.agent.setGroupSize(4, noSplit.clock.now)
    noSplit.agent.setRegion('RIGHT', 'soft', noSplit.clock.now)
    noSplit.agent.updatePreferences({ allowSplit: false, goalPriority: 'connect' }, noSplit.clock.now)
    view = noSplit.agent.getView()
    expect(view.question?.map((item) => item.id)).toEqual(['allow_split', 'wait'])
    expect(view.primary?.segmentCount).toBe(2)
    expect(view.adopted).toBeNull()
  })
})

describe('AG-11 只试算不改当前任务与零写入', () => {
  it('试问换左边/只剩两人：修订号、偏好、已采用、避开、已坐与记忆全部不变，无记忆回调', () => {
    const { agent, clock, memoryEvents } = makeAgent({ free: G8_FREE })
    agent.setGroupSize(4, clock.now)
    agent.applyPreferenceText('四个人，尽量坐右边，最好坐同一排', clock.now)
    const initial = agent.getView()
    agent.answerQuestion('choose_a', initial.comparison!.revision, clock.now)
    agent.avoidSeat('2-1', clock.now)
    const before = agent.getView()
    const eventsBefore = memoryEvents.length
    const revisionBefore = agent.getRevision()
    const persistedBefore = JSON.stringify({ objective: before.objective, avoided: before.avoidedCellIds, adopted: before.adopted, memory: before.memory })
    const r1 = agent.applyPreferenceText('那要是换到左边，能坐一起吗？', clock.now)
    expect(r1.whatIf).toBe(true)
    let after = agent.getView()
    expect(after.whatIf?.active).toBe(true)
    expect(after.whatIf?.primary).toBeNull()
    expect(after.whatIf?.plans.flatMap((plan) => plan.cellIds)).not.toContain('2-1')
    expect(agent.applyWhatIf(true, clock.now).ok).toBe(false)
    expect(agent.getRevision()).toBe(revisionBefore)
    expect(JSON.stringify({ objective: after.objective, avoided: after.avoidedCellIds, adopted: after.adopted, memory: after.memory })).toBe(persistedBefore)
    expect(memoryEvents.length).toBe(eventsBefore)

    const r2 = agent.applyPreferenceText('如果只剩两个人呢', clock.now)
    expect(r2.whatIf).toBe(true)
    after = agent.getView()
    expect(after.whatIf?.changes.join(' ')).toContain('同行人数 4 → 2')
    expect(agent.getRevision()).toBe(revisionBefore)
    expect(agent.getView().objective.groupSize).toBe(4)

    expect(agent.applyPreferenceText('回到刚才的方案', clock.now).revertPreview).toBe(true)
    expect(agent.getView().whatIf).toBeNull()
    expect(agent.getView().objective).toEqual(before.objective)
  })

  it('试算与已坐人数矛盾先澄清；“改成左边”明确修改；“采用第二个”解析到当前可见选项', () => {
    const { agent, clock } = makeAgent({ free: POWER_FREE })
    agent.setGroupSize(4, clock.now)
    agent.setSeatedCount(3, clock.now)
    const bad = agent.applyPreferenceText('如果只剩两个人呢', clock.now)
    expect(bad.matched).toBe(false)
    expect(agent.getLastError()).toContain('已坐好 3 人')
    expect(agent.getView().whatIf).toBeNull()

    const edit = agent.applyPreferenceText('改成左边', clock.now)
    expect(edit.explicitEdit).toBe(true)
    expect(agent.getView().objective.region).toBe('LEFT')
    expect(agent.getView().whatIf).toBeNull()
  })

  it('预览方案失效（被占/上锁）后“选第二个”或旧卡采用 0 次，有效首案保留', () => {
    const { agent, clock, applySeats } = makeAgent({ free: G8_FREE })
    agent.setGroupSize(4, clock.now)
    agent.applyPreferenceText('四个人，尽量坐右边，最好坐同一排', clock.now)
    const first = agent.getView()
    agent.answerQuestion('choose_b', first.revision, clock.now)
    const preview = agent.getView()
    expect(preview.whatIf?.active).toBe(true)
    const oldRevision = preview.whatIf!.plans[0]!.revision
    clock.now += 1000
    // 左侧 2-1 上锁，旧预览方案失效
    applySeats(G8_FREE, 'state', { restricted: [[2, 1]] })
    const stale = agent.applyWhatIf(true, clock.now)
    expect(stale.ok).toBe(false)
    expect(agent.getView().adopted).toBeNull()
    expect(agent.getView().whatIf).toBeNull()
    expect(agent.getView().primary?.cellIds).toEqual(['2-13', '2-14', '3-13', '3-14'])
    expect(agent.getView().primary?.segmentCount).toBe(2)
    // 旧卡 revision 采用被拒绝
    const adoptOld = agent.adoptPlan('B', oldRevision, clock.now)
    expect(adoptOld.ok).toBe(false)
  })
})

describe('AG-14 连续追问、失效与有限撤销', () => {
  it('“采用第二个”在 G8 取舍中先预览；失效时说明并重新展示，不按数组下标盲选', () => {
    const { agent, clock, applySeats } = makeAgent({ free: G8_FREE })
    agent.setGroupSize(4, clock.now)
    agent.applyPreferenceText('四个人，尽量坐右边，最好坐同一排', clock.now)
    const parsed = agent.applyPreferenceText('采用第二个', clock.now)
    expect(parsed.ordinal).toBe(2)
    expect(agent.getView().whatIf?.active).toBe(true)
    expect(agent.getView().adopted).toBeNull()
    expect(agent.getView().whatIf?.plans[0]?.cellIds).toEqual(['2-1', '2-2', '2-3', '2-4'])

    clock.now += 1000
    applySeats(G8_FREE, 'state', { restricted: [[2, 2]] })
    const stale = agent.applyPreferenceText('采用第二个', clock.now)
    expect(stale.matched).toBe(false)
    expect(agent.getLastError()).toContain('不满足最新座位状态')
    expect(agent.getView().adopted).toBeNull()
  })

  it('撤回最近一次本轮偏好：用最新快照重解，不改已坐/避开/已上报，不恢复旧空闲状态', () => {
    const { agent, clock, applySeats } = makeAgent({ free: G8_FREE })
    agent.setGroupSize(4, clock.now)
    agent.applyPreferenceText('尽量坐右边', clock.now)
    agent.avoidSeat('2-1', clock.now)
    agent.markSeated('2-13', clock.now)
    const before = agent.getView()
    agent.applyPreferenceText('改成左边', clock.now)
    expect(agent.getView().objective.region).toBe('LEFT')
    clock.now += 1000
    applySeats(G8_FREE, 'state', { restricted: [[2, 14]] })
    const undo = agent.applyPreferenceText('撤回刚才的偏好', clock.now)
    expect(undo.undoPreference).toBe(true)
    const view = agent.getView()
    expect(view.objective.region).toBe(before.objective.region)
    expect(view.avoidedCellIds).toEqual(before.avoidedCellIds)
    expect(view.seatedCellIds).toEqual(before.seatedCellIds)
    expect(view.primary?.cellIds ?? []).not.toContain('2-14')
    expect(view.objective.groupSize).toBe(4)
  })

  it('“另一头”解析为上一轮确认端点的对侧；无端点时先核对指代', () => {
    const { agent, clock } = makeAgent({ free: POWER_FREE })
    const noCtx = agent.applyPreferenceText('另一头', clock.now)
    expect(noCtx.anotherSide).toBe(true)
    expect(agent.getView().clarification).toContain('哪一端的另一头')

    agent.setGroupSize(4, clock.now)
    agent.applyPreferenceText('我们四个人想坐一起，只有我电脑快没电了', clock.now)
    const initial = agent.getView()
    agent.adoptPlan('PRIMARY', initial.primary!.revision, clock.now)
    clock.now += 1000
    agent.onSeatsChanged(snapshotOf([[9, 6], [9, 11]], clock.now), 'state', clock.now)
    agent.markSeated('9-7', clock.now)
    agent.markSeated('9-8', clock.now)
    agent.markSeated('9-9', clock.now)
    agent.setSeatedCount(3, clock.now)
    agent.notePowerPointClick('b204-v1-back-center-left')
    agent.applyPreferenceText('左边插座有人在用，只给我换一个', clock.now)
    const view = agent.getView()
    expect(view.proposals.reseat?.plan?.cellIds).toEqual(['9-11'])
    expect(view.pointCorrections.some((item) => item.kind === 'IN_USE' && item.pointId.includes('left'))).toBe(true)
  })

  it('单说“就这样”不会确认报修或提交请求', () => {
    const { agent, clock } = makeAgent({ free: P1_FREE })
    agent.noteSelectedCell('4-14')
    agent.applyPreferenceText('椅背断了，报修先给我看', clock.now)
    const proposalBefore = JSON.stringify(agent.getView().proposals.repair)
    const parsed = agent.applyPreferenceText('就这样', clock.now)
    expect(parsed.justLikeThat).toBe(true)
    expect(JSON.stringify(agent.getView().proposals.repair)).toBe(proposalBefore)
    expect(agent.getView().proposals.repair?.submitted).toBe(false)
  })
})

describe('AG-15 可控偏好记忆', () => {
  it('默认关闭；仅本次不写入；显式“以后”先展示逐项变化，确认后才保存且不含临时项', () => {
    const { agent, clock, memoryEvents } = makeAgent({ free: POWER_FREE })
    expect(agent.getView().memory.remember).toBe(false)
    agent.applyPreferenceText('靠后墙右边的插座', clock.now)
    agent.setGroupSize(4, clock.now)
    agent.avoidSeat('9-6', clock.now)
    expect(agent.getView().memoryProposal).toBeNull()
    expect(memoryEvents.length).toBe(0)

    const parsed = agent.applyPreferenceText('以后先看后排', clock.now)
    expect(parsed.rememberRequest).toBe(true)
    const pending = agent.getView()
    expect(pending.memoryProposal?.changes.join(' ')).toContain('后排')
    expect(pending.objective.region).toBe('ANY')
    expect(memoryEvents.length).toBe(0)
    expect(agent.getView().memory.remember).toBe(false)

    expect(agent.confirmMemoryProposal(clock.now).ok).toBe(true)
    const saved = memoryEvents.at(-1)!
    expect(saved).toMatchObject({ remember: true, region: 'BACK', powerNear: true })
    expect(JSON.stringify(saved)).not.toContain('9-6')
    expect(JSON.stringify(saved)).not.toContain('group')
    // 新任务恢复长期软偏好，不恢复人数/避开/点位
    agent.finishSeated(clock.now)
    agent.beginNewTask(clock.now)
    agent.onSnapshot(snapshotOf(POWER_FREE, clock.now), clock.now)
    const fresh = agent.getView()
    expect(fresh.objective).toMatchObject({ groupSize: 1, region: 'BACK', powerMode: 'soft', powerCount: 1, powerAssignment: 'ME' })
    expect(fresh.avoidedCellIds).toEqual([])
  })

  it('旧结构兼容、清除后不复活、存储不可用仍可运行', () => {
    expect(sanitizeGuideMemory({
      version: 1, remember: true, region: 'RIGHT', regionLevel: 'soft',
      neighborBothEmpty: false, goalPriority: 'connect', updatedAt: '2026-12-28T02:00:00.000Z',
    })).toMatchObject({ remember: true, region: 'RIGHT', powerNear: false })
    const { agent, clock } = makeAgent({
      free: POWER_FREE,
      memory: { version: 1, remember: true, region: 'RIGHT', regionLevel: 'soft', neighborBothEmpty: false, goalPriority: 'connect', powerNear: true, updatedAt: '2026-12-28T02:00:00.000Z' },
    })
    expect(agent.getView().objective).toMatchObject({ region: 'RIGHT', powerMode: 'soft' })
    agent.resetMemory(clock.now)
    expect(agent.getView().memory).toMatchObject({ remember: false, powerNear: false })
    agent.finishSeated(clock.now)
    agent.beginNewTask(clock.now)
    expect(agent.getView().objective.powerMode).toBe('off')
  })
})

describe('AG-13 点座问原因', () => {
  it('按顺序解释有人/物占/未知/限制未知/个人避开/硬条件/软偏好/排序，只给可证明理由', () => {
    const { agent, clock, applySeats } = makeAgent({ free: P1_FREE })
    expect(agent.explainSeat('2-13')?.conclusion).toContain('有人')
    expect(agent.explainSeat('4-14')?.checks.some((item) => item.code === 'FOUR_STATE' && item.status === 'pass')).toBe(true)
    clock.now += 1000
    applySeats(P1_FREE, 'state', { patch: { '4-14': { displayState: 'RESERVED_BY_ITEM' } } })
    expect(agent.explainSeat('4-14')?.conclusion).toContain('物品')
    clock.now += 1000
    applySeats(P1_FREE, 'state', { patch: { '4-14': { displayState: 'FREE', restricted: null } } })
    expect(agent.explainSeat('4-14')?.conclusion).toContain('限制信息还没确认')
    clock.now += 1000
    applySeats(P1_FREE, 'state', { patch: { '4-14': { displayState: 'FREE', restricted: true } } })
    expect(agent.explainSeat('4-14')?.conclusion).toContain('暂停推荐')
    clock.now += 1000
    applySeats(P1_FREE)
    agent.avoidSeat('4-14', clock.now)
    expect(agent.explainSeat('4-14')?.conclusion).toContain('避开')
    expect(agent.explainSeat('4-14')?.suggestion).toBeNull()
  })

  it('软区域/软邻座/连座硬条件给出有解才提供的“试试这个条件”（试算预览，不直接改硬条件）', () => {
    const blocked = makeAgent({ free: [[2, 13], [2, 14], [3, 13], [3, 14]] })
    blocked.agent.setGroupSize(4, blocked.clock.now)
    blocked.agent.updatePreferences({ allowSplit: false, goalPriority: 'connect' }, blocked.clock.now)
    const explainBlocked = blocked.agent.explainSeat('2-13', blocked.clock.now)
    expect(explainBlocked?.available).toBe(false)
    expect(explainBlocked?.conclusion).toContain('这排最多只能连坐')
    expect(explainBlocked?.conclusion).toContain('还需要 4 个位置')
    expect(explainBlocked?.suggestion?.patch.preferences?.allowSplit).toBe(true)
    expect(blocked.agent.getView().objective.allowSplit).toBe(false)
    const previewBlocked = blocked.agent.previewPatchWhatIf(explainBlocked!.suggestion!.patch, '允许分排', blocked.clock.now)
    expect(previewBlocked.ok).toBe(true)
    expect(blocked.agent.getView().whatIf?.active).toBe(true)
    expect(blocked.agent.getView().objective.allowSplit).toBe(false)

  })

  it('邻座为物占/未知时明确说明，不会声称两侧均空；数据过期先拦截', () => {
    const { agent, clock, applySeats } = makeAgent({ free: P1_FREE })
    agent.applyPreferenceText('我想坐教室右边，最好旁边没人', clock.now)
    const reason = agent.explainSeat('6-14')
    expect(reason?.checks.some((item) => item.code === 'NEIGHBOR')).toBe(true)
    expect(reason?.checks.find((item) => item.code === 'NEIGHBOR')?.detail).not.toContain('两侧邻座均空闲')
    clock.now += 1000
    applySeats(P1_FREE, 'state', { patch: { '6-15': { displayState: 'RESERVED_BY_ITEM' } } })
    expect(agent.explainSeat('6-14')?.checks.find((item) => item.code === 'NEIGHBOR')?.detail).toContain('物品')
    clock.now += 95_000
    expect(agent.explainSeat('6-14', clock.now)?.checks[0]?.code).toBe('FRESHNESS')
    expect(agent.explainSeat('6-14', clock.now)?.checks[0]?.status).toBe('block')
  })
})

describe('AG-12 / AG-19 分项确认、现场纠正与设施报修', () => {
  it('G8 原座损坏：换座提案与报修草稿独立，仅采用换座时签发 0、建单 0，原座绑定保留', () => {
    const { agent, clock } = makeAgent({ free: G8_FREE })
    agent.setGroupSize(4, clock.now)
    agent.applyPreferenceText('四个人，尽量坐右边，最好坐同一排', clock.now)
    let view = agent.getView()
    agent.answerQuestion('choose_a', view.comparison!.revision, clock.now)
    clock.now += 1000
    agent.onSeatsChanged(buildSnapshot(TEMPLATE_V1, {
      free: [[2, 1], [2, 2], [2, 3], [2, 4], [2, 13], [2, 14], [3, 14]],
      captureAt: clock.now,
    }).input, 'state', clock.now)
    agent.markSeated('2-13', clock.now)
    agent.markSeated('2-14', clock.now)
    agent.markSeated('3-13', clock.now)
    agent.setSeatedCount(3, clock.now)
    agent.noteSelectedCell('3-14')
    const parsed = agent.applyPreferenceText('椅背断了，其他三人不动，帮我找个近的，报修先让我看看', clock.now)
    expect(parsed).toMatchObject({ reseatRequest: true, repairRequest: true, keepPeers: true })
    view = agent.getView()
    expect(view.proposals.reseat).toMatchObject({
      count: 1, preservedSeats: 3, fillSeats: 1, requiresCrossRegion: true, avoidCellId: '3-14',
    })
    expect(view.proposals.reseat?.plan?.cellIds).toEqual(['2-4'])
    expect(view.proposals.repair).toMatchObject({
      type: 'DAMAGED', description: '椅背断裂，请检修', referenceCellId: '3-14', submitted: false,
    })
    // 拒绝换座不影响报修草稿
    expect(agent.dismissReseatProposal(clock.now)).toBe(true)
    expect(agent.getView().proposals.reseat).toBeNull()
    expect(agent.getView().proposals.repair?.description).toBe('椅背断裂，请检修')
    // 重新生成并只采用换座
    agent.applyPreferenceText('椅背断了，其他三人不动，帮我找个近的，报修先让我看看', clock.now)
    expect(agent.acceptReseatProposal(clock.now).ok).toBe(true)
    view = agent.getView()
    expect(view.adopted?.cellIds).toEqual(['2-4'])
    expect(view.avoidedCellIds).toContain('3-14')
    expect(view.proposals.reseat).toBeNull()
    expect(view.proposals.repair).toMatchObject({ referenceCellId: '3-14', submitted: false })
    expect(view.proposals.repair?.description).toBe('椅背断裂，请检修')
  })

  it('只换位置不报修、只报修不换、都取消互不替代', () => {
    const { agent, clock } = makeAgent({ free: G8_FREE })
    agent.setGroupSize(4, clock.now)
    agent.setSeatedCount(3, clock.now)
    agent.noteSelectedCell('3-14')
    agent.applyPreferenceText('只换位置，不用报修', clock.now)
    let view = agent.getView()
    expect(view.proposals.reseat?.plan?.cellIds).toHaveLength(1)
    expect(view.proposals.reseat?.plan?.cellIds).not.toContain('3-14')
    expect(view.proposals.repair).toBeNull()

    agent.applyPreferenceText('只报修，别帮我换', clock.now)
    view = agent.getView()
    expect(view.proposals.reseat).toBeNull()
    expect(view.proposals.repair).toBeNull()
    expect(view.proposals.clarification).toContain('出了什么问题')
    agent.applyPreferenceText('椅背断了，只报修', clock.now)
    view = agent.getView()
    expect(view.proposals.repair?.type).toBe('DAMAGED')
    expect(view.proposals.repair?.referenceCellId).toBe('3-14')

    agent.applyPreferenceText('不用报修', clock.now)
    view = agent.getView()
    expect(view.proposals.repair).toBeNull()
  })

  it('缺换座范围时只补问一个关键条件；已有 1 席缺口再要求换该席仍只补 1 席', () => {
    const { agent, clock } = makeAgent({ free: G8_FREE })
    agent.setGroupSize(4, clock.now)
    const ask = agent.applyPreferenceText('帮我换座', clock.now)
    expect(ask.matched).toBe(false)
    expect(agent.getLastError()).toContain('只换你的位置，还是整组重新安排')
    agent.applyPreferenceText('只换我', clock.now)
    expect(agent.getView().proposals.reseat?.invalidReason).toContain('已坐好人数')
    expect(agent.acceptReseatProposal(clock.now).ok).toBe(false)
    expect(agent.getSeatedCount()).toBe(0)
    agent.setSeatedCount(3, clock.now)
    agent.applyPreferenceText('只换我', clock.now)
    const view = agent.getView()
    expect(view.proposals.reseat?.fillSeats).toBe(1)
    expect(view.proposals.reseat?.plan?.cellIds).toHaveLength(1)
    expect(agent.acceptReseatProposal(clock.now).ok).toBe(true)
    expect(agent.getView().objective).toMatchObject({ groupSize: 4, seatedCount: 3, needCount: 1 })
  })

  it('4A 左侧插座有人在用：只调整本轮匹配并给右端 1 席，不自动报修、不改四态/限制；可撤销', () => {
    const { agent, clock } = makeAgent({ free: POWER_FREE })
    agent.applyPreferenceText('我们四个人想坐一起，只有我电脑快没电了。', clock.now)
    let view = agent.getView()
    agent.adoptPlan('PRIMARY', view.primary!.revision, clock.now)
    clock.now += 1000
    agent.onSeatsChanged(snapshotOf([[9, 6], [9, 11]], clock.now), 'state', clock.now)
    agent.markSeated('9-7', clock.now)
    agent.markSeated('9-8', clock.now)
    agent.markSeated('9-9', clock.now)
    agent.setSeatedCount(3, clock.now)
    agent.noteSelectedCell('9-6')
    const parsed = agent.applyPreferenceText('左边插座有人在用，只给我换一个。', clock.now)
    expect(parsed).toMatchObject({ correction: 'IN_USE', correctionSide: 'LEFT', reseatRequest: true, onlyMe: true })
    view = agent.getView()
    expect(view.pointCorrections).toEqual([expect.objectContaining({ kind: 'IN_USE', pointId: 'b204-v1-back-center-left' })])
    expect(view.proposals.reseat?.plan?.cellIds).toEqual(['9-11'])
    expect(view.proposals.reseat?.preservedSeats).toBe(3)
    expect(view.proposals.reseat?.requiresSplit).toBe(true)
    expect(view.proposals.repair).toBeNull()
    expect(view.power.points[0]?.correction).toBe('IN_USE')
    expect(view.counts.free).toBe(2)
    expect(agent.acceptReseatProposal(clock.now).ok).toBe(true)
    view = agent.getView()
    expect(view.adopted?.cellIds).toEqual(['9-11'])
    expect(view.adopted?.powerMatched).toBe(1)
    expect(view.avoidedCellIds).toContain('9-6')
    expect(agent.undoPointCorrection(undefined, clock.now).ok).toBe(true)
    expect(agent.getView().pointCorrections).toEqual([])
  })

  it('4B 左侧插座松了：分别给另一端换座提案和设施草稿，描述保留方向、引用原座、不改绑', () => {
    const { agent, clock } = makeAgent({ free: POWER_FREE })
    agent.applyPreferenceText('我们四个人想坐一起，只有我电脑快没电了。', clock.now)
    let view = agent.getView()
    agent.adoptPlan('PRIMARY', view.primary!.revision, clock.now)
    clock.now += 1000
    agent.onSeatsChanged(snapshotOf([[9, 6], [9, 11]], clock.now), 'state', clock.now)
    agent.markSeated('9-7', clock.now)
    agent.markSeated('9-8', clock.now)
    agent.markSeated('9-9', clock.now)
    agent.setSeatedCount(3, clock.now)
    agent.applyPreferenceText('四个人，只有我还需要充电', clock.now)
    const parsed = agent.applyPreferenceText('左边插座松了，其他人别动，帮我去另一头，报修先给我看。', clock.now)
    expect(parsed).toMatchObject({ powerFault: true, faultSide: 'LEFT', keepPeers: true, anotherSide: true, repairRequest: true })
    view = agent.getView()
    expect(view.proposals.reseat?.plan?.cellIds).toEqual(['9-11'])
    expect(view.proposals.repair).toMatchObject({
      type: 'FACILITY',
      description: '中间座区最后一排左端后墙插座松动，请检修',
      faultSide: 'LEFT',
      referenceCellId: '9-6',
      requiresReference: false,
      submitted: false,
    })
    expect(view.proposals.repair?.note).toContain('报修对象为后墙插座，座位只用于定位')
    expect(view.proposals.repair?.referenceSeatKey).not.toContain('socket')
    expect(agent.acceptReseatProposal(clock.now).ok).toBe(true)
    view = agent.getView()
    expect(view.adopted?.cellIds).toEqual(['9-11'])
    expect(view.proposals.repair).toMatchObject({ referenceCellId: '9-6', submitted: false })
    agent.markRepairProposalSubmitted(clock.now)
    expect(agent.getView().proposals.repair?.submitted).toBe(true)
    expect(agent.getView().decisionLog.at(-1)).toMatchObject({ label: '已发送、结果待核实' })
    agent.markRepairProposalReceipt('FB-20261228-ABCDEF0123456789', clock.now)
    expect(agent.getView().proposals.repair?.receiptTicketNo).toBe('FB-20261228-ABCDEF0123456789')
    expect(agent.getView().decisionLog.at(-1)).toMatchObject({ label: '已收到回执' })
  })

  it('现场没有插座/线够不到只影响本轮匹配；无参照座提示补选；不存在参照座时不生成可提交草稿', () => {
    const { agent, clock } = makeAgent({ free: POWER_FREE })
    agent.notePowerPointClick('b204-v1-back-center-left')
    agent.applyPreferenceText('我们四个人想坐一起，只有我电脑快没电了', clock.now)
    agent.updatePreferences({ powerSide: 'LEFT', powerCount: 1 }, clock.now)
    expect(agent.getView().primary?.cellIds).toEqual(['9-6', '9-7', '9-8', '9-9'])
    expect(agent.correctPowerPoint('MISSING', { pointId: 'b204-v1-back-center-left' }, clock.now)).toBe(true)
    let view = agent.getView()
    expect(view.power.points[0]?.active).toBe(false)
    expect(view.primary?.powerMatched ?? 0).toBe(0)
    expect(view.power.note + view.explanation.summary).toContain('本轮参考点已被现场纠正')
    expect(view.proposals.repair).toBeNull()
    expect(agent.proposePowerRepair('b204-v1-back-center-left', '松动', clock.now).ok).toBe(true)
    view = agent.getView()
    expect(view.proposals.repair?.referenceCellId).toBe('9-6')
    expect(view.proposals.repair?.type).toBe('FACILITY')
    // 无配置时不能生成点位草稿
    const noData = makeAgent({ free: POWER_FREE, templates: [] })
    expect(noData.agent.proposePowerRepair('b204-v1-back-center-left', '松动', noData.clock.now).ok).toBe(false)

    // 线够不到：无点位上下文时先请学生点选参考点或座位
    const fresh = makeAgent({ free: POWER_FREE })
    fresh.agent.applyPreferenceText('我的线够不到', fresh.clock.now)
    expect(fresh.agent.getLastError()).toContain('请先点选')
    // 有点位/座位上下文时只调整本轮配对，不改四态或限制
    agent.noteSelectedCell('9-7')
    const short = agent.applyPreferenceText('我的线够不到', clock.now)
    expect(short.correction).toBe('CABLE_SHORT')
    expect(agent.getView().pointCorrections.some((item) => item.kind === 'CABLE_SHORT')).toBe(true)
    expect(agent.getView().counts.free).toBe(5)
  })

  it('电脑没电/插座没问题/不用报修互不替代；否定故障不生成草稿', () => {
    const { agent, clock } = makeAgent({ free: POWER_FREE })
    agent.applyPreferenceText('我们四个人想坐一起，只有我电脑快没电了', clock.now)
    expect(agent.getView().proposals.repair).toBeNull()
    expect(agent.getView().objective.powerMode).toBe('soft')
    const no = agent.applyPreferenceText('插座没问题', clock.now)
    expect(no.noRepair).toBe(true)
    expect(agent.getView().proposals.repair).toBeNull()
    expect(agent.getView().objective.powerMode).toBe('soft')
    const off = agent.applyPreferenceText('这次不用充电了', clock.now)
    expect(off.power?.mode).toBe('off')
    expect(agent.getView().objective.powerMode).toBe('off')
  })
})

describe('AG-16 决策记录与仍是学生可读事实', () => {
  it('记录试算/已采用/待核实/回执，含失败原因，不含模型提示词或令牌', () => {
    const { agent, clock } = makeAgent({ free: POWER_FREE })
    agent.applyPreferenceText('我们四个人想坐一起，只有我电脑快没电了', clock.now)
    const view = agent.getView()
    expect(view.decisionLog.some((item) => item.label === '已计算')).toBe(true)
    agent.adoptPlan('PRIMARY', view.primary!.revision, clock.now)
    expect(agent.getView().decisionLog.some((item) => item.label === '已采用')).toBe(true)
    agent.applyPreferenceText('如果有两个人都想紧靠插座呢', clock.now)
    expect(agent.getView().decisionLog.some((item) => item.label === '试算过' && item.outcome === 'temp')).toBe(true)
    const serialized = JSON.stringify(agent.getView().decisionLog)
    expect(serialized).not.toMatch(/sk-|v1\.sim\.|ctx=|systemPrompt|messages/i)
  })

  it('求解统计记录次数、耗时与状态数量（含电源掩码）', () => {
    resetSolverStats()
    const { agent, clock } = makeAgent({ free: POWER_FREE })
    agent.applyPreferenceText('我们四个人想坐一起，只有我电脑快没电了', clock.now)
    agent.updatePreferences({ powerCount: 2 }, clock.now)
    const stats = getSolverStats()
    expect(stats.solves).toBeGreaterThanOrEqual(2)
    expect(stats.maxStates).toBeGreaterThan(0)
    expect(agent.getView().solverStats.solves).toBeGreaterThanOrEqual(2)
  })
})

describe('评审回归 · 动作边界与冲突条件', () => {
  it.each(['必须同排', '不能分排', '不要分排'])('明确要求%s时只按连座查找，跨区仍先询问', (condition) => {
    const { agent } = makeAgent({ free: G8_FREE })
    agent.applyPreferenceText('四个人，尽量坐右边，' + condition)
    const view = agent.getView()
    expect(view.objective.allowSplit).toBe(false)
    expect(view.comparison).toBeNull()
    expect(view.question?.map((q) => q.id)).toContain('allow_cross_region')
    expect(agent.answerQuestion('allow_cross_region').ok).toBe(true)
    expect(agent.getView().primary?.cellIds).toEqual(['2-1', '2-2', '2-3', '2-4'])
  })

  it('反向布局按实际区域解释左右，不用 A/B 字母猜方向', () => {
    const { agent } = makeAgent({ free: [[2,13],[2,14],[2,15],[2,16],[2,1],[2,2],[3,1],[3,2]] })
    agent.setGroupSize(4)
    agent.setRegion('LEFT')
    agent.applyPreferenceText('左边那个')
    expect(agent.getView().adopted?.cellIds).toEqual(['2-1','2-2','3-1','3-2'])
  })

  it('第二个席位被替换时先澄清，不能按新序号直接采用', () => {
    const { agent, applySeats } = makeAgent({ free: [[4,14],[6,14],[9,11]] })
    const old = agent.getView().backup!.cellIds[0]
    applySeats(([[4,14],[6,14],[9,11]] as const).filter(([r,c]) => r + '-' + c !== old))
    expect(agent.getView().backup?.cellIds[0]).not.toBe(old)
    expect(agent.applyPreferenceText('采用第二个').matched).toBe(false)
    expect(agent.getView().adopted).toBeNull()
  })

  it.each(['断流','结束'])('%s后旧预览和旧指代不能复活任务', (action) => {
    const { agent, applySeats } = makeAgent({ free: G8_FREE })
    agent.applyPreferenceText('四个人，尽量坐右边，最好同排')
    agent.answerQuestion('choose_b', agent.getView().comparison!.revision)
    expect(agent.getView().whatIf?.adoptable).toBe(true)
    if (action === '断流') agent.onStreamLost()
    else agent.cancelTask()
    expect(applySeats(G8_FREE)).toBe(false)
    expect(agent.applyWhatIf(true).ok).toBe(false)
    agent.applyPreferenceText('就用刚才那个')
    expect(agent.getState()).toBe(action === '断流' ? 'SUSPENDED' : 'ENDED')
    expect(agent.getView().whatIf).toBeNull()
  })

  it('本轮改偏好不重写默认值，开启记忆也须确认', () => {
    const { agent, memoryEvents } = makeAgent()
    agent.setRegion('RIGHT')
    agent.setRemember(true)
    expect(memoryEvents).toHaveLength(0)
    expect(agent.confirmMemoryProposal().ok).toBe(true)
    agent.applyPreferenceText('这次改成左边')
    expect(agent.getView().objective.region).toBe('LEFT')
    expect(agent.getView().memory.region).toBe('RIGHT')
    expect(memoryEvents).toHaveLength(1)
  })

  it('照明和插座分别建草稿，同座不同故障不沿用回执', () => {
    const { agent } = makeAgent({ free: POWER_FREE })
    agent.noteSelectedCell('9-6')
    agent.applyPreferenceText('这里灯不亮，帮我报修')
    const light = agent.getView().proposals.repair!
    expect(light.description).toContain('照明灯')
    expect(light.faultPointId).toBeNull()
    agent.markRepairProposalReceipt('FB-TEST')
    agent.applyPreferenceText('左端插座松了，帮我报修')
    const socket = agent.getView().proposals.repair!
    expect(socket.proposalId).not.toBe(light.proposalId)
    expect(socket).toMatchObject({ referenceCellId: '9-6', submitted: false, receiptTicketNo: null })
  })

  it('点座不改绑，学生主动更换定位后保留故障方位，不能再操作旧草稿', () => {
    const { agent } = makeAgent({ free: POWER_FREE })
    agent.applyPreferenceText('左端插座松了，帮我报修')
    const original = agent.getView().proposals.repair!
    agent.noteSelectedCell('2-1')
    expect(agent.confirmRepairReference('2-1', original.proposalId).ok).toBe(false)
    agent.noteSelectedCell('9-7')
    expect(agent.getView().proposals.repair?.referenceCellId).toBe('9-6')
    expect(agent.confirmRepairReference('9-7', original.proposalId).ok).toBe(true)
    expect(agent.getView().proposals.repair).toMatchObject({
      referenceCellId: '9-7', faultSide: 'LEFT', description: original.description, submitted: false,
    })
    expect(agent.confirmRepairReference('9-7', original.proposalId).ok).toBe(false)
    agent.markRepairProposalReceipt('FB-TEST')
    expect(agent.confirmRepairReference('9-7', agent.getView().proposals.repair!.proposalId).ok).toBe(false)
  })

  it('多人用电先核对进度，取消充电和新任务分别清除本轮条件及授权', () => {
    const { agent, applySnapshot } = makeAgent({ free: POWER_FREE })
    agent.applyPreferenceText('四个人，两个人想靠电源')
    agent.setSeatedCount(1)
    expect(agent.getView().askPowerCount).toBe(true)
    agent.updatePreferences({ powerCount: 2 })
    expect(agent.getView().askPowerCount).toBe(false)
    agent.applyPreferenceText('取消充电')
    expect(agent.getView().objective.powerMode).toBe('off')
    agent.applyPreferenceText('必须能充电')
    expect(agent.answerQuestion('allow_power_position').ok).toBe(true)
    agent.cancelTask()
    agent.beginNewTask()
    applySnapshot()
    agent.applyPreferenceText('必须能充电')
    expect(agent.getView().question?.map((q) => q.id)).toContain('allow_power_position')
  })

  it('换座失败或拒绝不修改条件，已确认的用电匹配不能悄悄降级', () => {
    const { agent } = makeAgent({ free: POWER_FREE })
    agent.applyPreferenceText('四个人，只有我需要充电')
    agent.setSeatedCount(3)
    agent.noteSelectedCell('9-6')
    const before = agent.getView()
    const text = '左边插座松了，其他人别动，帮我去另一头，报修先给我看。'
    agent.applyPreferenceText(text)
    expect(agent.dismissReseatProposal()).toBe(true)
    expect(agent.getView().objective).toEqual(before.objective)
    agent.applyPreferenceText(text)
    expect(agent.getView().proposals.reseat?.plan?.powerMatched).toBe(1)
    agent.correctPowerPoint('IN_USE', { side: 'RIGHT' })
    expect(agent.acceptReseatProposal().ok).toBe(false)
    expect(agent.getView().avoidedCellIds).toEqual(before.avoidedCellIds)
    expect(agent.getView().proposals.repair?.referenceCellId).toBe('9-6')
  })
})
