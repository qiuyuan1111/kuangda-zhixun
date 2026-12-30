import { describe, expect, it } from 'vitest'
import {
  bruteForceCandidates,
  bruteForceCounts,
  candidateSignatureSet,
  decidePlan,
  generateCandidates,
  solverCounts,
  type DecisionInput,
} from '../solver'
import { computeZoneModel, eligibleSetOf, normalizeTemplate, pendingSeatCountOf } from '../layouts'
import { defaultMemory, strategyBias, withFeedback } from '../memory'
import {
  computeOfflineExperiment,
  compareTemplateGeometry,
  defaultOfflineExperiments,
  eligibleSetForStage,
  STAGE_DEFINITIONS,
} from '../experiments'
import { bindSnapshot } from '../layouts'
import { PLANNER_TEMPLATES, TEMPLATE_REPLAY_FIXTURE, TEMPLATE_V1 } from '../templates'
import type { PlanKind, PreferenceMemory } from '../types'
import { stageSnapshot } from './helpers'

function eligibleForStage(stage: 'S0' | 'S1' | 'S2' | 'S3_GAP' | 'S3_NONE'): Set<string> {
  const definition = STAGE_DEFINITIONS.find(item => item.key === stage)!
  return eligibleSetForStage(TEMPLATE_V1, definition).eligible
}

function baseInput(eligible: Set<string>, patch: Partial<DecisionInput> = {}): DecisionInput {
  return {
    template: TEMPLATE_V1,
    eligible,
    zones: computeZoneModel(TEMPLATE_V1),
    preferenceZone: 'FRONT_CENTER',
    allowGap: true,
    allowSplit: true,
    rejectedKinds: new Set<PlanKind>(),
    rejectedSignatures: new Set<string>(),
    anchorCellIds: null,
    feedback: defaultMemory().feedback,
    pendingCount: 0,
    ...patch,
  }
}

