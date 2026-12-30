import type { ProblemType, TicketStatus } from './api'

const PROBLEM_LABELS: Record<string, string> = {
  DAMAGED: '座位损坏',
  FACILITY: '公共设施问题',
  STATE_MISMATCH: '显示状态与现场不符',
}

const STATUS_LABELS: Record<string, string> = {
  PENDING: '待受理',
  PROCESSING: '处理中',
  MANUAL_REVIEW: '人工复核',
  REPAIRED: '已修复',
  CLOSED: '已关闭',
}

export function problemTypeLabel(type: ProblemType | string): string {
  return PROBLEM_LABELS[type] ?? type
}

export function ticketStatusLabel(status: TicketStatus | string): string {
  return STATUS_LABELS[status] ?? status
}

export function validateFeedbackForm(input: {
  ctx: string
  type: string
  description: string
}): string | null {
  if (!input.ctx.trim()) return '请先获取座位反馈上下文'
  if (!input.type) return '请选择问题类型'
  if (!input.description.trim()) return '请填写问题描述'
  if (new TextEncoder().encode(input.description).length > 65535) return '问题描述过长，请精简'
  return null
}

export function isContextExpired(expiresAt: string | null | undefined, now = Date.now()): boolean {
  if (!expiresAt) return false
  const time = Date.parse(expiresAt)
  return Number.isFinite(time) && time <= now
}

export function ticketNextStep(
  status: string,
  verified: boolean,
): 'accept' | 'verify' | 'repair' | 'close' | 'readonly' {
  if (status === 'PENDING') return 'accept'
  if (status === 'REPAIRED') return 'close'
  if (status === 'CLOSED') return 'readonly'
  if (status === 'PROCESSING' || status === 'MANUAL_REVIEW') {
    return verified ? 'repair' : 'verify'
  }
  return 'readonly'
}

const REPORT_PROMPT_DATE_PATTERN = /\d{4}-\d{2}-\d{2}/
const REPORT_PROMPT_ROOM_PATTERN = /(?:roomId=\s*|教室\s*[:：]?\s*)([A-Za-z0-9_-]+)/

export function toUtcIsoSeconds(value: Date | null): string {
  if (!value || Number.isNaN(value.getTime())) return ''
  return `${value.toISOString().slice(0, 19)}Z`
}

export function isReportRangeInvalid(from: Date | null, to: Date | null): boolean {
  return Boolean(from && to && from.getTime() > to.getTime())
}

export function hasReportPromptScope(prompt: string): boolean {
  return REPORT_PROMPT_DATE_PATTERN.test(prompt) || REPORT_PROMPT_ROOM_PATTERN.test(prompt)
}

export function validateReportScope(input: {
  from: Date | null
  to: Date | null
  roomId: string
  prompt: string
}): string | null {
  const roomId = input.roomId.trim()
  const prompt = input.prompt.trim()
  if (!input.from && !input.to && !roomId && !prompt) {
    return '请至少填写时间范围、教室或自然语言描述之一'
  }
  if (isReportRangeInvalid(input.from, input.to)) {
    return '起始时间不能晚于结束时间'
  }
  if (prompt && !input.from && !input.to && !roomId && !hasReportPromptScope(prompt)) {
    return '自然语言范围需包含日期（如 2026-12-27）或教室（如 教室 B2-B204）'
  }
  return null
}
