import { describe, expect, it } from 'vitest'
import {
  isContextExpired,
  validateFeedbackForm,
  problemTypeLabel,
  ticketStatusLabel,
  ticketNextStep,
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
