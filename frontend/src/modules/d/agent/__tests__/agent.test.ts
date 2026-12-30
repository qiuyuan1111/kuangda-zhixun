import { describe, expect, it } from 'vitest'
import { SeatPlanAgent, type AgentInitOptions } from '../agent'
import { STAGE_DEFINITIONS } from '../experiments'
import { defaultMemory, withFeedback } from '../memory'
import { TEMPLATE_REPLAY_FIXTURE, TEMPLATE_V1, TEMPLATE_V2 } from '../templates'
import type { LayoutTemplate, PreferenceMemory } from '../types'
import { NOW, buildSnapshot, iso, stageSnapshot } from './helpers'

function makeHarness(options: Omit<AgentInitOptions, 'now'> = {}) {
  const clock = { now: NOW }
  const memoryEvents: PreferenceMemory[] = []
  const agent = new SeatPlanAgent({
    roomId: 'B2-B204',
    date: '2026-12-28',
    slot: 'S3',
    ...options,
    now: () => clock.now,
    onMemoryChange: memory => memoryEvents.push(memory),
  })
  let keys: Record<string, string> = {}
  let page = 0
  const snapshot = (
    stage: Parameters<typeof stageSnapshot>[1],
    template: LayoutTemplate = TEMPLATE_V1,
    extra: Parameters<typeof stageSnapshot>[2] = {},
  ) => {
    page += 1
    const built = stageSnapshot(template, stage, {
      captureAt: clock.now,
      page: `p${page}`,
      ...extra,
    })
    keys = built.keys
    return agent.onSnapshot(built.input, clock.now)
  }
  const freshSnapshot = (
    stage: Parameters<typeof stageSnapshot>[1],
    template: LayoutTemplate = TEMPLATE_V1,
    extra: Parameters<typeof stageSnapshot>[2] = {},
  ) => {
    page += 1
    const built = stageSnapshot(template, stage, {
      ...extra,
      captureAt: clock.now,
      page: `p${page}`,
    })
    return { built, apply: () => agent.onSnapshot(built.input, clock.now) }
  }
  const evolve = (
    stage: Parameters<typeof stageSnapshot>[1],
    template: LayoutTemplate = TEMPLATE_V1,
    extra: Parameters<typeof stageSnapshot>[2] = {},
  ) => {
    const built = stageSnapshot(template, stage, { keys, captureAt: clock.now, ...extra })
    keys = built.keys
    return agent.onSeatsChanged({ ...built.input, cause: 'state' }, clock.now)
  }
  const evolveFree = (
    free: ReadonlyArray<readonly [number, number]>,
    restricted: ReadonlyArray<readonly [number, number]> = [],
    extra: Parameters<typeof buildSnapshot>[1] = {},
  ) => {
    const built = buildSnapshot(TEMPLATE_V1, {
      keys,
      captureAt: clock.now,
      free,
      restricted,
      ...extra,
    })
    keys = built.keys
    return agent.onSeatsChanged({ ...built.input, cause: 'state' }, clock.now)
  }
  return {
    agent,
    clock,
    memoryEvents,
    snapshot,
    freshSnapshot,
    evolve,
    evolveFree,
    getKeys: () => ({ ...keys }),
  }
}

