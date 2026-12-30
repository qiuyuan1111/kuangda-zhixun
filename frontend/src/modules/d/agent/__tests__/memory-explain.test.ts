import { describe, expect, it, vi } from 'vitest'
import {
  DEFAULT_MEMORY,
  MEMORY_STORAGE_KEY,
  clearMemory,
  cloneMemory,
  defaultMemory,
  learningNotes,
  loadMemory,
  memoryHasLearning,
  sanitizeMemory,
  saveMemory,
  strategyBias,
  withFeedback,
  type MemoryStorage,
} from '../memory'
import {
  explainAccepted,
  explainEnded,
  explainInitial,
  explainRelaxed,
  explainStrict,
  explainSuspended,
  explainUnsupported,
  explainWait,
} from '../explain'
import {
  decidePlan,
  type DecisionCounts,
  type PlanDecision,
  type RankedPlanCandidate,
} from '../solver'
import { computeZoneModel } from '../layouts'
import { TEMPLATE_V1 } from '../templates'
import { eligibleSetForStage, repairVariantEligible, STAGE_DEFINITIONS } from '../experiments'
import type { PlanView } from '../types'

function fakeStorage(
  initial: Record<string, string> = {},
): MemoryStorage & { data: Record<string, string> } {
  const data = { ...initial }
  return {
    data,
    getItem: key => (key in data ? data[key]! : null),
    setItem: (key, value) => {
      data[key] = value
    },
    removeItem: key => {
      delete data[key]
    },
  }
}

