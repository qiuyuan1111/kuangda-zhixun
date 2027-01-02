import { describe, expect, it } from 'vitest'
import { SeatPlanAgent, type AgentInitOptions } from '../agent'
import {
  R1_AVOID_CELL,
  REPAIR_VARIANTS,
  repairVariantEligible,
  type RepairSpatialVariant,
} from '../experiments'
import { cellIdOf } from '../layouts'
import { bruteForceCandidates, candidateSignatureSet, generateCandidates } from '../solver'
import { TEMPLATE_V1, TEMPLATE_V2 } from '../templates'
import type { LayoutTemplate, PreferenceMemory, PlanKind } from '../types'
import { NOW, buildSnapshot } from './helpers'

const AVOID_ID = cellIdOf(R1_AVOID_CELL[0], R1_AVOID_CELL[1])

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
  let lastFree: ReadonlyArray<readonly [number, number]> = []
  let lastRestricted: ReadonlyArray<readonly [number, number]> = []

  const applyFree = (
    free: ReadonlyArray<readonly [number, number]>,
    restricted: ReadonlyArray<readonly [number, number]> = [],
    template: LayoutTemplate = TEMPLATE_V1,
  ) => {
    page += 1
    lastFree = free
    lastRestricted = restricted
    const built = buildSnapshot(template, {
      free,
      restricted,
      captureAt: clock.now,
      page: `p${page}`,
    })
    keys = { ...built.keys }
    return agent.onSnapshot(built.input, clock.now)
  }

  const applyVariant = (variant: RepairSpatialVariant, template: LayoutTemplate = TEMPLATE_V1) => {
    const definition = REPAIR_VARIANTS[variant]
    return applyFree(definition.free, [], template)
  }

  const reconnect = () => {
    page += 1
    const built = buildSnapshot(TEMPLATE_V1, {
      free: lastFree,
      restricted: lastRestricted,
      captureAt: clock.now,
      page: `p${page}`,
    })
    keys = { ...built.keys }
    return { built, ok: agent.onSnapshot(built.input, clock.now) }
  }

  const evolveFree = (
    free: ReadonlyArray<readonly [number, number]>,
    restricted: ReadonlyArray<readonly [number, number]> = [],
  ) => {
    lastFree = free
    lastRestricted = restricted
    const built = buildSnapshot(TEMPLATE_V1, {
      keys,
      free,
      restricted,
      captureAt: clock.now,
    })
    keys = { ...built.keys }
    return agent.onSeatsChanged({ ...built.input, cause: 'state' }, clock.now)
  }

  return {
    agent,
    clock,
    memoryEvents,
    applyFree,
    applyVariant,
    reconnect,
    evolveFree,
    getKeys: () => ({ ...keys }),
  }
}

