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