describe('空间约束求解（S0/S1/S2/S3）', () => {
  it('S0：6 个可用空座，存在 2 组三连座，默认偏好选出前区一组，隔位与前后排为 0', () => {
    const eligible = eligibleForStage('S0')
    const decision = decidePlan(baseInput(eligible))
    expect(decision.outcome).toBe('STRICT')
    expect(decision.counts).toMatchObject({ eligible: 6, pending: 0, strict: 2, gap: 0, split: 0 })
    expect(decision.chosen?.kind).toBe('STRICT')
    expect(decision.chosen?.cellIds).toEqual(['2-7', '2-8', '2-9'])
    expect(decision.chosen?.zoneId).toBe('FRONT_CENTER')
    expect(decision.chosen?.distance).toBe(2.5)
    expect(decision.strictRanked.map(item => item.cellIds)).toEqual([
      ['2-7', '2-8', '2-9'],
      ['6-13', '6-14', '6-15'],
    ])
    expect(decision.strictRanked[1]?.distance).toBe(28.5)
  })

  it('S0 偏好后区右列时选出右后方三连座，偏好不限时按固定行列顺序选中前区', () => {
    const eligible = eligibleForStage('S0')
    const back = decidePlan(baseInput(eligible, { preferenceZone: 'BACK_RIGHT' }))
    expect(back.chosen?.cellIds).toEqual(['6-13', '6-14', '6-15'])
    expect(back.chosen?.distance).toBe(8.5)
    const any = decidePlan(baseInput(eligible, { preferenceZone: 'ANY' }))
    expect(any.chosen?.cellIds).toEqual(['2-7', '2-8', '2-9'])
    expect(any.chosen?.distance).toBe(0)
  })

  it('S1：原方案失效后仅剩 1 组三连座，落在右后方中区', () => {
    const eligible = eligibleForStage('S1')
    const decision = decidePlan(baseInput(eligible, { anchorCellIds: ['2-7', '2-8', '2-9'] }))
    expect(decision.outcome).toBe('STRICT')
    expect(decision.counts).toMatchObject({ strict: 1, gap: 0, split: 0, eligible: 6 })
    expect(decision.chosen?.cellIds).toEqual(['6-13', '6-14', '6-15'])
    expect(decision.chosen?.overlap).toBe(0)
    expect(decision.chosen?.zoneId).toBe('MIDDLE_RIGHT')
    expect(decision.strictRanked).toHaveLength(1)
  })

  it('S2：FREE 统计 7、可用 6、三连为 0；唯一可行替代为前后排 2+1，保留原方案 2 席', () => {
    const definition = STAGE_DEFINITIONS.find(item => item.key === 'S2')!
    const eligible = eligibleSetForStage(TEMPLATE_V1, definition).eligible
    const built = stageSnapshot(TEMPLATE_V1, 'S2')
    const board = bindSnapshot(PLANNER_TEMPLATES, 'B2-B204', 1, built.input.seats)
    expect(eligibleSetOf(board).size).toBe(6)
    expect([...built.input.seats].filter(seat => seat.displayState === 'FREE')).toHaveLength(7)
    expect(eligible.size).toBe(6)
    expect(board.byId.get('6-15')!.restricted).toBe(true)

    const decision = decidePlan(baseInput(eligible, { anchorCellIds: ['6-13', '6-14', '6-15'] }))
    expect(decision.outcome).toBe('RELAX')
    expect(decision.counts).toMatchObject({ strict: 0, gap: 0, split: 1, eligible: 6, pending: 0 })
    expect(decision.chosen?.kind).toBe('SPLIT')
    expect(decision.chosen?.cellIds).toEqual(['6-13', '6-14', '7-14'])
    expect(decision.chosen?.overlap).toBe(2)
    expect(decision.chosen?.retainedCellIds).toEqual(['6-13', '6-14'])
    expect(decision.chosen?.addedCellIds).toEqual(['7-14'])
    expect(decision.chosen?.removedAnchorCellIds).toEqual(['6-15'])
    expect(decision.chosen?.skippedCellId).toBe('7-13')
  })

  it('S3-1：暂停推荐位不可用但仍是真实座位，同排 4 连真实座位中可隔一席', () => {
    const eligible = eligibleForStage('S3_GAP')
    const decision = decidePlan(baseInput(eligible, { anchorCellIds: ['6-13', '6-14', '6-15'] }))
    expect(decision.outcome).toBe('RELAX')
    expect(decision.counts).toMatchObject({ strict: 0, gap: 1, split: 0, eligible: 6 })
    expect(decision.chosen?.kind).toBe('GAP')
    expect(decision.chosen?.cellIds).toEqual(['6-13', '6-14', '6-16'])
    expect(decision.chosen?.skippedCellId).toBe('6-15')
    expect(decision.chosen?.overlap).toBe(2)
  })

  it('S3-2：三种形状均无解，等待而不是照搬 S2 追问', () => {
    const eligible = eligibleForStage('S3_NONE')
    const decision = decidePlan(baseInput(eligible, { anchorCellIds: ['6-13', '6-14', '6-15'] }))
    expect(decision.outcome).toBe('WAIT')
    expect(decision.waitReason).toBe('NO_COMBINATION')
    expect(decision.counts).toMatchObject({ strict: 0, gap: 0, split: 0, eligible: 6, pending: 0 })
    expect(decision.chosen).toBeNull()
  })

  it('跨过道、空列、缺失座位不连边；暂停推荐与限制待核不计入可用', () => {
    const eligible = new Set(['2-3', '2-4', '2-6'])
    const decision = decidePlan(baseInput(eligible))
    expect(decision.counts).toMatchObject({ strict: 0, gap: 0, split: 0 })
    expect(decision.waitReason).toBe('NO_COMBINATION')

    const s2Built = stageSnapshot(TEMPLATE_V1, 'S2', { patch: { '6-15': { restricted: null } } })
    const board = bindSnapshot(PLANNER_TEMPLATES, 'B2-B204', 1, s2Built.input.seats)
    expect(eligibleSetOf(board).has('6-15')).toBe(false)
    const eligibleWithPending = eligibleSetOf(board)
    expect(pendingSeatCountOf(board)).toBe(1)
    const decisionWithPending = decidePlan(
      baseInput(eligibleWithPending, { pendingCount: pendingSeatCountOf(board) }),
    )
    expect(decisionWithPending.outcome).toBe('RELAX')
    expect(decisionWithPending.chosen?.cellIds).not.toContain('6-15')
    expect(decisionWithPending.counts.pending).toBe(1)
  })

  it('未知座位存在且没有已确认可行组合时给出待确认原因', () => {
    const eligible = new Set(['2-7', '2-8'])
    const pending = decidePlan(baseInput(eligible, { pendingCount: 4 }))
    expect(pending.outcome).toBe('WAIT')
    expect(pending.waitReason).toBe('PENDING_CONFIRMATION')
    const none = decidePlan(baseInput(new Set()))
    expect(none.waitReason).toBe('NO_ELIGIBLE')
  })
})

