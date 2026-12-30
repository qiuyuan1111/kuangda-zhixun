import { describe, expect, it } from 'vitest'
import { buildPreferencePreview, normalizeModelSuggestion } from './modelPreference'

const objective = {
  groupSize: 4, seatedCount: 0, region: 'ANY' as const, regionLevel: 'soft' as const,
  neighborBothEmpty: false, neighborLevel: 'soft' as const, goalPriority: 'connect' as const, allowSplit: true,
  powerMode: 'off' as const, powerCount: 0, powerSide: 'ANY' as const, powerAssignment: 'SPECIFIED' as const,
}

describe('V4.1 可选模型建议：插座/充电字段同校验', () => {
  it('接受合法 power 并逐项展示变化；超过待安排人数或非法字段拒绝', () => {
    const raw = { power: { mode: 'hard', side: 'LEFT', count: 2, assignment: 'SPECIFIED' }, patch: {}, clarification: null }
    expect(normalizeModelSuggestion(raw)).toMatchObject({ power: { mode: 'hard', side: 'LEFT', count: 2, assignment: 'SPECIFIED' } })
    expect(normalizeModelSuggestion({ power: { mode: 'soft', extra: '放宽硬条件' }, patch: {} })).toBeNull()
    expect(normalizeModelSuggestion({ power: { side: 'TOP' }, patch: {} })).toBeNull()
    expect(normalizeModelSuggestion({ power: { mode: 'off', count: 1 }, patch: {} })).toBeNull()
    const preview = buildPreferencePreview(raw, objective, 110)
    expect(preview.canApply).toBe(true)
    expect(preview.changes.join(' ')).toContain('充电')
    expect(preview.summary).toContain('充电2人')
    const bad = buildPreferencePreview({ power: { mode: 'soft', count: 5 }, patch: {}, clarification: null }, objective, 110)
    expect(bad.valid).toBe(false)
    expect(bad.canApply).toBe(false)
    expect(bad.error).toContain('不能超过待安排的 4 人')
  })
})
