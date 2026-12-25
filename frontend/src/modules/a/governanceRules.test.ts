import { describe, expect, it } from 'vitest'
import {
  dayTypeLabel,
  validateCalendarForm,
  validateOpeningRuleForm,
  validateResolveHandoverForm,
} from './governanceRules'

describe('governanceRules', () => {
  it('映射校历日类型中文文案', () => {
    expect(dayTypeLabel('TEACHING_DAY')).toBe('教学日')
    expect(dayTypeLabel('MAKEUP_DAY')).toBe('调休补课')
    expect(dayTypeLabel('UNKNOWN')).toBe('UNKNOWN')
  })

  it('校验 IF-A-11b 开放规则表单', () => {
    const valid = validateOpeningRuleForm({
      baseVersion: 'RULE-2026-V1.0',
      reviewTimeoutMinutes: 60,
      prefetchHourLocal: 7,
      slotMappingText: '{"doubleSlots":{}}',
      validityPolicyText: '{"expireAtSlotEnd":true}',
      disablePolicyText: '{"priorityOrder":["DISABLED"]}',
      changeReason: '调整超时阈值',
    })
    expect(valid.error).toBeNull()
    expect(valid.validityPolicy).toEqual({ expireAtSlotEnd: true })

    expect(
      validateOpeningRuleForm({
        baseVersion: 'RULE-2026-V1.0',
        reviewTimeoutMinutes: 3,
        prefetchHourLocal: 7,
        slotMappingText: '{}',
        validityPolicyText: '{}',
        disablePolicyText: '{}',
        changeReason: 'x',
      }).error,
    ).toContain('5~1440')

    expect(
      validateOpeningRuleForm({
        baseVersion: 'RULE-2026-V1.0',
        reviewTimeoutMinutes: 60,
        prefetchHourLocal: 7,
        slotMappingText: '[]',
        validityPolicyText: '{}',
        disablePolicyText: '{}',
        changeReason: 'x',
      }).error,
    ).toContain('JSON 对象')
  })

  it('校验校历与移交工单处置表单', () => {
    expect(
      validateCalendarForm({
        calendarDate: '2026-12-25',
        termCode: '2026-2027-1',
        academicWeek: 16,
        weekday: 5,
        dayType: 'TEACHING_DAY',
      }),
    ).toBeNull()
    expect(
      validateCalendarForm({
        calendarDate: '2026-12-25',
        termCode: '2026-2027-1',
        academicWeek: 54,
        weekday: 5,
        dayType: 'TEACHING_DAY',
      }),
    ).toContain('1~53')

    expect(
      validateResolveHandoverForm({
        ticketNo: 'TK-1',
        version: 1,
        status: 'CORRECTED',
        correctedNoticeVersion: '',
        conclusion: '已修正',
      }),
    ).toContain('更正后的公告版本号')
    expect(
      validateResolveHandoverForm({
        ticketNo: 'TK-1',
        version: 1,
        status: 'CLOSED_NO_CHANGE',
        correctedNoticeVersion: '',
        conclusion: '无需变更',
      }),
    ).toBeNull()
  })
})
