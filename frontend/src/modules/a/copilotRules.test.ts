import { describe, expect, it } from 'vitest'
import {
  COPILOT_DEMO_PRESETS,
  formatActionType,
  formatFsmState,
  MAX_IMAGE_BYTES,
  riskTagType,
  validateCopilotImage,
} from './copilotRules'

describe('copilotRules', () => {
  it('formats FSM states and action types cleanly', () => {
    expect(formatFsmState('AWAITING_HUMAN_CONFIRM')).toBe('待人工确认')
    expect(formatFsmState('DEGRADED_FALLBACK')).toBe('超时/故障降级')
    expect(formatFsmState('REJECTED')).toBe('安全拦截')
    expect(formatActionType('PATCH_NOTICE_ROW')).toContain('IF-A-10d')
    expect(formatActionType('CREATE_NOTICE_DRAFT')).toContain('IF-A-07a')
  })

  it('maps risk levels and exposes 4 demo presets', () => {
    expect(riskTagType('HIGH')).toBe('danger')
    expect(riskTagType('MEDIUM')).toBe('warning')
    expect(riskTagType('LOW')).toBe('success')
    expect(COPILOT_DEMO_PRESETS).toHaveLength(4)
  })

  it('validates multimodal image mime types and max size', () => {
    expect(validateCopilotImage({ type: 'image/png', size: 1024 })).toBeNull()
    expect(validateCopilotImage({ type: 'image/gif', size: 1024 })).toContain('PNG')
    expect(validateCopilotImage({ type: 'image/jpeg', size: MAX_IMAGE_BYTES + 1 })).toContain('5MB')
  })
})