describe('R-T02 / AG-05 R1 避开求解与穷举对照', () => {
  it('R1 与两个反例的候选集合与穷举一致，避开后几何结果符合 2+1 / 仅隔位 / 无解', () => {
    const expectedCounts: Record<
      RepairSpatialVariant,
      { eligible: number; STRICT: number; GAP: number; SPLIT: number }
    > = {
      R1: { eligible: 7, STRICT: 1, GAP: 0, SPLIT: 2 },
      R1_AVOID: { eligible: 6, STRICT: 0, GAP: 0, SPLIT: 1 },
      R1_AVOID_GAP: { eligible: 6, STRICT: 0, GAP: 1, SPLIT: 0 },
      R1_AVOID_NONE: { eligible: 6, STRICT: 0, GAP: 0, SPLIT: 0 },
    }
    const kinds: PlanKind[] = ['STRICT', 'GAP', 'SPLIT']
    for (const variant of Object.keys(expectedCounts) as RepairSpatialVariant[]) {
      const eligible = repairVariantEligible(TEMPLATE_V1, variant)
      const counts = expectedCounts[variant]
      expect(eligible.size).toBe(counts.eligible)
      const brute = bruteForceCandidates(TEMPLATE_V1, eligible)
      for (const kind of kinds) {
        const generated = generateCandidates(TEMPLATE_V1, eligible, kind)
        expect(candidateSignatureSet(generated)).toEqual(candidateSignatureSet(brute[kind]))
        expect(generated).toHaveLength(counts[kind])
      }
      if (variant === 'R1_AVOID') {
        expect(brute.SPLIT.map(item => item.cellIds)).toEqual([['6-13', '6-14', '7-14']])
      }
      if (variant === 'R1_AVOID_GAP') {
        expect(brute.GAP.map(item => item.cellIds)).toEqual([['6-13', '6-14', '6-16']])
      }
    }

    const r1 = makeHarness()
    expect(r1.applyVariant('R1')).toBe(true)
    expect(r1.agent.getView().plan).toMatchObject({
      kind: 'STRICT',
      cellIds: ['6-13', '6-14', '6-15'],
      overlap: 0,
    })
    expect(r1.agent.getView().decision.counts).toMatchObject({
      eligible: 7,
      strict: 1,
      gap: 0,
      split: 2,
    })

    const gap = makeHarness()
    gap.applyVariant('R1_AVOID_GAP')
    expect(gap.agent.avoidSeat(AVOID_ID, {}, gap.clock.now)).toBe(true)
    expect(gap.agent.getView()).toMatchObject({
      state: 'NEGOTIATING',
      plan: { kind: 'GAP', cellIds: ['6-13', '6-14', '6-16'] },
    })

    const none = makeHarness()
    none.applyVariant('R1_AVOID_NONE')
    expect(none.agent.avoidSeat(AVOID_ID, {}, none.clock.now)).toBe(true)
    const noneView = none.agent.getView()
    expect(noneView.state).toBe('WAITING')
    expect(noneView.plan).toBeNull()
    expect(noneView.pending).toBeNull()
    expect(noneView.decision).toMatchObject({
      outcome: 'WAIT',
      counts: { eligible: 6, strict: 0, gap: 0, split: 0 },
    })
    expect(noneView.explanation.summary).toContain('当前可用空座不足以组成允许的连座')
    for (const view of [gap.agent.getView(), noneView]) {
      expect(view.explanation.summary).not.toMatch(/\b\d+-\d+\b/)
      expect(view.explanation.reasons.join(' ')).not.toMatch(/\b\d+-\d+\b/)
    }
  })

  it('R1 学生发现损坏：避开原座立即重算为保留两位同伴的 2+1，等待确认后才采用', () => {
    const h = makeHarness()
    h.applyVariant('R1')
    const before = h.agent.getView()
    expect(before.state).toBe('ACTIVE')
    expect(before.avoidedCellIds).toEqual([])
    expect(before.keepPeers).toBe(false)
    expect(before.plan?.cellIds).toEqual(['6-13', '6-14', '6-15'])

    expect(h.agent.avoidSeat(AVOID_ID, { keepPeers: true }, h.clock.now)).toBe(true)
    const view = h.agent.getView()
    expect(view.revision).toBe(before.revision + 1)
    expect(view.avoidedCellIds).toEqual(['6-15'])
    expect(view.avoidedSeatKeys).toEqual([h.getKeys()['6-15']])
    expect(view.keepPeers).toBe(true)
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
    expect(view.decision.counts).toMatchObject({
      eligible: 6,
      pending: 0,
      strict: 0,
      gap: 0,
      split: 1,
    })
    expect(view.alternatives).toHaveLength(1)
    expect(view.alternatives[0]).toMatchObject({ kind: 'SPLIT', overlap: 2, selected: true })
    expect(view.plan?.cellIds).not.toContain('6-15')
    expect(view.explanation.title).toBe('需要协商：可以前后排 2+1 吗？')
    expect(view.explanation.summary).toContain('可以保留刚才的 2 个位置')
    expect(view.explanation.summary).not.toMatch(/\b\d+-\d+\b/)
    const reasonText = view.explanation.reasons.join(' ')
    expect(reasonText).toContain('优先保留原方案中 2 位同伴的位置')
    expect(reasonText).toContain('延续性：保留原方案 2 个位置')
    expect(view.trace.some(entry => entry.title === '加入本次避开集合')).toBe(true)
    expect(view.memory.feedback.SPLIT).toEqual({ accepted: 0, rejected: 0 })
    expect(h.memoryEvents).toHaveLength(0)
    const memoryText = JSON.stringify(view.memory)
    expect(memoryText).not.toContain('6-15')
    expect(memoryText).not.toContain('avoid')
    expect(memoryText).not.toContain('keepPeers')

    const accepted = h.agent.acceptPending(h.clock.now)
    expect(accepted.ok).toBe(true)
    const after = h.agent.getView()
    expect(after.state).toBe('ACTIVE')
    expect(after.plan).toMatchObject({
      status: 'accepted',
      kind: 'SPLIT',
      cellIds: ['6-13', '6-14', '7-14'],
    })
    expect(after.memory.feedback.SPLIT).toEqual({ accepted: 1, rejected: 0 })
    expect(h.memoryEvents).toHaveLength(1)
    expect(JSON.stringify(h.memoryEvents[0])).not.toContain('6-15')

    expect(h.agent.unavoidSeat(AVOID_ID, h.clock.now)).toBe(true)
    expect(h.agent.unavoidSeat(AVOID_ID, h.clock.now)).toBe(false)
    const undone = h.agent.getView()
    expect(undone.avoidedCellIds).toEqual([])
    expect(undone.avoidedSeatKeys).toEqual([])
    // 撤销只移除本地标记，不强制恢复已被替换的旧三连方案。
    expect(undone.plan).toMatchObject({
      status: 'accepted',
      kind: 'SPLIT',
      cellIds: ['6-13', '6-14', '7-14'],
    })
    expect(undone.trace.some(entry => entry.title === '撤销本次避开')).toBe(true)
  })

  it('保留未受影响的有效方案；避开命中原方案时撤回并重算，不接受含避开座的旧方案', () => {
    const h = makeHarness()
    h.applyFree(REPAIR_VARIANTS.R1.free)
    expect(h.agent.acknowledgeActive(h.clock.now).ok).toBe(true)
    const acceptedBefore = h.agent.getView()
    expect(acceptedBefore.plan).toMatchObject({
      status: 'accepted',
      cellIds: ['6-13', '6-14', '6-15'],
    })
    const revisionBefore = acceptedBefore.revision

    // 避开方案外的一席：已采用方案保持不变。
    expect(h.agent.avoidSeat('2-7', {}, h.clock.now)).toBe(true)
    const unaffected = h.agent.getView()
    expect(unaffected.revision).toBe(revisionBefore + 1)
    expect(unaffected.state).toBe('ACTIVE')
    expect(unaffected.plan).toMatchObject({ status: 'accepted', cellIds: ['6-13', '6-14', '6-15'] })
    expect(unaffected.avoidedCellIds).toEqual(['2-7'])
    expect(unaffected.decision.counts.eligible).toBe(6)
    expect(h.agent.acknowledgeActive(h.clock.now).ok).toBe(true)
    expect(h.agent.getView().revision).toBe(unaffected.revision)

    // 同席再次避开但更改保留同伴偏好：仅更新偏好并重算，不重复加入集合。
    expect(h.agent.avoidSeat('2-7', { keepPeers: false }, h.clock.now)).toBe(false)
    expect(h.agent.avoidSeat('2-7', { keepPeers: true }, h.clock.now)).toBe(true)
    const toggled = h.agent.getView()
    expect(toggled.avoidedCellIds).toEqual(['2-7'])
    expect(toggled.keepPeers).toBe(true)
    expect(toggled.plan).toMatchObject({ status: 'accepted', cellIds: ['6-13', '6-14', '6-15'] })

    // 避开已采用方案中的一席：立即撤回旧方案，新方案不得包含避开座。
    expect(h.agent.avoidSeat('6-15', {}, h.clock.now)).toBe(true)
    const invalidated = h.agent.getView()
    expect(invalidated.state).toBe('NEGOTIATING')
    expect(invalidated.plan).toMatchObject({
      kind: 'SPLIT',
      status: 'pending',
      cellIds: ['6-13', '6-14', '7-14'],
    })
    expect(invalidated.plan?.cellIds).not.toContain('6-15')
    expect(invalidated.alternatives.every(item => !item.signature.includes('6-15'))).toBe(true)
    expect(invalidated.trace.some(entry => entry.title === '原方案失效，已撤回')).toBe(true)
    expect(invalidated.explanation.reasons.join(' ')).toContain('保留同伴')
    expect(h.agent.acceptPending(h.clock.now).ok).toBe(true)
    expect(h.agent.getView().plan).toMatchObject({
      status: 'accepted',
      cellIds: ['6-13', '6-14', '7-14'],
    })
  })

  it('避开待确认方案中的座位会撤回提议并重算；备选列表与接受操作均使用本次可选集合', () => {
    const h = makeHarness()
    h.applyVariant('R1')
    h.agent.avoidSeat(AVOID_ID, {}, h.clock.now)
    expect(h.agent.getView().state).toBe('NEGOTIATING')

    // 新增 (6,16) 形成两个可行替代；避开待确认方案中的 (7,14) 后，只剩不含避开座的隔位候选或调整后的候选。
    h.evolveFree([...REPAIR_VARIANTS.R1_AVOID.free, [6, 16]])
    const before = h.agent.getView()
    expect(before.state).toBe('NEGOTIATING')
    expect(before.plan?.cellIds).not.toContain('6-15')
    expect(before.alternatives.length).toBeGreaterThanOrEqual(1)

    expect(h.agent.avoidSeat('7-14', {}, h.clock.now)).toBe(true)
    const next = h.agent.getView()
    expect(next.avoidedCellIds).toEqual(['6-15', '7-14'])
    expect(next.plan?.cellIds ?? []).not.toContain('7-14')
    expect(next.plan?.cellIds ?? []).not.toContain('6-15')
    expect(
      next.alternatives.every(
        item => !item.signature.includes('7-14') && !item.signature.includes('6-15'),
      ),
    ).toBe(true)
    if (next.state === 'NEGOTIATING') {
      expect(next.plan?.revision).toBe(next.revision)
      expect(h.agent.acceptPending(h.clock.now).ok).toBe(true)
      expect(h.agent.getView().plan?.cellIds ?? []).not.toContain('7-14')
    } else {
      expect(next.state).toBe('WAITING')
      expect(h.agent.acceptPending(h.clock.now).ok).toBe(false)
    }
  })

  it('拒绝 2+1 后不再反复询问；只等同排三连座后保持等待', () => {
    const h = makeHarness()
    h.applyVariant('R1')
    h.agent.avoidSeat(AVOID_ID, {}, h.clock.now)
    expect(h.agent.getView().state).toBe('NEGOTIATING')
    expect(h.agent.rejectPending('candidate', h.clock.now).ok).toBe(true)
    let view = h.agent.getView()
    expect(view.state).toBe('WAITING')
    expect(view.plan).toBeNull()
    expect(view.alternatives).toEqual([])
    expect(view.memory.feedback.SPLIT).toEqual({ accepted: 0, rejected: 1 })
    expect(
      view.trace.filter(entry => entry.title.startsWith('提出协商方案')).length,
    ).toBeGreaterThanOrEqual(1)
    const proposeCount = view.trace.filter(entry => entry.title.startsWith('提出协商方案')).length

    h.evolveFree([...REPAIR_VARIANTS.R1.free, [9, 13]])
    view = h.agent.getView()
    expect(view.state).toBe('WAITING')
    expect(view.plan).toBeNull()
    expect(view.trace.filter(entry => entry.title.startsWith('提出协商方案')).length).toBe(
      proposeCount,
    )

    const strict = makeHarness()
    strict.applyVariant('R1')
    strict.agent.avoidSeat(AVOID_ID, {}, strict.clock.now)
    expect(strict.agent.rejectPending('strict_only', strict.clock.now).ok).toBe(true)
    let strictView = strict.agent.getView()
    expect(strictView.state).toBe('WAITING')
    expect(strictView.plan).toBeNull()
    expect(strictView.alternatives).toEqual([])
    strict.evolveFree([...REPAIR_VARIANTS.R1.free, [9, 13]])
    strictView = strict.agent.getView()
    expect(strictView.state).toBe('WAITING')
    expect(strictView.plan).toBeNull()
  })
})