describe('候选比较、拒绝与历史反馈', () => {
  it('保留旧席位优先于偏好距离，偏好距离优先于固定行列顺序', () => {
    const s0 = eligibleForStage('S0')
    const anchored = decidePlan(baseInput(s0, { anchorCellIds: ['6-13', '6-14', '6-15'] }))
    expect(anchored.chosen?.cellIds).toEqual(['6-13', '6-14', '6-15'])
    expect(anchored.chosen?.overlap).toBe(3)

    const front = decidePlan(baseInput(s0, { anchorCellIds: ['2-7', '2-8', '2-9'] }))
    expect(front.chosen?.cellIds).toEqual(['2-7', '2-8', '2-9'])

    const s1 = eligibleForStage('S1')
    const fixed = decidePlan(baseInput(s1, { preferenceZone: 'ANY' }))
    expect(fixed.chosen?.cellIds).toEqual(['6-13', '6-14', '6-15'])
  })

  it('拒绝记录按坐法或具体组合过滤，关闭替代坐法时明确给出原因', () => {
    const s2 = eligibleForStage('S2')
    const anchor = ['6-13', '6-14', '6-15']
    const splitSignature = 'SPLIT:6-13|6-14|7-14'
    const rejectedKind = decidePlan(
      baseInput(s2, { anchorCellIds: anchor, rejectedKinds: new Set<PlanKind>(['SPLIT']) }),
    )
    expect(rejectedKind.outcome).toBe('WAIT')
    expect(rejectedKind.waitReason).toBe('ALL_REJECTED')
    expect(rejectedKind.counts.relaxedBlocked).toBe(1)

    const rejectedExact = decidePlan(
      baseInput(s2, { anchorCellIds: anchor, rejectedSignatures: new Set([splitSignature]) }),
    )
    expect(rejectedExact.outcome).toBe('WAIT')
    expect(rejectedExact.waitReason).toBe('ALL_REJECTED')

    const disabled = decidePlan(baseInput(s2, { anchorCellIds: anchor, allowSplit: false }))
    expect(disabled.outcome).toBe('WAIT')
    expect(disabled.waitReason).toBe('RELAXATION_DISABLED')

    const gapOnly = decidePlan(
      baseInput(s2, { anchorCellIds: anchor, allowSplit: false, allowGap: true }),
    )
    expect(gapOnly.waitReason).toBe('RELAXATION_DISABLED')
  })

  it('两种替代坐法在保留旧位与偏好距离并列时，历史反馈偏置决定先后', () => {
    const tiny = normalizeTemplate({
      roomId: 'T-1',
      layoutVersion: 1,
      source: 'TEST',
      gridRows: 2,
      gridCols: 4,
      cells: [
        { row: 1, col: 1, x: 0.1, y: 0.2 },
        { row: 1, col: 2, x: 0.3, y: 0.2 },
        { row: 1, col: 3, x: 0.5, y: 0.2 },
        { row: 1, col: 4, x: 0.7, y: 0.2 },
        { row: 2, col: 1, x: 0.1, y: 0.6 },
        { row: 2, col: 2, x: 0.3, y: 0.6 },
        { row: 2, col: 3, x: 0.5, y: 0.6 },
        { row: 2, col: 4, x: 0.7, y: 0.6 },
      ],
    })
    const eligible = new Set(['1-1', '2-1', '2-2', '2-4'])
    const input = (memory: PreferenceMemory): DecisionInput => ({
      template: tiny,
      eligible,
      zones: computeZoneModel(tiny),
      preferenceZone: 'ANY',
      allowGap: true,
      allowSplit: true,
      rejectedKinds: new Set<PlanKind>(),
      rejectedSignatures: new Set<string>(),
      anchorCellIds: ['2-1', '2-2'],
      feedback: memory.feedback,
      pendingCount: 0,
    })
    const initial = decidePlan(input(defaultMemory()))
    expect(initial.outcome).toBe('RELAX')
    expect(initial.relaxedRanked.map(item => item.kind)).toEqual(['GAP', 'SPLIT'])
    expect(initial.chosen?.kind).toBe('GAP')
    expect(initial.chosen?.overlap).toBe(2)
    expect(initial.chosen?.cellIds).toEqual(['2-1', '2-2', '2-4'])
    expect(initial.relaxedRanked[1]?.cellIds).toEqual(['1-1', '2-1', '2-2'])

    const gapPenalized = withFeedback(
      withFeedback(defaultMemory(), 'GAP', 'rejected', '2026-12-28T02:00:00Z'),
      'GAP',
      'rejected',
      '2026-12-28T02:01:00Z',
    )
    const afterReject = decidePlan(input(gapPenalized))
    expect(afterReject.chosen?.kind).toBe('SPLIT')
    expect(afterReject.relaxedRanked.map(item => item.kind)).toEqual(['SPLIT', 'GAP'])

    const splitAccepted = withFeedback(defaultMemory(), 'SPLIT', 'accepted', '2026-12-28T02:00:00Z')
    const gapOnceRejected = withFeedback(defaultMemory(), 'GAP', 'rejected', '2026-12-28T02:00:00Z')
    expect(decidePlan(input(gapOnceRejected)).chosen?.kind).toBe('SPLIT')
    expect(decidePlan(input(splitAccepted)).chosen?.kind).toBe('GAP')
    expect(strategyBias('GAP', defaultMemory().feedback)).toBe(1)
    expect(strategyBias('SPLIT', defaultMemory().feedback)).toBe(2)
  })

  it('前后排 L 形允许第四个角不是真实座位；扫描与穷举一致', () => {
    const missingCorner = normalizeTemplate({
      roomId: 'L-1',
      layoutVersion: 1,
      source: 'TEST',
      gridRows: 2,
      gridCols: 2,
      cells: [
        { row: 1, col: 1, x: 0.1, y: 0.2 },
        { row: 1, col: 2, x: 0.3, y: 0.2 },
        { row: 2, col: 1, x: 0.1, y: 0.6 },
      ],
    })
    const eligible = new Set(['1-1', '1-2', '2-1'])
    const scanned = generateCandidates(missingCorner, eligible, 'SPLIT')
    const brute = bruteForceCandidates(missingCorner, eligible).SPLIT
    expect(scanned).toHaveLength(1)
    expect(scanned[0]?.cellIds).toEqual(['1-1', '1-2', '2-1'])
    expect(scanned[0]?.skippedCellId).toBe('2-2')
    expect(candidateSignatureSet(scanned)).toEqual(candidateSignatureSet(brute))
  })

  it('同排隔一席只跳过 4 连真实座位的中间两席，端点不可跳过', () => {
    const four = normalizeTemplate({
      roomId: 'G-1',
      layoutVersion: 1,
      source: 'TEST',
      gridRows: 1,
      gridCols: 4,
      cells: [1, 2, 3, 4].map(col => ({ row: 1, col, x: col * 0.2, y: 0.5 })),
    })
    expect(generateCandidates(four, new Set(['1-1', '1-2', '1-4']), 'GAP')).toHaveLength(1)
    expect(
      generateCandidates(four, new Set(['1-1', '1-2', '1-3', '1-4']), 'GAP')
        .map(item => item.cellIds)
        .sort(),
    ).toEqual([
      ['1-1', '1-2', '1-4'],
      ['1-1', '1-3', '1-4'],
    ])
    expect(generateCandidates(four, new Set(['1-1', '1-2', '1-3', '1-4']), 'STRICT')).toHaveLength(
      2,
    )
    expect(generateCandidates(four, new Set(['1-2', '1-3', '1-4']), 'GAP')).toEqual([])
    expect(generateCandidates(four, new Set(['1-1', '1-3', '1-4']), 'GAP')[0]?.skippedCellId).toBe(
      '1-2',
    )
    expect(bruteForceCounts(four, new Set(['1-1', '1-2', '1-3', '1-4']))).toEqual(
      solverCounts(four, new Set(['1-1', '1-2', '1-3', '1-4'])),
    )
  })
})