describe('SeatPlanAgent 感知—决策—行动主流程', () => {
  it('初始状态等待快照；S0 快照后自动标出前区三连座并给出比较依据', () => {
    const { agent } = makeHarness()
    const initial = agent.getView()
    expect(initial.state).toBe('IDLE')
    expect(initial.plan).toBeNull()
    expect(initial.objective).toMatchObject({
      groupSize: 3,
      preferenceZone: 'FRONT_CENTER',
      allowGap: true,
      allowSplit: true,
    })
    expect(initial.explanation.title).toBe('等待有效座位数据')
    expect(initial.trace).toEqual([])

    const h = makeHarness()
    expect(h.snapshot('S0')).toBe(true)
    const view = h.agent.getView()
    expect(view.state).toBe('ACTIVE')
    expect(view.planMode).toBe('ACTIVE')
    expect(view.plan).toMatchObject({
      kind: 'STRICT',
      status: 'recommended',
      cellIds: ['2-7', '2-8', '2-9'],
      overlap: 0,
      zoneId: 'FRONT_CENTER',
    })
    expect(view.pending).toBeNull()
    expect(view.decision.counts).toMatchObject({
      eligible: 6,
      pending: 0,
      strict: 2,
      gap: 0,
      split: 0,
    })
    expect(view.explanation.title).toBe('推荐方案：同排三连座')
    expect(view.explanation.summary).toContain('已找到 2 组三连座')
    expect(view.explanation.reasons.join(' ')).toContain('偏好匹配')
    expect(view.explanation.compareNote).toContain('共比较 2 组三连座')
    expect(view.trace.map(entry => entry.phase)).toContain('ACT')
    expect(view.trace[0]?.title).toContain('生成三连座推荐方案')
  })

  it('确认采用推荐三连座后记录 accepted 且不改变偏好反馈；重复确认幂等', () => {
    const h = makeHarness()
    h.snapshot('S0')
    const result = h.agent.acknowledgeActive(h.clock.now)
    expect(result.ok).toBe(true)
    const view = h.agent.getView()
    expect(view.plan).toMatchObject({ status: 'accepted', acceptedAt: NOW })
    expect(view.explanation.title).toBe('已确认采用三连座方案')
    expect(view.explanation.summary).toContain('不会预留座位')
    expect(view.memory.feedback.SPLIT).toEqual({ accepted: 0, rejected: 0 })
    const again = h.agent.acknowledgeActive(h.clock.now + 10)
    expect(again.ok).toBe(true)
    expect(h.agent.getView().plan?.acceptedAt).toBe(NOW)
    expect(h.memoryEvents).toHaveLength(0)
  })

  it('S0→S1：有人入座同时另一席空出，撤回旧方案并按偏好改选右后方三连座', () => {
    const h = makeHarness()
    h.snapshot('S0')
    h.clock.now += 3000
    expect(h.evolve('S1')).toBe(true)
    const view = h.agent.getView()
    expect(view.state).toBe('ACTIVE')
    expect(view.plan?.cellIds).toEqual(['6-13', '6-14', '6-15'])
    expect(view.plan?.overlap).toBe(0)
    expect(view.plan?.zoneId).toBe('MIDDLE_RIGHT')
    expect(view.explanation.title).toBe('推荐方案：同排三连座')
    expect(view.explanation.summary).toContain('已找到 1 组三连座')
    expect(view.explanation.compareNote).toContain('当前只有 1 组')
    expect(view.trace.some(entry => entry.title === '原方案失效，已撤回')).toBe(true)
    expect(view.trace.some(entry => entry.title === '收到 2 处座位变化')).toBe(true)
    expect(view.trace[0]?.title).toBe('生成三连座推荐方案')
  })

  it('S1→S2：限制变化与空位到达后 FREE 计 7、可用 6，提出保留 2 席的 2+1 等待确认，确认后才高亮', () => {
    const h = makeHarness()
    h.snapshot('S1')
    h.clock.now += 2000
    expect(h.evolve('S2')).toBe(true)
    let view = h.agent.getView()
    expect(view.state).toBe('NEGOTIATING')
    expect(view.planMode).toBe('PENDING')
    expect(view.plan).toMatchObject({
      kind: 'SPLIT',
      status: 'pending',
      cellIds: ['6-13', '6-14', '7-14'],
      overlap: 2,
      retainedCellIds: ['6-13', '6-14'],
      addedCellIds: ['7-14'],
    })
    expect(view.pending?.signature).toBe(view.plan?.signature)
    expect(view.decision.counts).toMatchObject({ eligible: 6, strict: 0, gap: 0, split: 1 })
    expect(view.pending?.revision).toBe(view.revision)
    expect(view.explanation.title).toBe('需要协商：可以前后排 2+1 吗？')
    expect(view.explanation.summary).toContain('可以保留刚才的 2 个位置，第三位坐正后方吗？')
    expect(view.explanation.reasons.join(' ')).toContain('只放宽“连续相邻”这一条')
    expect(view.trace.some(entry => entry.title === '原方案失效，已撤回')).toBe(true)
    expect(view.trace[0]?.title).toContain('提出协商方案：前后排 2+1')

    h.clock.now += 1000
    const accepted = h.agent.acceptPending(h.clock.now)
    expect(accepted.ok).toBe(true)
    view = h.agent.getView()
    expect(view.state).toBe('ACTIVE')
    expect(view.planMode).toBe('ACTIVE')
    expect(view.plan?.status).toBe('accepted')
    expect(view.plan?.cellIds).toEqual(['6-13', '6-14', '7-14'])
    expect(view.memory.feedback.SPLIT).toEqual({ accepted: 1, rejected: 0 })
    expect(h.memoryEvents.at(-1)?.feedback.SPLIT.accepted).toBe(1)
    expect(view.explanation.title).toBe('已采用替代方案')
    expect(view.explanation.summary).toContain('不会预留座位')
    expect(view.alternatives).toEqual([])
    expect(h.agent.acceptPending(h.clock.now).ok).toBe(false)
  })

  it('待确认期间仅采集时间更新（心跳）不撤回方案，并推进修订号使确认仍有效', () => {
    const h = makeHarness()
    h.snapshot('S1')
    h.clock.now += 1000
    h.evolve('S2')
    const before = h.agent.getView()
    h.clock.now += 5000
    const heartbeat = stageSnapshot(TEMPLATE_V1, 'S2', {
      keys: h.getKeys(),
      captureAt: h.clock.now,
    })
    expect(heartbeat.input.latestCaptureTime).not.toBe(before.latestCaptureTime)
    expect(h.agent.onSeatsChanged({ ...heartbeat.input, cause: 'state' }, h.clock.now)).toBe(true)
    const after = h.agent.getView()
    expect(after.state).toBe('NEGOTIATING')
    expect(after.plan?.signature).toBe(before.plan?.signature)
    expect(after.revision).toBe(before.revision + 1)
    expect(after.plan?.revision).toBe(after.revision)
    expect(h.agent.acceptPending(h.clock.now).ok).toBe(true)
  })

  it('接受前目标位被占或出现更优三连座时，旧待确认方案撤回，不能沿用上一轮同意', () => {
    const h = makeHarness()
    h.snapshot('S1')
    h.clock.now += 1000
    h.evolve('S2')
    expect(h.agent.getView().state).toBe('NEGOTIATING')

    h.clock.now += 1000
    h.evolveFree(
      [
        [2, 7],
        [2, 8],
        [6, 14],
        [6, 15],
        [7, 2],
        [7, 14],
      ],
      [[6, 15]],
    )
    expect(h.agent.getView().state).toBe('WAITING')
    expect(h.agent.getView().plan).toBeNull()
    const result = h.agent.acceptPending(h.clock.now)
    expect(result).toEqual({ ok: false, reason: 'NO_PENDING' })
    expect(h.agent.getView().plan).toBeNull()
    expect(h.agent.getView().trace.some(entry => entry.title === '待确认方案已失效，已撤回')).toBe(
      true,
    )

    const h2 = makeHarness()
    h2.snapshot('S1')
    h2.clock.now += 1000
    h2.evolve('S2')
    h2.clock.now += 1000
    h2.evolveFree(
      [
        [2, 7],
        [2, 8],
        [6, 13],
        [6, 14],
        [6, 15],
        [7, 2],
      ],
      [],
    )
    const view = h2.agent.getView()
    expect(view.state).toBe('ACTIVE')
    expect(view.plan?.kind).toBe('STRICT')
    expect(view.plan?.cellIds).toEqual(['6-13', '6-14', '6-15'])
    expect(h2.agent.acceptPending(h2.clock.now)).toEqual({ ok: false, reason: 'NO_PENDING' })
    expect(h2.agent.getView().trace.some(entry => entry.title === '出现三连座，切回严格方案')).toBe(
      true,
    )
  })

  it('S3-1：从 S1 固定暂停推荐位后换空位到同排末端，提出隔一席并跳过被暂停座位', () => {
    const h = makeHarness()
    h.snapshot('S1')
    h.clock.now += 1000
    h.evolve('S3_GAP')
    const view = h.agent.getView()
    expect(view.state).toBe('NEGOTIATING')
    expect(view.plan).toMatchObject({
      kind: 'GAP',
      status: 'pending',
      cellIds: ['6-13', '6-14', '6-16'],
      skippedCellId: '6-15',
      overlap: 2,
      retainedCellIds: ['6-13', '6-14'],
    })
    expect(view.explanation.title).toBe('需要协商：可以同排隔一席吗？')
    expect(view.explanation.summary).toContain(
      '可以保留刚才的 2 个位置，另一位移到同排隔一个座位的位置吗？',
    )
    expect(view.decision.counts).toMatchObject({ strict: 0, gap: 1, split: 0 })
    expect(h.agent.acceptPending(h.clock.now).ok).toBe(true)
    expect(h.agent.getView().memory.feedback.GAP).toEqual({ accepted: 1, rejected: 0 })
  })

  it('S3-2：三种形状均无解时进入等待，不提出协商，并解释当前无匹配组合', () => {
    const h = makeHarness()
    h.snapshot('S1')
    h.clock.now += 1000
    h.evolve('S3_NONE')
    const view = h.agent.getView()
    expect(view.state).toBe('WAITING')
    expect(view.plan).toBeNull()
    expect(view.decision.waitReason).toBe('NO_COMBINATION')
    expect(view.decision.counts).toMatchObject({
      eligible: 6,
      pending: 0,
      strict: 0,
      gap: 0,
      split: 0,
    })
    expect(view.explanation.title).toBe('暂时没有合适的组合')
    expect(view.explanation.summary).toContain('不会提出无效问题')
    expect(view.trace[0]?.title).toContain('暂无合适组合：没有匹配的组合')
    expect(h.agent.acceptPending(h.clock.now)).toEqual({ ok: false, reason: 'NO_PENDING' })
  })
})