describe('R-T02 / AG-05 避开集合边界、重连与清理', () => {
  it('非法状态或未知座位不加入避开集合；已锁定状态不可避开；查询辅助不泄露未知键', () => {
    const h = makeHarness()
    expect(h.agent.avoidSeat('6-15', {}, h.clock.now)).toBe(false)
    expect(h.agent.cellIdForSeatKey('k_nope')).toBeNull()
    expect(h.agent.zoneTextForSeatKey('k_nope')).toBeNull()

    h.applyVariant('R1')
    const key615 = h.getKeys()['6-15']!
    expect(h.agent.cellIdForSeatKey(key615)).toBe('6-15')
    expect(h.agent.zoneTextForSeatKey(key615)).toBeTruthy()
    expect(h.agent.avoidSeat('99-99', {}, h.clock.now)).toBe(false)
    expect(h.agent.getView().avoidedCellIds).toEqual([])
    expect(h.agent.setKeepPeers(true, h.clock.now)).toBe(true)
    expect(h.agent.setKeepPeers(true, h.clock.now)).toBe(false)
    expect(h.agent.getView().keepPeers).toBe(true)

    h.agent.cancelTask(h.clock.now)
    expect(h.agent.avoidSeat(AVOID_ID, {}, h.clock.now)).toBe(false)
    expect(h.agent.unavoidSeat(AVOID_ID, h.clock.now)).toBe(false)
  })

  it('断流保留避开集合，同版同坐标重连后按新页临时键重映射并继续排除坏座', () => {
    const h = makeHarness()
    h.applyVariant('R1')
    const oldKey = h.getKeys()['6-15']!
    expect(h.agent.avoidSeat(AVOID_ID, { keepPeers: true }, h.clock.now)).toBe(true)
    expect(h.agent.onStreamLost(h.clock.now)).toBe(true)
    let view = h.agent.getView()
    expect(view.state).toBe('SUSPENDED')
    expect(view.plan).toBeNull()
    expect(view.avoidedCellIds).toEqual(['6-15'])
    expect(view.avoidedSeatKeys).toEqual([oldKey])
    expect(view.keepPeers).toBe(true)
    expect(h.agent.onStreamLost(h.clock.now)).toBe(false)

    h.clock.now += 1000
    const retried = h.reconnect()
    expect(retried.ok).toBe(true)
    view = h.agent.getView()
    const newKey = h.getKeys()['6-15']!
    expect(newKey).not.toBe(oldKey)
    expect(view.state).toBe('NEGOTIATING')
    expect(view.avoidedCellIds).toEqual(['6-15'])
    expect(view.avoidedSeatKeys).toEqual([newKey])
    expect(view.keepPeers).toBe(true)
    expect(view.plan).toMatchObject({
      kind: 'SPLIT',
      cellIds: ['6-13', '6-14', '7-14'],
      overlap: 2,
    })
    expect(view.plan?.cellIds).not.toContain('6-15')
    expect(view.explanation.reasons.join(' ')).toContain('优先保留原方案中 2 位同伴的位置')
    expect(view.explanation.reasons.join(' ')).toContain('保留同伴')
    expect(h.agent.acceptPending(h.clock.now).ok).toBe(true)
    expect(h.agent.getView().plan?.cellIds).toEqual(['6-13', '6-14', '7-14'])
  })

  it('同版但坐标映射不一致时映射失败并清空避开集合', () => {
    const h = makeHarness()
    h.applyVariant('R1')
    h.agent.avoidSeat(AVOID_ID, { keepPeers: true }, h.clock.now)
    const wrongTemplate = buildSnapshot(TEMPLATE_V2, {
      free: REPAIR_VARIANTS.R1.free,
      captureAt: h.clock.now,
      page: 'bad',
    })
    const mismatched = { ...wrongTemplate.input, layoutVersion: 1 }
    expect(h.agent.onSnapshot(mismatched, h.clock.now)).toBe(false)
    const view = h.agent.getView()
    expect(view.state).toBe('LAYOUT_UNSUPPORTED')
    expect(view.avoidedCellIds).toEqual([])
    expect(view.avoidedSeatKeys).toEqual([])
    expect(view.keepPeers).toBe(false)
    expect(view.plan).toBeNull()
    expect(view.trace.some(entry => entry.title === '布局映射校验未通过')).toBe(true)
  })

  it('换版、闭室、结束任务与开始新任务均清理避开集合与保留同伴偏好', () => {
    const layout = makeHarness()
    layout.applyVariant('R1')
    layout.agent.avoidSeat(AVOID_ID, { keepPeers: true }, layout.clock.now)
    expect(layout.agent.onLayoutChanged(2, layout.clock.now)).toBe(true)
    let view = layout.agent.getView()
    expect(view.state).toBe('SUSPENDED')
    expect(view.avoidedCellIds).toEqual([])
    expect(view.avoidedSeatKeys).toEqual([])
    expect(view.keepPeers).toBe(false)
    expect(layout.agent.onLayoutChanged(2, layout.clock.now)).toBe(false)

    const closed = makeHarness()
    closed.applyVariant('R1')
    closed.agent.avoidSeat(AVOID_ID, { keepPeers: true }, closed.clock.now)
    closed.agent.onClosed('教室当前不可用', closed.clock.now)
    view = closed.agent.getView()
    expect(view.state).toBe('ENDED')
    expect(view.avoidedCellIds).toEqual([])
    expect(view.keepPeers).toBe(false)
    expect(
      closed.agent.onSnapshot(
        buildSnapshot(TEMPLATE_V1, { free: REPAIR_VARIANTS.R1.free, captureAt: closed.clock.now })
          .input,
        closed.clock.now,
      ),
    ).toBe(false)

    const cancelled = makeHarness()
    cancelled.applyVariant('R1')
    cancelled.agent.avoidSeat(AVOID_ID, { keepPeers: true }, cancelled.clock.now)
    expect(cancelled.agent.cancelTask(cancelled.clock.now)).toBe(true)
    view = cancelled.agent.getView()
    expect(view.state).toBe('ENDED')
    expect(view.avoidedCellIds).toEqual([])
    expect(view.keepPeers).toBe(false)
    expect(cancelled.agent.cancelTask(cancelled.clock.now)).toBe(false)
    expect(cancelled.agent.beginNewTask(cancelled.clock.now)).toBe(true)
    expect(cancelled.agent.getView().state).toBe('IDLE')
    expect(cancelled.agent.beginNewTask(cancelled.clock.now)).toBe(false)
    cancelled.applyVariant('R1')
    view = cancelled.agent.getView()
    expect(view.state).toBe('ACTIVE')
    expect(view.plan).toMatchObject({ kind: 'STRICT', cellIds: ['6-13', '6-14', '6-15'] })
    expect(view.avoidedCellIds).toEqual([])
    expect(view.keepPeers).toBe(false)
  })

  it('新快照换版时清理避开集合；同版快照重绑临时键时保留', () => {
    const h = makeHarness()
    h.applyVariant('R1')
    h.agent.avoidSeat(AVOID_ID, { keepPeers: true }, h.clock.now)
    h.clock.now += 1000
    h.applyVariant('R1', TEMPLATE_V2)
    const view = h.agent.getView()
    expect(view.layoutVersion).toBe(2)
    expect(view.avoidedCellIds).toEqual([])
    expect(view.keepPeers).toBe(false)
  })
})