describe('104 个模拟变化与全组合穷举对照', () => {
  it('两份 110 座布局的离线复算都得到 trio 2 / gap 2 / L 8 / none 92，且每个 6 选 3 组合逐一吻合', () => {
    const experiments = defaultOfflineExperiments()
    for (const result of [experiments.primary, experiments.replay]) {
      expect(result.capacity).toBe(110)
      expect(result.releases).toHaveLength(104)
      expect(result.releaseTotals).toEqual({ STRICT: 2, GAP: 2, SPLIT: 8, NONE: 92 })
      expect(result.matchesExpectedTotals).toBe(true)
      expect(result.allBruteMatch).toBe(true)
      expect(result.allSingleCategory).toBe(true)
      expect(result.stages.S0.counts).toEqual({ strict: 2, gap: 0, split: 0 })
      expect(result.stages.S1.counts).toEqual({ strict: 1, gap: 0, split: 0 })
      expect(result.stages.S2.counts).toEqual({ strict: 0, gap: 0, split: 1 })
      expect(result.stages.S2.freeSeats).toBe(7)
      expect(result.stages.S2.eligibleSeats).toBe(6)
      expect(result.stages.S3_GAP.counts).toEqual({ strict: 0, gap: 1, split: 0 })
      expect(result.stages.S3_NONE.counts).toEqual({ strict: 0, gap: 0, split: 0 })
      expect(result.stages.S3_GAP.setsMatchBrute).toBe(true)
    }
    const replay = computeOfflineExperiment(TEMPLATE_REPLAY_FIXTURE)
    expect(replay.releaseTotals).toEqual({ STRICT: 2, GAP: 2, SPLIT: 8, NONE: 92 })
  })

  it('两份布局同为 110 座但仅 102 个位置重合，不可互换', () => {
    const overlap = compareTemplateGeometry(TEMPLATE_V1, TEMPLATE_REPLAY_FIXTURE)
    expect(overlap).toEqual({
      capacityA: 110,
      capacityB: 110,
      sameRowColCells: 102,
      sameCoordinates: 102,
      interchangeable: false,
    })
    const same = compareTemplateGeometry(TEMPLATE_V1, TEMPLATE_V1)
    expect(same.interchangeable).toBe(true)
  })

  it('固定 S1 与暂停推荐位时，释放 (7,14) 只产生 L 形，释放 (6,16) 只产生隔位，释放 (7,1) 无解', () => {
    const s1 = eligibleForStage('S1')
    const baseline = new Set([...s1].filter(id => id !== '6-15'))
    expect(baseline.size).toBe(5)
    const without = (id: string) => new Set([...baseline].filter(item => item !== id))
    expect(solverCounts(TEMPLATE_V1, new Set([...baseline, '7-14']))).toEqual({
      strict: 0,
      gap: 0,
      split: 1,
    })
    expect(solverCounts(TEMPLATE_V1, new Set([...baseline, '6-16']))).toEqual({
      strict: 0,
      gap: 1,
      split: 0,
    })
    expect(solverCounts(TEMPLATE_V1, new Set([...baseline, '7-1']))).toEqual({
      strict: 0,
      gap: 0,
      split: 0,
    })
    expect(solverCounts(TEMPLATE_V1, new Set([...baseline, '6-15']))).toEqual({
      strict: 1,
      gap: 0,
      split: 0,
    })
    expect(without('6-13').size).toBe(4)
  })

  it('随机小样本上扫描求解与 6 选 3 全组合枚举逐一一致', () => {
    let seed = 20261228
    const random = () => {
      seed = (Math.imul(seed, 1664525) + 1013904223) >>> 0
      return seed / 0x1_0000_0000
    }
    for (let trial = 0; trial < 120; trial += 1) {
      const size = Math.floor(random() * 11)
      const pool = [...TEMPLATE_V1.cells]
      const eligible = new Set<string>()
      while (eligible.size < size && pool.length > 0) {
        const index = Math.floor(random() * pool.length)
        eligible.add(pool.splice(index, 1)[0]!.id)
      }
      const scan = {
        STRICT: generateCandidates(TEMPLATE_V1, eligible, 'STRICT'),
        GAP: generateCandidates(TEMPLATE_V1, eligible, 'GAP'),
        SPLIT: generateCandidates(TEMPLATE_V1, eligible, 'SPLIT'),
      }
      const brute = bruteForceCandidates(TEMPLATE_V1, eligible)
      for (const kind of ['STRICT', 'GAP', 'SPLIT'] as const) {
        expect([...candidateSignatureSet(scan[kind])].sort()).toEqual(
          [...candidateSignatureSet(brute[kind])].sort(),
        )
      }
    }
  })
})