describe('协商拒绝、替代切换与偏好记忆', () => {
  it('拒绝具体 2+1 方案后本次任务不再询问同一组合；其他变化仍保持等待', () => {
    const h = makeHarness()
    h.snapshot('S1')
    h.clock.now += 1000
    h.evolve('S2')
    const rejectedSignature = h.agent.getView().plan!.signature
    expect(h.agent.rejectPending('candidate', h.clock.now)).toEqual({ ok: true })
    let view = h.agent.getView()
    expect(view.state).toBe('WAITING')
    expect(view.plan).toBeNull()
    expect(view.decision.waitReason).toBe('ALL_REJECTED')
    expect(view.rejectedKinds).toEqual([])
    expect(view.explanation.title).toBe('已记住你的拒绝，继续等待')
    expect(view.memory.feedback.SPLIT).toEqual({ accepted: 0, rejected: 1 })
    expect(h.memoryEvents.at(-1)?.feedback.SPLIT.rejected).toBe(1)

    h.clock.now += 1000
    h.evolveFree([...STAGE_DEFINITIONS.find(item => item.key === 'S2')!.free], [[6, 15]], {
      patch: { '1-6': { displayState: 'RESERVED_BY_ITEM' } },
    })
    view = h.agent.getView()
    expect(view.state).toBe('WAITING')
    expect(view.plan).toBeNull()
    expect(view.trace.filter(entry => entry.title.startsWith('提出协商方案'))).toHaveLength(1)
    expect(h.agent.acceptPending(h.clock.now).ok).toBe(false)

    h.clock.now += 1000
    const alt = h.evolve('S3_GAP')
    expect(alt).toBe(true)
    view = h.agent.getView()
    expect(view.state).toBe('NEGOTIATING')
    expect(view.plan?.kind).toBe('GAP')
    expect(view.plan?.signature).not.toBe(rejectedSignature)
    expect(view.rejectedKinds).toEqual([])
  })

  it('拒绝后若存在同类型其他组合则继续询问，不重复问已被拒的同一组', () => {
    const h = makeHarness()
    h.snapshot('S1')
    h.clock.now += 1000
    h.evolveFree(
      [
        [2, 7],
        [2, 8],
        [6, 13],
        [6, 14],
        [6, 15],
        [7, 2],
        [7, 14],
        [7, 15],
      ],
      [[6, 15]],
    )
    let view = h.agent.getView()
    expect(view.state).toBe('NEGOTIATING')
    expect(view.alternatives).toHaveLength(2)
    expect(view.plan?.cellIds).toEqual(['6-13', '6-14', '7-14'])
    const first = view.plan!
    const secondSignature = view.alternatives.find(item => !item.selected)!.signature
    expect(view.alternatives[0]).toMatchObject({ selected: true, rank: 1, kindLabel: '前后排 2+1' })

    expect(h.agent.rejectPending('candidate', h.clock.now)).toEqual({ ok: true })
    view = h.agent.getView()
    expect(view.state).toBe('NEGOTIATING')
    expect(view.plan?.signature).toBe(secondSignature)
    expect(view.plan?.signature).not.toBe(first.signature)
    expect(view.plan?.overlap).toBe(1)
    expect(view.explanation.summary).toContain('可以保留刚才的 1 个位置')
    expect(view.memory.feedback.SPLIT.rejected).toBe(1)

    expect(h.agent.rejectPending('candidate', h.clock.now)).toEqual({ ok: true })
    view = h.agent.getView()
    expect(view.state).toBe('WAITING')
    expect(view.decision.waitReason).toBe('ALL_REJECTED')
    expect(view.memory.feedback.SPLIT.rejected).toBe(2)
    expect(view.alternatives).toEqual([])
  })

  it('可在多个可行替代之间切换待确认方案，切换后仍需显式确认', () => {
    const h = makeHarness()
    h.snapshot('S1')
    h.clock.now += 1000
    h.evolveFree(
      [
        [2, 7],
        [2, 8],
        [6, 13],
        [6, 14],
        [6, 15],
        [7, 2],
        [7, 14],
        [7, 15],
      ],
      [[6, 15]],
    )
    const view = h.agent.getView()
    const first = view.plan!
    const second = view.alternatives.find(item => !item.selected)!
    expect(h.agent.selectAlternative('SPLIT:not-exist', h.clock.now)).toEqual({
      ok: false,
      reason: 'UNKNOWN_ALTERNATIVE',
    })
    h.clock.now += 100
    const result = h.agent.selectAlternative(second.signature, h.clock.now)
    expect(result.ok).toBe(true)
    const next = h.agent.getView()
    expect(next.state).toBe('NEGOTIATING')
    expect(next.plan?.signature).toBe(second.signature)
    expect(next.plan?.cellIds).toEqual(['6-14', '7-14', '7-15'])
    expect(next.plan?.status).toBe('pending')
    expect(next.plan?.revision).toBe(next.revision)
    expect(next.plan?.signature).not.toBe(first.signature)
    expect(next.alternatives.find(item => item.selected)?.signature).toBe(second.signature)
    expect(next.explanation.summary).toContain('可以保留刚才的 1 个位置')
    expect(next.trace[0]?.title).toBe('切换待确认方案')
    expect(h.agent.selectAlternative(second.signature, h.clock.now).ok).toBe(true)
    expect(h.agent.acceptPending(h.clock.now).ok).toBe(true)
    expect(h.agent.getView().plan?.cellIds).toEqual(['6-14', '7-14', '7-15'])
    expect(h.agent.getView().memory.feedback.SPLIT.accepted).toBe(1)
  })

  it('“只等同排”会在本次任务排除全部替代坐法，S3-1 也不再提出隔位；重新勾选可恢复协商', () => {
    const h = makeHarness()
    h.snapshot('S1')
    h.clock.now += 1000
    h.evolve('S2')
    expect(h.agent.rejectPending('strict_only', h.clock.now)).toEqual({ ok: true })
    let view = h.agent.getView()
    expect(view.state).toBe('WAITING')
    expect(view.rejectedKinds.sort()).toEqual(['GAP', 'SPLIT'])
    expect(view.explanation.title).toBe('已记住：只等同排三连座')
    expect(view.explanation.summary).toContain('不再重复询问替代坐法')
    expect(view.memory.feedback.SPLIT.rejected).toBe(1)

    h.clock.now += 1000
    h.evolve('S3_GAP')
    view = h.agent.getView()
    expect(view.state).toBe('WAITING')
    expect(view.plan).toBeNull()
    expect(view.decision.waitReason).toBe('ALL_REJECTED')
    expect(view.explanation.title).toBe('已记住：只等同排三连座')

    h.clock.now += 1000
    expect(h.agent.setAllowedKinds({ GAP: false, SPLIT: true }, h.clock.now)).toBe(true)
    view = h.agent.getView()
    expect(view.state).toBe('WAITING')
    expect(view.decision.waitReason).toBe('RELAXATION_DISABLED')
    expect(view.explanation.title).toBe('按你的设置只等同排三连座')

    h.clock.now += 1000
    expect(h.agent.setAllowedKinds({ GAP: true, SPLIT: true }, h.clock.now)).toBe(true)
    view = h.agent.getView()
    expect(view.state).toBe('NEGOTIATING')
    expect(view.plan?.kind).toBe('GAP')
    expect(view.plan?.cellIds).toEqual(['6-13', '6-14', '6-16'])
    expect(view.objective.allowGap).toBe(true)
    expect(view.objective.allowSplit).toBe(true)
  })

  it('关闭待确认坐法的协商开关会撤回提议并等待；重新开启后恢复协商', () => {
    const h = makeHarness()
    h.snapshot('S1')
    h.clock.now += 1000
    h.evolve('S2')
    expect(h.agent.getView().state).toBe('NEGOTIATING')
    expect(h.agent.setAllowedKinds({ GAP: true, SPLIT: false }, h.clock.now)).toBe(true)
    let view = h.agent.getView()
    expect(view.state).toBe('WAITING')
    expect(view.plan).toBeNull()
    expect(view.decision.waitReason).toBe('RELAXATION_DISABLED')
    expect(view.explanation.summary).toContain('不会主动提出放宽')
    expect(view.trace.some(entry => entry.title === '替代坐法设置已更新')).toBe(true)
    expect(h.agent.setAllowedKinds({ GAP: true, SPLIT: false }, h.clock.now)).toBe(false)
    h.clock.now += 1000
    expect(h.agent.setAllowedKinds({ GAP: true, SPLIT: true }, h.clock.now)).toBe(true)
    view = h.agent.getView()
    expect(view.state).toBe('NEGOTIATING')
    expect(view.plan?.kind).toBe('SPLIT')
    expect(view.plan?.overlap).toBe(2)
  })

  it('切换偏好区域会清除旧方案与重叠锚点，按新偏好重新评估；S2 不再声称保留刚才位置', () => {
    const h = makeHarness()
    h.snapshot('S0')
    expect(h.agent.setPreferenceZone('ROOF' as never, h.clock.now)).toBe(false)
    expect(h.agent.setPreferenceZone('FRONT_CENTER', h.clock.now)).toBe(false)
    expect(h.agent.setPreferenceZone('BACK_RIGHT', h.clock.now)).toBe(true)
    let view = h.agent.getView()
    expect(view.state).toBe('ACTIVE')
    expect(view.plan?.cellIds).toEqual(['6-13', '6-14', '6-15'])
    expect(view.objective.preferenceZone).toBe('BACK_RIGHT')
    expect(view.explanation.reasons.join(' ')).toContain('距你偏好的后区·右列共 8.5 格')
    expect(view.trace.some(entry => entry.title === '偏好区域已更新')).toBe(true)

    h.clock.now += 1000
    h.agent.setPreferenceZone('FRONT_LEFT', h.clock.now)
    view = h.agent.getView()
    expect(view.plan?.cellIds).toEqual(['2-7', '2-8', '2-9'])
    expect(view.explanation.reasons.join(' ')).toContain('距你偏好的前区·左列共 16.5 格')

    h.clock.now += 1000
    h.agent.setPreferenceZone('ANY', h.clock.now)
    view = h.agent.getView()
    expect(view.plan?.cellIds).toEqual(['2-7', '2-8', '2-9'])
    expect(view.explanation.reasons.join(' ')).toContain('按固定行列顺序')

    const h2 = makeHarness()
    h2.snapshot('S1')
    h2.clock.now += 1000
    h2.evolve('S2')
    expect(h2.agent.getView().plan?.overlap).toBe(2)
    h2.clock.now += 1000
    h2.agent.setPreferenceZone('BACK_RIGHT', h2.clock.now)
    view = h2.agent.getView()
    expect(view.state).toBe('NEGOTIATING')
    expect(view.plan?.overlap).toBe(0)
    expect(view.explanation.summary).toContain('可以改坐相邻前后排的 2+1 组合吗？')
    expect(view.explanation.summary).not.toContain('保留刚才的 2 个位置')
  })

  it('本机记忆开关、重置偏好与反馈回调工作正常', () => {
    const h = makeHarness({
      memory: withFeedback(
        { ...defaultMemory(), preferredZone: 'BACK_RIGHT' },
        'GAP',
        'rejected',
        '2026-12-28T01:00:00.000Z',
      ),
    })
    h.snapshot('S0')
    expect(h.agent.getView().objective.preferenceZone).toBe('BACK_RIGHT')
    expect(h.agent.getView().plan?.cellIds).toEqual(['6-13', '6-14', '6-15'])
    expect(h.agent.setRemember(false, h.clock.now)).toBe(true)
    expect(h.agent.setRemember(false, h.clock.now)).toBe(false)
    expect(h.memoryEvents.at(-1)?.remember).toBe(false)
    expect(h.agent.getView().memory.remember).toBe(false)
    h.clock.now += 1000
    h.agent.resetPreferences(h.clock.now)
    const view = h.agent.getView()
    expect(view.objective).toMatchObject({
      preferenceZone: 'FRONT_CENTER',
      allowGap: true,
      allowSplit: true,
    })
    expect(view.memory.feedback.GAP.rejected).toBe(0)
    expect(view.plan?.cellIds).toEqual(['2-7', '2-8', '2-9'])
    expect(view.explanation.title).toBe('推荐方案：同排三连座')
    expect(h.memoryEvents.at(-1)?.preferredZone).toBe('FRONT_CENTER')
  })
})

