import { describe, expect, it } from 'vitest'
import { buildPreferencePreview, normalizeModelSuggestion, type PreferenceObjectiveLike } from './modelPreference'

const OBJECTIVE: PreferenceObjectiveLike = {
  groupSize: 1,
  seatedCount: 0,
  region: 'ANY',
  regionLevel: 'soft',
  neighborBothEmpty: false,
  neighborLevel: 'soft',
  goalPriority: 'connect',
  allowSplit: true,
}

describe('可选模型建议：客户端复核、差异预览与容量约束（LM-03/04/06）', () => {
  it('四人已坐三人口语建议生成待核对摘要与差异，确认前不修改当前任务', () => {
    const preview = buildPreferencePreview({
      groupSize: 4,
      seatedCount: 3,
      patch: { region: 'RIGHT', regionLevel: 'soft', neighborBothEmpty: true, neighborLevel: 'soft' },
      clarification: null,
    }, OBJECTIVE, 110)
    expect(preview).toMatchObject({
      structurallyValid: true, valid: true, actionable: true, canApply: true,
      groupSize: 4, seatedCount: 3, needCount: 1, error: null,
    })
    expect(preview.summary).toBe('4人同行，已坐3人，仍需1席，右侧（尽量），旁边没人（尽量）')
    expect(preview.changes).toEqual(expect.arrayContaining([
      '同行人数 1→4 人', '已坐好 0→3 人', '区域 不限区域→右侧（尽量）', '邻座 邻座不限→旁边没人（尽量）',
    ]))
    expect(OBJECTIVE).toMatchObject({ groupSize: 1, seatedCount: 0, region: 'ANY', neighborBothEmpty: false })
  })

  it('人数超出当前教室容量、已坐人数大于总人数、同值建议均不可应用并说明原因', () => {
    const overCapacity = buildPreferencePreview({ groupSize: 12, patch: {}, clarification: null }, OBJECTIVE, 10)
    expect(overCapacity).toMatchObject({ structurallyValid: true, valid: false, canApply: false })
    expect(overCapacity.error).toContain('最多容纳 10 人')
    const overSeated = buildPreferencePreview({ seatedCount: 3, patch: { region: 'RIGHT' }, clarification: null }, OBJECTIVE, 110)
    expect(overSeated).toMatchObject({ structurallyValid: true, valid: false, canApply: false })
    expect(overSeated.error).toContain('不能大于总人数')
    const same = buildPreferencePreview({ patch: { region: 'ANY' }, clarification: null }, OBJECTIVE, 110)
    expect(same).toMatchObject({ valid: true, canApply: false })
    expect(same.error).toContain('无需重复应用')
    const clarifyOnly = buildPreferencePreview({ patch: {}, clarification: '你更想坐右侧还是旁边没人？' }, OBJECTIVE, 110)
    expect(clarifyOnly).toMatchObject({ valid: true, actionable: false, canApply: false })
    expect(clarifyOnly.clarification).toBe('你更想坐右侧还是旁边没人？')
  })

  it('恶意额外字段、记忆许可、非法枚举与结构不符一律拒绝', () => {
    for (const raw of [
      null,
      [],
      'text',
      { patch: { region: 'RIGHT' }, clarification: null, seatIds: ['4-14'] },
      { patch: { remember: true }, clarification: null },
      { patch: { region: 'TOP' }, clarification: null },
      { patch: { regionLevel: 'must' }, clarification: null },
      { groupSize: 0, patch: {}, clarification: null },
      { groupSize: 1.5, patch: {}, clarification: null },
      { groupSize: 2, seatedCount: 5, patch: {}, clarification: null },
      { patch: {}, clarification: 123 },
      { patch: {}, clarification: '' },
      {},
    ]) {
      expect(normalizeModelSuggestion(raw)).toBeNull()
      expect(buildPreferencePreview(raw, OBJECTIVE, 110).structurallyValid).toBe(false)
    }
    expect(normalizeModelSuggestion({ patch: { region: 'BACK_LEFT', neighborBothEmpty: false }, clarification: null })).toEqual({
      patch: { region: 'BACK_LEFT', neighborBothEmpty: false }, clarification: null,
    })
  })
})