describe('偏好记忆与反馈学习', () => {
  it('默认偏好为前区中列、允许两种替代坐法与开启本机记忆', () => {
    expect(defaultMemory()).toEqual({
      version: 1,
      preferredZone: 'FRONT_CENTER',
      allowGap: true,
      allowSplit: true,
      remember: true,
      feedback: {
        GAP: { accepted: 0, rejected: 0 },
        SPLIT: { accepted: 0, rejected: 0 },
      },
      updatedAt: null,
    })
    expect(DEFAULT_MEMORY.preferredZone).toBe('FRONT_CENTER')
    const copy = cloneMemory(DEFAULT_MEMORY)
    copy.feedback.GAP.accepted = 9
    copy.preferredZone = 'ANY'
    expect(DEFAULT_MEMORY.feedback.GAP.accepted).toBe(0)
    expect(DEFAULT_MEMORY.preferredZone).toBe('FRONT_CENTER')
  })

  it('合法记忆可持久化并读回；关闭记忆即从本机移除', () => {
    const storage = fakeStorage()
    const learned = withFeedback(
      { ...defaultMemory(), preferredZone: 'BACK_RIGHT', allowGap: false },
      'SPLIT',
      'accepted',
      '2026-12-28T02:00:00.000Z',
    )
    expect(saveMemory(storage, learned)).toBe(true)
    expect(storage.data[MEMORY_STORAGE_KEY]).toContain('BACK_RIGHT')
    expect(storage.data[MEMORY_STORAGE_KEY]).not.toContain('"remember"')
    expect(loadMemory(storage)).toEqual({ ...learned, remember: true })
    expect(saveMemory(storage, { ...learned, remember: false })).toBe(false)
    expect(storage.data[MEMORY_STORAGE_KEY]).toBeUndefined()
    expect(loadMemory(storage)).toEqual(defaultMemory())
    expect(saveMemory(null, learned)).toBe(false)
  })

  it('损坏、未知字段、版本不符或非法值回退默认记忆', () => {
    expect(sanitizeMemory(null)).toBeNull()
    expect(sanitizeMemory({ ...defaultMemory(), version: 2 })).toBeNull()
    expect(sanitizeMemory({ ...defaultMemory(), preferredZone: 'ROOF' })).toBeNull()
    expect(sanitizeMemory({ ...defaultMemory(), allowGap: 'yes' })).toBeNull()
    const storage = fakeStorage({ [MEMORY_STORAGE_KEY]: '{bad json' })
    expect(loadMemory(storage)).toEqual(defaultMemory())
    storage.setItem(
      MEMORY_STORAGE_KEY,
      JSON.stringify({ version: 1, preferredZone: 'ANY', allowGap: true, allowSplit: false }),
    )
    expect(loadMemory(storage)).toMatchObject({
      preferredZone: 'ANY',
      allowSplit: false,
      feedback: { GAP: { accepted: 0, rejected: 0 } },
    })
    storage.setItem(
      MEMORY_STORAGE_KEY,
      JSON.stringify({
        version: 1,
        preferredZone: 'ANY',
        allowGap: true,
        allowSplit: true,
        feedback: { GAP: { accepted: 500, rejected: -3 }, SPLIT: 'broken' },
        updatedAt: 'not-a-time',
      }),
    )
    const sanitized = loadMemory(storage)
    expect(sanitized.feedback.GAP).toEqual({ accepted: 0, rejected: 0 })
    expect(sanitized.feedback.SPLIT).toEqual({ accepted: 0, rejected: 0 })
    expect(sanitized.updatedAt).toBeNull()
    expect(loadMemory(null)).toEqual(defaultMemory())
  })

  it('本地存储抛错时不阻断当前会话', () => {
    const throwing: MemoryStorage = {
      getItem: () => {
        throw new Error('blocked')
      },
      setItem: () => {
        throw new Error('blocked')
      },
      removeItem: () => {
        throw new Error('blocked')
      },
    }
    expect(loadMemory(throwing)).toEqual(defaultMemory())
    expect(saveMemory(throwing, defaultMemory())).toBe(false)
    expect(() => clearMemory(throwing)).not.toThrow()
    const spy = vi.fn()
    clearMemory({ getItem: () => null, setItem: vi.fn(), removeItem: spy })
    expect(spy).toHaveBeenCalledWith(MEMORY_STORAGE_KEY)
  })

  it('反馈计数不可变增长、封顶 99，并生成可展示的学习摘要', () => {
    const base = defaultMemory()
    const accepted = withFeedback(base, 'GAP', 'accepted', '2026-12-28T02:00:00.000Z')
    expect(base.feedback.GAP.accepted).toBe(0)
    expect(accepted.feedback.GAP.accepted).toBe(1)
    expect(accepted.updatedAt).toBe('2026-12-28T02:00:00.000Z')
    const rejected = withFeedback(accepted, 'SPLIT', 'rejected', '2026-12-28T02:01:00.000Z')
    expect(rejected.feedback).toEqual({
      GAP: { accepted: 1, rejected: 0 },
      SPLIT: { accepted: 0, rejected: 1 },
    })
    expect(learningNotes(rejected)).toEqual([
      {
        kind: 'GAP',
        label: '同排隔一席',
        accepted: 1,
        rejected: 0,
        text: '同排隔一席：已采用 1 次',
      },
      {
        kind: 'SPLIT',
        label: '前后排 2+1',
        accepted: 0,
        rejected: 1,
        text: '前后排 2+1：未接受 1 次',
      },
    ])
    expect(learningNotes(base)).toEqual([])
    expect(memoryHasLearning(base)).toBe(false)
    expect(memoryHasLearning(rejected)).toBe(true)
    let capped = defaultMemory()
    for (let index = 0; index < 120; index += 1)
      capped = withFeedback(capped, 'GAP', 'rejected', '2026-12-28T02:00:00.000Z')
    expect(capped.feedback.GAP.rejected).toBe(99)
    expect(learningNotes(capped)[0]?.text).toBe('同排隔一席：未接受 99 次')
  })

  it('策略偏置按反馈线性调整：被拒越多越靠后、被采用越多越靠前', () => {
    const feedback = defaultMemory().feedback
    expect(strategyBias('STRICT', feedback)).toBe(0)
    expect(strategyBias('GAP', feedback)).toBe(1)
    expect(strategyBias('SPLIT', feedback)).toBe(2)
    const once = withFeedback(defaultMemory(), 'GAP', 'rejected', '2026-12-28T02:00:00Z')
    expect(strategyBias('GAP', once.feedback)).toBe(2.5)
    const twice = withFeedback(once, 'GAP', 'rejected', '2026-12-28T02:00:00Z')
    const thrice = withFeedback(twice, 'GAP', 'rejected', '2026-12-28T02:00:00Z')
    expect(strategyBias('GAP', thrice.feedback)).toBe(4)
    const acceptedTwice = withFeedback(
      withFeedback(defaultMemory(), 'SPLIT', 'accepted', '2026-12-28T02:00:00Z'),
      'SPLIT',
      'accepted',
      '2026-12-28T02:00:00Z',
    )
    expect(strategyBias('SPLIT', acceptedTwice.feedback)).toBe(0.5)
  })
})