describe('异常、时效、重连、换版与终止', () => {
  it('90 秒边界：89.999s 与恰好 90s 仍有效，90.001s 撤回方案；恢复后原方案按新临时键恢复', () => {
    const h = makeHarness()
    h.snapshot('S0', TEMPLATE_V1, { captureAt: NOW })
    const oldPlanKeys = h.agent.getView().plan!.seatKeys
    expect(h.agent.getView().state).toBe('ACTIVE')
    expect(h.agent.onStale(NOW + 89_999)).toBe(false)
    expect(h.agent.onStale(NOW + 90_000)).toBe(false)
    expect(h.agent.getView().state).toBe('ACTIVE')
    expect(h.agent.onStale(NOW + 90_001)).toBe(true)
    let view = h.agent.getView()
    expect(view.state).toBe('SUSPENDED')
    expect(view.suspendedReason).toBe('STALE')
    expect(view.plan).toBeNull()
    expect(view.planMode).toBeNull()
    expect(view.explanation.title).toBe('数据超龄，已撤回建议')
    expect(view.anchorCellIds).toEqual(['2-7', '2-8', '2-9'])
    const traceCount = view.trace.length
    expect(h.agent.onStale(NOW + 91_000)).toBe(false)
    expect(h.agent.getView().trace).toHaveLength(traceCount)

    h.clock.now = NOW + 90_001
    h.snapshot('S0', TEMPLATE_V1, { captureAt: NOW + 90_001 })
    const newKeys = h.getKeys()
    view = h.agent.getView()
    expect(view.state).toBe('ACTIVE')
    expect(view.suspendedReason).toBeNull()
    expect(view.plan?.cellIds).toEqual(['2-7', '2-8', '2-9'])
    expect(view.plan?.seatKeys).toEqual([newKeys['2-7'], newKeys['2-8'], newKeys['2-9']])
    expect(view.plan?.seatKeys).not.toEqual(oldPlanKeys)
    expect(view.explanation.title).toBe('原方案已恢复')
    expect(view.anchorCellIds).toEqual([])
  })

  it('快照本身已超龄（>90s）时不进入 ACTIVE；恰好 90s 仍有效', () => {
    const valid = makeHarness()
    valid.snapshot('S0', TEMPLATE_V1, { captureAt: NOW - 90_000 })
    expect(valid.agent.getView().state).toBe('ACTIVE')
    const expired = makeHarness()
    expired.snapshot('S0', TEMPLATE_V1, { captureAt: NOW - 90_001 })
    const view = expired.agent.getView()
    expect(view.state).toBe('SUSPENDED')
    expect(view.suspendedReason).toBe('STALE')
    expect(view.plan).toBeNull()
    expect(view.explanation.title).toBe('数据超龄，已撤回建议')
  })

  it('状态推送时间超龄时同样立即撤回并挂起', () => {
    const h = makeHarness()
    h.snapshot('S0')
    h.clock.now = NOW + 1000
    const staleState = stageSnapshot(TEMPLATE_V1, 'S0', {
      keys: h.getKeys(),
      captureAt: NOW - 95_000,
    })
    expect(h.agent.onSeatsChanged({ ...staleState.input, cause: 'state' }, h.clock.now)).toBe(true)
    const view = h.agent.getView()
    expect(view.state).toBe('SUSPENDED')
    expect(view.suspendedReason).toBe('STALE')
    expect(view.plan).toBeNull()
  })

  it('局部失效信号：S0 原方案被标记暂未确认时立即改选另一组三连座，不进入挂起', () => {
    const h = makeHarness()
    h.snapshot('S0')
    h.clock.now += 1000
    const invalidState = stageSnapshot(TEMPLATE_V1, 'S0', {
      keys: h.getKeys(),
      captureAt: h.clock.now,
      patch: { '2-8': { displayState: 'UNCONFIRMED' } },
    })
    expect(h.agent.onSeatsChanged({ ...invalidState.input, cause: 'invalid' }, h.clock.now)).toBe(
      true,
    )
    const view = h.agent.getView()
    expect(view.state).toBe('ACTIVE')
    expect(view.plan?.cellIds).toEqual(['6-13', '6-14', '6-15'])
    expect(view.decision.counts).toMatchObject({ strict: 1, pending: 1 })
    expect(view.trace.some(entry => entry.title === '原方案失效，已撤回')).toBe(true)
    expect(view.trace.some(entry => entry.detail.includes('暂未确认'))).toBe(true)
  })

  it('S1 唯一三连座受影响时进入待确认等待；恢复新有效帧后自动恢复并说明原因', () => {
    const h = makeHarness()
    h.snapshot('S1')
    h.clock.now += 1000
    const invalidState = stageSnapshot(TEMPLATE_V1, 'S1', {
      keys: h.getKeys(),
      captureAt: h.clock.now,
      patch: { '6-14': { displayState: 'UNCONFIRMED' } },
    })
    h.agent.onSeatsChanged({ ...invalidState.input, cause: 'invalid' }, h.clock.now)
    let view = h.agent.getView()
    expect(view.state).toBe('WAITING')
    expect(view.decision.waitReason).toBe('PENDING_CONFIRMATION')
    expect(view.plan).toBeNull()
    expect(view.explanation.title).toBe('暂时无法确认合适组合')
    expect(view.explanation.summary).toContain('仍有 1 个座位待确认')

    h.clock.now += 2000
    h.evolve('S1')
    view = h.agent.getView()
    expect(view.state).toBe('ACTIVE')
    expect(view.plan?.cellIds).toEqual(['6-13', '6-14', '6-15'])
    expect(view.explanation.title).toBe('原方案已恢复')
    expect(view.anchorCellIds).toEqual([])
  })

  it('限制字段缺省视为待核：不进入方案，且可作为“待确认”提示依据', () => {
    const h = makeHarness()
    h.snapshot('S2', TEMPLATE_V1, { patch: { '6-15': { displayState: 'FREE', restricted: null } } })
    const view = h.agent.getView()
    expect(view.state).toBe('NEGOTIATING')
    expect(view.plan?.kind).toBe('SPLIT')
    expect(view.plan?.cellIds).toEqual(['6-13', '6-14', '7-14'])
    expect(view.plan?.cellIds).not.toContain('6-15')
    expect(view.decision.counts.pending).toBe(1)
  })

  it('重复或旧版事件不影响当前方案；无关座位变化不打断有效方案', () => {
    const h = makeHarness()
    h.snapshot('S1')
    const before = h.agent.getView()
    const oldLayoutEvent = stageSnapshot(TEMPLATE_V1, 'S1', { keys: h.getKeys(), captureAt: NOW })
    expect(
      h.agent.onSeatsChanged({ ...oldLayoutEvent.input, layoutVersion: 9, cause: 'state' }, NOW),
    ).toBe(false)
    const duplicate = stageSnapshot(TEMPLATE_V1, 'S1', { keys: h.getKeys(), captureAt: NOW })
    expect(h.agent.onSeatsChanged({ ...duplicate.input, cause: 'state' }, NOW)).toBe(false)
    expect(h.agent.getView().plan?.signature).toBe(before.plan?.signature)

    h.clock.now += 1000
    h.evolveFree(STAGE_DEFINITIONS.find(item => item.key === 'S1')!.free, [], {
      patch: { '4-1': { restricted: true } },
    })
    const after = h.agent.getView()
    expect(after.state).toBe('ACTIVE')
    expect(after.plan?.signature).toBe(before.plan?.signature)
    expect(after.plan?.acceptedAt).toBe(before.plan?.acceptedAt)
    expect(
      after.trace.some(
        entry => entry.title === '原方案失效，已撤回' && entry.id > (before.trace[0]?.id ?? 0),
      ),
    ).toBe(false)
    expect(after.trace[0]?.title).toBe('收到 1 处座位变化')
  })

  it('断线立即撤回并保留锚点；重连后新页面键恢复原方案，旧键不跨页复用', () => {
    const h = makeHarness()
    h.snapshot('S1')
    const oldKeys = h.getKeys()
    h.clock.now += 1000
    expect(h.agent.onStreamLost(h.clock.now)).toBe(true)
    let view = h.agent.getView()
    expect(view.state).toBe('SUSPENDED')
    expect(view.suspendedReason).toBe('STREAM_LOST')
    expect(view.plan).toBeNull()
    expect(view.anchorCellIds).toEqual(['6-13', '6-14', '6-15'])
    expect(view.explanation.title).toBe('连接中断，已撤回建议')
    const countAfterLoss = view.trace.length
    expect(h.agent.onStreamLost(h.clock.now + 100)).toBe(false)
    expect(h.agent.getView().trace).toHaveLength(countAfterLoss)

    const stateWhileSuspended = stageSnapshot(TEMPLATE_V1, 'S1', {
      keys: oldKeys,
      captureAt: h.clock.now + 200,
    })
    expect(
      h.agent.onSeatsChanged({ ...stateWhileSuspended.input, cause: 'invalid' }, h.clock.now + 200),
    ).toBe(false)
    expect(h.agent.getView().state).toBe('SUSPENDED')

    h.clock.now += 1000
    const rebound = h.freshSnapshot('S1')
    expect(rebound.apply()).toBe(true)
    view = h.agent.getView()
    expect(view.state).toBe('ACTIVE')
    expect(view.explanation.title).toBe('原方案已恢复')
    expect(view.plan?.cellIds).toEqual(['6-13', '6-14', '6-15'])
    expect(view.plan?.seatKeys).toEqual([
      rebound.built.keys['6-13'],
      rebound.built.keys['6-14'],
      rebound.built.keys['6-15'],
    ])
    expect(view.plan?.seatKeys).not.toEqual([oldKeys['6-13'], oldKeys['6-14'], oldKeys['6-15']])
  })

  it('断线时待确认方案不保留同意语义，重连后重新提议并要求确认', () => {
    const h = makeHarness()
    h.snapshot('S1')
    h.clock.now += 1000
    h.evolve('S2')
    expect(h.agent.getView().state).toBe('NEGOTIATING')
    h.clock.now += 500
    h.agent.onStreamLost(h.clock.now)
    expect(h.agent.getView().pending).toBeNull()
    expect(h.agent.acceptPending(h.clock.now).ok).toBe(false)
    h.clock.now += 1000
    h.freshSnapshot('S2').apply()
    const view = h.agent.getView()
    expect(view.state).toBe('NEGOTIATING')
    expect(view.plan?.kind).toBe('SPLIT')
    expect(view.plan?.overlap).toBe(2)
    expect(view.plan?.status).toBe('pending')
  })

  it('布局换版：撤回旧方案，按 v2 重取 106 座快照并重新规划', () => {
    const h = makeHarness()
    h.snapshot('S0')
    h.clock.now += 1000
    expect(h.agent.onLayoutChanged(2, h.clock.now)).toBe(true)
    let view = h.agent.getView()
    expect(view.state).toBe('SUSPENDED')
    expect(view.suspendedReason).toBe('LAYOUT_RELOAD')
    expect(view.plan).toBeNull()
    expect(view.explanation.title).toBe('布局版本已更新（v1 → v2）')
    expect(h.agent.onLayoutChanged(2, h.clock.now)).toBe(false)
    expect(h.agent.onLayoutChanged(1, h.clock.now)).toBe(false)

    h.clock.now += 1000
    const rebound = h.freshSnapshot('S0', TEMPLATE_V2)
    expect(rebound.apply()).toBe(true)
    view = h.agent.getView()
    expect(view.state).toBe('ACTIVE')
    expect(view.layoutVersion).toBe(2)
    expect(view.plan?.layoutVersion).toBe(2)
    expect(view.plan?.cellIds).toEqual(['2-7', '2-8', '2-9'])
    expect(view.trace.some(entry => entry.title.includes('布局版本更新为 v2'))).toBe(true)
    expect(view.trace.some(entry => entry.title === '按布局 v2 重新绑定')).toBe(true)
  })

  it('未知布局版本或同名不同布局的 110 座快照停用自动规划，但后续已知布局可恢复', () => {
    const h = makeHarness()
    h.snapshot('S0')
    h.clock.now += 1000
    h.agent.onLayoutChanged(99, h.clock.now)
    const unknown = stageSnapshot(TEMPLATE_V1, 'S0', { captureAt: h.clock.now, page: 'p99' })
    const result = h.agent.onSnapshot({ ...unknown.input, layoutVersion: 99 }, h.clock.now)
    expect(result).toBe(false)
    let view = h.agent.getView()
    expect(view.state).toBe('LAYOUT_UNSUPPORTED')
    expect(view.layoutVersion).toBe(99)
    expect(view.plan).toBeNull()
    expect(view.mappingError).toContain('v99')
    expect(view.explanation.title).toBe('当前布局无法确认连座')
    expect(view.explanation.summary).toContain('普通座位图仍可查看')
    expect(
      h.agent.onSeatsChanged({ ...unknown.input, layoutVersion: 99, cause: 'state' }, h.clock.now),
    ).toBe(false)
    expect(h.agent.onStreamLost(h.clock.now)).toBe(false)

    h.clock.now += 1000
    const replay = buildSnapshot(TEMPLATE_REPLAY_FIXTURE, {
      stage: 'S0',
      captureAt: h.clock.now,
      page: 'preplay',
    })
    expect(h.agent.onLayoutChanged(1, h.clock.now)).toBe(true)
    expect(h.agent.getView().state).toBe('SUSPENDED')
    expect(h.agent.getView().suspendedReason).toBe('LAYOUT_RELOAD')
    // 同样的版号却送入不同布局（同名同容量 110 座）也必须拒绝映射。
    expect(h.agent.onSnapshot({ ...replay.input, layoutVersion: 1 }, h.clock.now)).toBe(false)
    view = h.agent.getView()
    expect(view.state).toBe('LAYOUT_UNSUPPORTED')
    expect(view.mappingError).toContain('坐标')

    // 数据源修复后重新获取正确快照即可恢复规划，不需要重启页面。
    h.clock.now += 1000
    h.freshSnapshot('S0').apply()
    view = h.agent.getView()
    expect(view.state).toBe('ACTIVE')
    expect(view.layoutVersion).toBe(1)
    expect(view.mappingError).toBeNull()
    expect(view.plan?.cellIds).toEqual(['2-7', '2-8', '2-9'])
  })

  it('教室关闭后清空方案并终止，忽略后续快照；重新开始新任务使用新快照恢复规划', () => {
    const h = makeHarness()
    h.snapshot('S0')
    h.clock.now += 1000
    h.agent.onClosed('教室当前不可用', h.clock.now)
    let view = h.agent.getView()
    expect(view.state).toBe('ENDED')
    expect(view.endedReason).toBe('ROOM_CLOSED')
    expect(view.plan).toBeNull()
    expect(view.explanation.title).toBe('教室当前不可用，规划已结束')
    expect(view.explanation.summary).toContain('教室当前不可用')
    const logCount = view.trace.length
    h.agent.onClosed('教室当前不可用', h.clock.now + 10)
    expect(h.agent.getView().trace).toHaveLength(logCount)
    h.clock.now += 1000
    h.freshSnapshot('S0').apply()
    expect(h.agent.getView().state).toBe('ENDED')
    expect(h.agent.getView().plan).toBeNull()
    expect(h.agent.beginNewTask(h.clock.now + 100)).toBe(true)
    expect(h.agent.getView().state).toBe('IDLE')
    expect(h.agent.getView().trace[0]?.title).toBe('开始新的同行规划')
    expect(h.agent.beginNewTask(h.clock.now + 200)).toBe(false)
    h.clock.now += 5000
    h.freshSnapshot('S0').apply()
    view = h.agent.getView()
    expect(view.state).toBe('ACTIVE')
    expect(view.plan?.cellIds).toEqual(['2-7', '2-8', '2-9'])
  })

  it('结束任务会清空方案与拒绝记录并保留长期记忆，之后可重新开始', () => {
    const remembered = withFeedback(
      { ...defaultMemory(), preferredZone: 'BACK_RIGHT' },
      'SPLIT',
      'rejected',
      '2026-12-28T01:00:00.000Z',
    )
    const h = makeHarness({ memory: remembered })
    h.snapshot('S1')
    h.clock.now += 1000
    h.evolve('S2')
    h.agent.rejectPending('strict_only', h.clock.now)
    expect(h.agent.cancelTask(h.clock.now + 100)).toBe(true)
    let view = h.agent.getView()
    expect(view.state).toBe('ENDED')
    expect(view.endedReason).toBe('CANCELLED')
    expect(view.plan).toBeNull()
    expect(view.rejectedKinds).toEqual([])
    expect(view.memory.feedback.SPLIT.rejected).toBe(2)
    expect(view.memory.preferredZone).toBe('BACK_RIGHT')
    expect(view.explanation.title).toBe('已结束本次同行规划')
    expect(h.agent.cancelTask(h.clock.now + 200)).toBe(false)
    const stale = stageSnapshot(TEMPLATE_V1, 'S0', {
      keys: h.getKeys(),
      captureAt: h.clock.now + 300,
    })
    expect(h.agent.onSeatsChanged({ ...stale.input, cause: 'state' }, h.clock.now + 300)).toBe(
      false,
    )
    expect(h.agent.acceptPending(h.clock.now).ok).toBe(false)
    expect(h.agent.acknowledgeActive(h.clock.now).ok).toBe(false)
    expect(h.agent.beginNewTask(h.clock.now + 400)).toBe(true)
    h.clock.now += 5000
    h.freshSnapshot('S0').apply()
    view = h.agent.getView()
    expect(view.state).toBe('ACTIVE')
    expect(view.objective.preferenceZone).toBe('BACK_RIGHT')
    expect(view.plan?.cellIds).toEqual(['6-13', '6-14', '6-15'])
    expect(view.rejectedKinds).toEqual([])
  })

  it('采集时间为空视为无有效观测，全部按暂未确认等待，不产生推荐', () => {
    const h = makeHarness()
    const built = buildSnapshot(TEMPLATE_V1, { stage: 'S0', latestCaptureTime: null })
    h.agent.onSnapshot(built.input, NOW)
    const view = h.agent.getView()
    expect(view.state).toBe('WAITING')
    expect(view.plan).toBeNull()
    expect(view.decision.waitReason).toBe('PENDING_CONFIRMATION')
    expect(view.decision.counts).toMatchObject({ eligible: 0, pending: 110 })
    expect(view.explanation.title).toBe('暂时无法确认合适组合')
  })

  it('公开读取器返回副本；待确认期间无关变化保持提议并刷新修订号与轨迹', () => {
    const h = makeHarness()
    expect(h.agent.getState()).toBe('IDLE')
    expect(h.agent.getRevision()).toBe(0)
    expect(h.agent.getMemory()).toEqual(defaultMemory())
    const memoryCopy = h.agent.getMemory()
    memoryCopy.preferredZone = 'ANY'
    expect(h.agent.getMemory().preferredZone).toBe('FRONT_CENTER')

    h.snapshot('S1')
    h.clock.now += 1000
    h.evolve('S2')
    const before = h.agent.getView()
    expect(before.state).toBe('NEGOTIATING')
    expect(h.agent.getState()).toBe('NEGOTIATING')
    expect(h.agent.getRevision()).toBe(before.revision)

    h.clock.now += 1000
    h.evolve('S2', TEMPLATE_V1, { patch: { '1-6': { displayState: 'RESERVED_BY_ITEM' } } })
    const after = h.agent.getView()
    expect(after.state).toBe('NEGOTIATING')
    expect(after.plan?.signature).toBe(before.plan?.signature)
    expect(after.revision).toBe(before.revision + 1)
    expect(after.plan?.revision).toBe(after.revision)
    expect(after.trace[0]?.title).toBe('复核待确认方案')
    expect(after.trace[0]?.phase).toBe('DECIDE')
    expect(h.agent.acceptPending(h.clock.now).ok).toBe(true)
  })

  it('决策轨迹长度封顶为最近 80 条', () => {
    const h = makeHarness()
    h.snapshot('S1')
    for (let index = 0; index < 32; index += 1) {
      h.clock.now += 1000
      h.evolve(index % 2 === 0 ? 'S2' : 'S1')
    }
    const view = h.agent.getView()
    expect(view.trace).toHaveLength(80)
    expect(view.trace[0]!.id).toBeGreaterThan(80)
  })

  it('未先收到 layout 事件而直接刷新到新版本快照时，也按换版重绑处理并清空旧方案', () => {
    const h = makeHarness()
    h.snapshot('S0')
    h.clock.now += 1000
    const rebuilt = h.freshSnapshot('S0', TEMPLATE_V2)
    expect(h.agent.onSnapshot(rebuilt.built.input, h.clock.now)).toBe(true)
    const view = h.agent.getView()
    expect(view.state).toBe('ACTIVE')
    expect(view.layoutVersion).toBe(2)
    expect(view.plan?.layoutVersion).toBe(2)
    expect(view.trace.some(entry => entry.title === '布局版本更新为 v2')).toBe(true)
    expect(view.trace.some(entry => entry.title === '按布局 v2 完成重绑')).toBe(true)
  })

  it('视图输出为副本，修改外部对象不影响 Agent 内部状态', () => {
    const h = makeHarness()
    h.snapshot('S0')
    const view = h.agent.getView()
    view.plan!.cellIds.push('0-0')
    view.explanation.reasons.push('tamper')
    view.trace[0]!.title = 'tamper'
    view.memory.feedback.GAP.accepted = 99
    const again = h.agent.getView()
    expect(again.plan?.cellIds).toEqual(['2-7', '2-8', '2-9'])
    expect(again.explanation.reasons).not.toContain('tamper')
    expect(again.trace[0]?.title).not.toBe('tamper')
    expect(again.memory.feedback.GAP.accepted).toBe(0)
    expect(iso(NOW)).toBe('2026-12-28T02:00:00.000Z')
  })
})
