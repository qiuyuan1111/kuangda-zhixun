export const DAY_TYPE_OPTIONS: Array<{ value: string; label: string }> = [
  { value: 'TEACHING_DAY', label: '教学日' },
  { value: 'WEEKEND', label: '周末' },
  { value: 'HOLIDAY', label: '节假日' },
  { value: 'EXAM_DAY', label: '考试周' },
  { value: 'MAKEUP_DAY', label: '调休补课' },
]

export const HANDOVER_RESOLVE_STATUS_OPTIONS: Array<{
  value: 'CORRECTED' | 'CLOSED_NO_CHANGE'
  label: string
}> = [
  { value: 'CORRECTED', label: '已更正公告（CORRECTED）' },
  { value: 'CLOSED_NO_CHANGE', label: '核实无需变更（CLOSED_NO_CHANGE）' },
]

const VALID_DAY_TYPES = new Set(DAY_TYPE_OPTIONS.map((item) => item.value))

/** 将校历日类型枚举转换为中文展示文本。 */
export function dayTypeLabel(dayType: string): string {
  return DAY_TYPE_OPTIONS.find((item) => item.value === dayType)?.label ?? dayType
}

/** 安全解析必须是纯 JSON 对象的配置文本。 */
export function parseJsonObjectText(
  raw: string,
  fieldLabel: string,
): { value: Record<string, unknown> | null; error: string | null } {
  try {
    const parsed: unknown = JSON.parse(raw)
    if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed)) {
      return { value: null, error: `${fieldLabel} 必须是 JSON 对象` }
    }
    return { value: parsed as Record<string, unknown>, error: null }
  } catch (cause) {
    return {
      value: null,
      error: `${fieldLabel} JSON 格式非法：${cause instanceof Error ? cause.message : '解析失败'}`,
    }
  }
}

/** 校验 IF-A-11b 开放规则发布表单，通过返回 parsed 对象与 null 错误。 */
export function validateOpeningRuleForm(input: {
  baseVersion: string
  reviewTimeoutMinutes: number
  prefetchHourLocal: number
  slotMappingText: string
  validityPolicyText: string
  disablePolicyText: string
  changeReason: string
}): {
  error: string | null
  slotMapping?: Record<string, unknown>
  validityPolicy?: Record<string, unknown>
  disablePolicy?: Record<string, unknown>
} {
  if (!input.baseVersion.trim()) return { error: '基线规则版本号必填' }
  if (
    !Number.isInteger(input.reviewTimeoutMinutes) ||
    input.reviewTimeoutMinutes < 5 ||
    input.reviewTimeoutMinutes > 1440
  ) {
    return { error: '待审超时阈值必须在 5~1440 分钟之间' }
  }
  if (
    !Number.isInteger(input.prefetchHourLocal) ||
    input.prefetchHourLocal < 0 ||
    input.prefetchHourLocal > 23
  ) {
    return { error: '预取小时必须在 0~23 之间' }
  }
  const slotRes = parseJsonObjectText(input.slotMappingText, 'slotMapping')
  if (slotRes.error || !slotRes.value) return { error: slotRes.error ?? 'slotMapping 非法' }
  const valRes = parseJsonObjectText(input.validityPolicyText, 'validityPolicy')
  if (valRes.error || !valRes.value) return { error: valRes.error ?? 'validityPolicy 非法' }
  const disRes = parseJsonObjectText(input.disablePolicyText, 'disablePolicy')
  if (disRes.error || !disRes.value) return { error: disRes.error ?? 'disablePolicy 非法' }
  const reason = input.changeReason.trim()
  if (!reason) return { error: '请填写规则变更原因' }
  if (reason.length > 512) return { error: '变更原因不能超过 512 字符' }
  return {
    error: null,
    slotMapping: slotRes.value,
    validityPolicy: valRes.value,
    disablePolicy: disRes.value,
  }
}

/** 校验 A-API-21 校历单日维护表单。 */
export function validateCalendarForm(input: {
  calendarDate: string
  termCode: string
  academicWeek: number
  weekday: number
  dayType: string
  remark?: string
}): string | null {
  if (!/^\d{4}-\d{2}-\d{2}$/.test(input.calendarDate)) return '请选择有效的校历日期'
  if (!input.termCode.trim() || input.termCode.trim().length > 32) {
    return '学期编码必填且不超过 32 字符'
  }
  if (!Number.isInteger(input.academicWeek) || input.academicWeek < 1 || input.academicWeek > 53) {
    return '教学周必须为 1~53 的整数'
  }
  if (!Number.isInteger(input.weekday) || input.weekday < 1 || input.weekday > 7) {
    return '星期必须为 1~7 的整数'
  }
  if (!VALID_DAY_TYPES.has(input.dayType)) return '请选择合法的日类型'
  if (input.remark && input.remark.trim().length > 128) return '备注不能超过 128 字符'
  return null
}

/** 校验 A-API-24 移交工单处置表单。 */
export function validateResolveHandoverForm(input: {
  ticketNo: string
  version: number
  status: 'CORRECTED' | 'CLOSED_NO_CHANGE'
  correctedNoticeVersion: string
  conclusion: string
}): string | null {
  if (!input.ticketNo.trim()) return '请输入移交工单编号 ticketNo'
  if (!Number.isInteger(input.version) || input.version < 1) {
    return '工单乐观锁 version 必须为大于等于 1 的整数'
  }
  if (input.status === 'CORRECTED' && !input.correctedNoticeVersion.trim()) {
    return '状态为已更正（CORRECTED）时必须填写更正后的公告版本号'
  }
  if (input.correctedNoticeVersion.trim().length > 36) {
    return '更正公告版本号不能超过 36 字符'
  }
  if (!input.conclusion.trim()) return '请填写核查处置结论'
  if (input.conclusion.trim().length > 1024) return '处置结论不能超过 1024 字符'
  return null
}
