import { describe, expect, it } from 'vitest'
import {
  hasReportPromptScope,
  isContextExpired,
  isReportRangeInvalid,
  problemTypeLabel,
  toUtcIsoSeconds,
  ticketNextStep,
  ticketStatusLabel,
  validateFeedbackForm,
  validateReportScope,
} from './rules'

describe('E feedback rules', () => {
  it('validates required context, type and description', () => {
    expect(validateFeedbackForm({ ctx: '', type: 'DAMAGED', description: 'abc' })).toBe('请先获取座位反馈上下文')
    expect(validateFeedbackForm({ ctx: 'v1.x.y', type: 'DAMAGED', description: '   ' })).toBe('请填写问题描述')
    expect(validateFeedbackForm({ ctx: 'v1.x.y', type: 'DAMAGED', description: '损坏' })).toBeNull()
  })

  it('detects expired feedback context', () => {
    expect(isContextExpired('2026-12-22T00:00:00Z', Date.parse('2026-12-22T00:00:01Z'))).toBe(true)
    expect(isContextExpired('2026-12-22T00:00:10Z', Date.parse('2026-12-22T00:00:01Z'))).toBe(false)
    expect(isContextExpired(null)).toBe(false)
  })

  it('maps problem types and ticket statuses to Chinese labels', () => {
    expect(problemTypeLabel('DAMAGED')).toBe('座位损坏')
    expect(problemTypeLabel('STATE_MISMATCH')).toBe('显示状态与现场不符')
    expect(ticketStatusLabel('PENDING')).toBe('待受理')
    expect(ticketStatusLabel('PROCESSING')).toBe('处理中')
    expect(ticketStatusLabel('REPAIRED')).toBe('已修复')
    expect(ticketStatusLabel('CLOSED')).toBe('已关闭')
  })

  it('selects next ticket workflow step', () => {
    expect(ticketNextStep('PENDING', false)).toBe('accept')
    expect(ticketNextStep('PROCESSING', false)).toBe('verify')
    expect(ticketNextStep('PROCESSING', true)).toBe('repair')
    expect(ticketNextStep('REPAIRED', true)).toBe('close')
    expect(ticketNextStep('CLOSED', true)).toBe('readonly')
  })
})

describe('E report scope rules', () => {
  const date = (iso: string) => new Date(iso)

  it('converts selected picker dates to UTC ISO seconds and clears empty values', () => {
    expect(toUtcIsoSeconds(date('2026-12-27T08:09:10.987Z'))).toBe('2026-12-27T08:09:10Z')
    expect(toUtcIsoSeconds(date('2026-12-27T23:59:59Z'))).toBe('2026-12-27T23:59:59Z')
    expect(toUtcIsoSeconds(null)).toBe('')
  })

  it('validates reversed, ordered, partial and cleared date ranges', () => {
    const earlier = date('2026-12-27T00:00:00Z')
    const later = date('2026-12-28T00:00:00Z')
    expect(isReportRangeInvalid(later, earlier)).toBe(true)
    expect(isReportRangeInvalid(earlier, later)).toBe(false)
    expect(isReportRangeInvalid(earlier, null)).toBe(false)
    expect(
      validateReportScope({ from: later, to: earlier, roomId: '', prompt: '' }),
    ).toBe('起始时间不能晚于结束时间')
    expect(
      validateReportScope({ from: earlier, to: later, roomId: '', prompt: '' }),
    ).toBeNull()
    expect(
      validateReportScope({ from: earlier, to: null, roomId: '', prompt: '' }),
    ).toBeNull()
    expect(
      validateReportScope({ from: null, to: null, roomId: '', prompt: '' }),
    ).toBe('请至少填写时间范围、教室或自然语言描述之一')
  })

  it('accepts natural-language prompts with date or room and rejects prompts without either', () => {
    expect(hasReportPromptScope('2026-12-27 教室 B2-B204')).toBe(true)
    expect(hasReportPromptScope('教室：B2-B204 最近一周')).toBe(true)
    expect(hasReportPromptScope('roomId= B2-B204 的运营情况')).toBe(true)
    expect(hasReportPromptScope('最近一周的运营情况')).toBe(false)
    expect(
      validateReportScope({
        from: null,
        to: null,
        roomId: '',
        prompt: '最近一周的运营情况',
      }),
    ).toBe('自然语言范围需包含日期（如 2026-12-27）或教室（如 教室 B2-B204）')
    expect(
      validateReportScope({
        from: null,
        to: null,
        roomId: '',
        prompt: '2026-12-27 教室 B2-B204',
      }),
    ).toBeNull()
    expect(
      validateReportScope({
        from: null,
        to: null,
        roomId: '',
        prompt: '教室 B2-B204 最近一周',
      }),
    ).toBeNull()
  })
})