describe('解释生成契约', () => {
  const s2 = eligibleSetForStage(TEMPLATE_V1, STAGE_DEFINITIONS.find(item => item.key === 'S2')!)
  const waitDecision = decidePlan({
    template: TEMPLATE_V1,
    eligible: s2.eligible,
    zones: computeZoneModel(TEMPLATE_V1),
    preferenceZone: 'FRONT_CENTER',
    allowGap: false,
    allowSplit: false,
    rejectedKinds: new Set(),
    rejectedSignatures: new Set(),
    anchorCellIds: null,
    feedback: defaultMemory().feedback,
    pendingCount: 0,
  })

  it('初始、无法映射与关闭替代坐法的解释不泄露内部编号', () => {
    const initial = explainInitial()
    expect(initial.title).toBe('等待有效座位数据')
    const unsupported = explainUnsupported('当前布局版本（v99）尚未校准连座关系，无法确认相邻座位')
    expect(unsupported.title).toBe('当前布局无法确认连座')
    expect(unsupported.summary).toContain('普通座位图仍可查看')
    expect(unsupported.reasons.join('')).toContain('不会按屏幕像素距离')
    const wait = explainWait({
      decision: waitDecision,
      preferenceZone: 'FRONT_CENTER',
      rejectedKinds: new Set(),
      memory: defaultMemory(),
    })
    expect(wait.title).toBe('按你的设置只等同排三连座')
    expect(wait.summary).toContain('不会主动提出放宽')
    expect(wait.compareNote).toContain('前后排 1 组')
    expect(wait.reasons.join(' ')).not.toMatch(/\d+-\d+|posId|seatKey/)
  })

  it('采用确认解释明确“不预留座位”', () => {
    const plan: PlanView = {
      signature: 'SPLIT:6-13|6-14|7-14',
      kind: 'SPLIT',
      cellIds: ['6-13', '6-14', '7-14'],
      seatKeys: ['a', 'b', 'c'],
      status: 'accepted',
      origin: 'relaxed',
      revision: 3,
      layoutVersion: 1,
      overlap: 2,
      retainedCellIds: ['6-13', '6-14'],
      addedCellIds: ['7-14'],
      removedAnchorCellIds: ['6-15'],
      distance: 14.5,
      zoneId: 'MIDDLE_RIGHT',
      zoneText: '中区·右列',
      spansZones: true,
      bias: 1,
      createdAt: 1,
      acceptedAt: 2,
    }
    const explanation = explainAccepted(plan, false)
    expect(explanation.title).toBe('已采用替代方案')
    expect(explanation.summary).toContain('不会预留座位')
    expect(explanation.summary).not.toContain('6-13')
    expect(explanation.reasons.join(' ')).toContain('长期偏好记忆')
  })

  it('三连解释覆盖保留部分旧位、未设置偏好与延续性理由', () => {
    const zones = computeZoneModel(TEMPLATE_V1)
    const base = decidePlan({
      template: TEMPLATE_V1,
      eligible: eligibleSetForStage(TEMPLATE_V1, STAGE_DEFINITIONS.find(item => item.key === 'S0')!)
        .eligible,
      zones,
      preferenceZone: 'FRONT_CENTER',
      allowGap: true,
      allowSplit: true,
      rejectedKinds: new Set(),
      rejectedSignatures: new Set(),
      anchorCellIds: null,
      feedback: defaultMemory().feedback,
      pendingCount: 0,
    }).chosen!
    const partial: RankedPlanCandidate = {
      ...base,
      overlap: 2,
      retainedCellIds: ['2-7', '2-8'],
      addedCellIds: ['6-13'],
      removedAnchorCellIds: ['9-16'],
    }
    const explained = explainStrict({
      chosen: partial,
      strictRanked: [partial],
      preferenceZone: 'ANY',
      anchorCellIds: ['2-7', '2-8', '9-16'],
    })
    expect(explained.title).toBe('已换到新的三连座')
    expect(explained.summary).toContain('原方案中 2 个座位仍可用并已保留')
    expect(explained.reasons.join(' ')).toContain('延续性：保留原方案 2 个位置')
    expect(explained.reasons.join(' ')).toContain('未设置区域偏好')
    expect(explained.compareNote).toContain('当前只有 1 组可行三连座')
  })

  it('协商解释覆盖 2+1 保留 0/1 席、隔位保留 0 席、偏好匹配/不限与历史反馈偏置', () => {
    const zones = computeZoneModel(TEMPLATE_V1)
    const build = (stageKey: 'S2' | 'S3_GAP', anchor: string[] | null) =>
      decidePlan({
        template: TEMPLATE_V1,
        eligible: eligibleSetForStage(
          TEMPLATE_V1,
          STAGE_DEFINITIONS.find(item => item.key === stageKey)!,
        ).eligible,
        zones,
        preferenceZone: 'FRONT_CENTER',
        allowGap: true,
        allowSplit: true,
        rejectedKinds: new Set(),
        rejectedSignatures: new Set(),
        anchorCellIds: anchor,
        feedback: defaultMemory().feedback,
        pendingCount: 0,
      }).chosen!
    const split = build('S2', ['6-13', '6-14', '6-15'])
    const splitOne: RankedPlanCandidate = {
      ...split,
      overlap: 1,
      retainedCellIds: ['6-14'],
      distance: 8.5,
    }
    const one = explainRelaxed({
      chosen: splitOne,
      relaxedRanked: [splitOne],
      preferenceZone: 'ANY',
      anchorCellIds: ['6-14', '2-7', '2-8'],
      memory: defaultMemory(),
    })
    expect(one.summary).toContain('可以保留刚才的 1 个位置，另外两位坐到相邻的前后排吗？')
    expect(one.reasons.join(' ')).toContain('未设置区域偏好')
    expect(one.reasons.join(' ')).toContain('保留原方案 1 个位置')

    const splitZero: RankedPlanCandidate = {
      ...split,
      overlap: 0,
      retainedCellIds: [],
      distance: 21.5,
    }
    const zero = explainRelaxed({
      chosen: splitZero,
      relaxedRanked: [splitZero],
      preferenceZone: 'MIDDLE_RIGHT',
      anchorCellIds: null,
      memory: defaultMemory(),
    })
    expect(zero.summary).toContain('可以改坐相邻前后排的 2+1 组合吗？')
    expect(zero.reasons.join(' ')).toContain('没有重叠位置')
    expect(zero.reasons.join(' ')).toContain('偏好匹配')

    const gap = build('S3_GAP', ['6-13', '6-14', '6-15'])
    const gapZero: RankedPlanCandidate = { ...gap, overlap: 0, retainedCellIds: [], distance: 28.5 }
    const gapExplained = explainRelaxed({
      chosen: gapZero,
      relaxedRanked: [gapZero],
      preferenceZone: 'FRONT_CENTER',
      anchorCellIds: null,
      memory: defaultMemory(),
    })
    expect(gapExplained.summary).toContain('可以接受同排隔一席的组合吗？')
    expect(gapExplained.reasons.join(' ')).toContain('距你偏好的前区·中列共 28.5 格')

    const bothFeedback = withFeedback(
      withFeedback(defaultMemory(), 'SPLIT', 'accepted', '2026-12-28T02:00:00Z'),
      'SPLIT',
      'rejected',
      '2026-12-28T02:01:00Z',
    )
    const withNote = explainRelaxed({
      chosen: split,
      relaxedRanked: [split],
      preferenceZone: 'MIDDLE_RIGHT',
      anchorCellIds: ['6-13', '6-14', '6-15'],
      memory: bothFeedback,
    })
    expect(withNote.memoryNote).toContain('采用 1 次、未接受 1 次')

    const gapTie: RankedPlanCandidate = {
      ...gap,
      overlap: split.overlap,
      distance: split.distance,
      bias: 1,
    }
    const memoryPenalized = withFeedback(
      defaultMemory(),
      'SPLIT',
      'rejected',
      '2026-12-28T02:00:00Z',
    )
    const tied = explainRelaxed({
      chosen: { ...split, bias: 2.2 },
      relaxedRanked: [{ ...split, bias: 2.2 }, gapTie],
      preferenceZone: 'FRONT_CENTER',
      anchorCellIds: ['6-13', '6-14', '6-15'],
      memory: memoryPenalized,
    })
    expect(tied.memoryNote).toContain('结合你的历史反馈')
    expect(tied.memoryNote).toContain('反馈偏置 2.2')
  })

  it('保留同伴诉求在严格推荐与无重叠替代方案解释中给出对应理由', () => {
    const zones = computeZoneModel(TEMPLATE_V1)
    const strictDecision = decidePlan({
      template: TEMPLATE_V1,
      eligible: repairVariantEligible(TEMPLATE_V1, 'R1'),
      zones,
      preferenceZone: 'FRONT_CENTER',
      allowGap: true,
      allowSplit: true,
      rejectedKinds: new Set(),
      rejectedSignatures: new Set(),
      anchorCellIds: null,
      feedback: defaultMemory().feedback,
      pendingCount: 0,
    })
    const strictChosen = strictDecision.chosen!
    const strictExplained = explainStrict({
      chosen: strictChosen,
      strictRanked: strictDecision.strictRanked,
      preferenceZone: 'FRONT_CENTER',
      anchorCellIds: null,
      keepPeers: true,
    })
    expect(strictExplained.reasons.join(' ')).toContain(
      '保留同伴：已按“尽量保留同伴位置”的诉求，优先比较旧座位保留数',
    )

    const split = decidePlan({
      template: TEMPLATE_V1,
      eligible: eligibleSetForStage(TEMPLATE_V1, STAGE_DEFINITIONS.find(item => item.key === 'S2')!)
        .eligible,
      zones,
      preferenceZone: 'FRONT_CENTER',
      allowGap: true,
      allowSplit: true,
      rejectedKinds: new Set(),
      rejectedSignatures: new Set(),
      anchorCellIds: ['6-13', '6-14', '6-15'],
      feedback: defaultMemory().feedback,
      pendingCount: 0,
    }).chosen!
    const zero = explainRelaxed({
      chosen: { ...split, overlap: 0, retainedCellIds: [], distance: 21.5 },
      relaxedRanked: [split],
      preferenceZone: 'FRONT_CENTER',
      anchorCellIds: null,
      memory: defaultMemory(),
      keepPeers: true,
    })
    expect(zero.reasons.join(' ')).toContain(
      '保留同伴：你希望尽量不动同伴，但当前可行替代与原方案没有重叠位置',
    )
  })

  it('等待解释覆盖全部原因分支、待确认座位追加说明与无可用空座', () => {
    const zones = computeZoneModel(TEMPLATE_V1)
    const s2 = eligibleSetForStage(TEMPLATE_V1, STAGE_DEFINITIONS.find(item => item.key === 'S2')!)
    const noRelax = decidePlan({
      template: TEMPLATE_V1,
      eligible: s2.eligible,
      zones,
      preferenceZone: 'FRONT_CENTER',
      allowGap: false,
      allowSplit: false,
      rejectedKinds: new Set(),
      rejectedSignatures: new Set(),
      anchorCellIds: null,
      feedback: defaultMemory().feedback,
      pendingCount: 2,
    })
    const counts = noRelax.counts
    const memoryNone = { ...defaultMemory(), allowGap: false, allowSplit: false }
    const none = explainWait({
      decision: noRelax,
      preferenceZone: 'ANY',
      rejectedKinds: new Set(),
      memory: memoryNone,
    })
    expect(none.summary).toContain('你未允许任何替代坐法')
    expect(none.reasons.join(' ')).toContain('另有 2 个座位暂未确认')
    expect(none.compareNote).toContain('前后排 1 组')

    const partial = explainWait({
      decision: noRelax,
      preferenceZone: 'FRONT_CENTER',
      rejectedKinds: new Set(),
      memory: { ...defaultMemory(), allowGap: true, allowSplit: false },
    })
    expect(partial.summary).toContain('你暂未允许「前后排 2+1」')
    expect(partial.reasons.join(' ')).toContain('已开启：同排隔一席')

    const rejectedAll: PlanDecision = {
      ...noRelax,
      outcome: 'WAIT',
      waitReason: 'ALL_REJECTED',
      counts: { ...counts, pending: 2, relaxedBlocked: 2 },
    }
    const rejectedMemory = withFeedback(defaultMemory(), 'GAP', 'rejected', '2026-12-28T02:00:00Z')
    const rejected = explainWait({
      decision: rejectedAll,
      preferenceZone: 'FRONT_CENTER',
      rejectedKinds: new Set(['GAP', 'SPLIT']),
      memory: rejectedMemory,
      lastRejectedKind: 'GAP',
    })
    expect(rejected.title).toBe('已记住：只等同排三连座')
    expect(rejected.reasons.join(' ')).toContain('本次任务已排除坐法：同排隔一席、前后排 2+1')
    expect(rejected.memoryNote).toContain('未接受 1 次')
    expect(rejected.reasons.join(' ')).toContain('另有 2 个座位暂未确认')

    const rejectedOne = explainWait({
      decision: { ...rejectedAll, counts: { ...counts, pending: 0, relaxedBlocked: 2 } },
      preferenceZone: 'FRONT_CENTER',
      rejectedKinds: new Set(['GAP']),
      memory: defaultMemory(),
      lastRejectedKind: 'STRICT',
    })
    expect(rejectedOne.title).toBe('已记住你的拒绝，继续等待')
    expect(rejectedOne.reasons[0]).toBe('本次任务已排除坐法：同排隔一席，以及刚才被拒绝的具体组合')
    expect(rejectedOne.memoryNote).toBeUndefined()

    const pendingDecision: PlanDecision = {
      ...noRelax,
      outcome: 'WAIT',
      chosen: null,
      relaxedRanked: [],
      waitReason: 'PENDING_CONFIRMATION',
      counts: { ...counts, eligible: 1, pending: 3, gap: 0, split: 0 },
    }
    const pending = explainWait({
      decision: pendingDecision,
      preferenceZone: 'FRONT_CENTER',
      rejectedKinds: new Set(),
      memory: defaultMemory(),
    })
    expect(pending.title).toBe('暂时无法确认合适组合')
    expect(pending.reasons.join(' ')).toContain('当前明确可用 1 席')

    const noEligible: DecisionCounts = {
      ...counts,
      eligible: 0,
      pending: 0,
      strict: 0,
      gap: 0,
      split: 0,
    }
    const empty = explainWait({
      decision: {
        ...noRelax,
        outcome: 'WAIT',
        chosen: null,
        waitReason: 'NO_ELIGIBLE',
        counts: noEligible,
      },
      preferenceZone: 'ANY',
      rejectedKinds: new Set(),
      memory: defaultMemory(),
    })
    expect(empty.title).toBe('当前没有可用空座')
    expect(empty.summary).toContain('一旦出现可用空位就重新规划')

    const noCombination = explainWait({
      decision: {
        ...noRelax,
        outcome: 'WAIT',
        chosen: null,
        waitReason: 'NO_COMBINATION',
        counts: { ...noEligible, eligible: 2 },
      },
      preferenceZone: 'ANY',
      rejectedKinds: new Set(),
      memory: defaultMemory(),
    })
    expect(noCombination.title).toBe('暂时没有合适的组合')
    expect(noCombination.reasons.join(' ')).toContain('未设置区域偏好')
  })

  it('挂起与终止解释覆盖布局重绑、取消与闭室缺省消息', () => {
    expect(explainSuspended('LAYOUT_RELOAD').title).toBe('正在按新布局重新绑定')
    expect(explainSuspended('STALE').title).toBe('数据超龄，已撤回建议')
    expect(explainSuspended('STREAM_LOST').title).toBe('连接中断，已撤回建议')
    expect(explainEnded('CANCELLED').title).toBe('已结束本次同行规划')
    const closed = explainEnded('ROOM_CLOSED', '   ')
    expect(closed.summary).toContain('教室已关闭或不再满足开放资格')
    expect(explainEnded('ROOM_CLOSED', '临时闭室').summary).toContain('临时闭室')
  })
})
