import { apiGet, apiPost, ApiError } from '@/api/client'
import type { DemoRole } from '@/stores/session'

export type ProblemType = 'DAMAGED' | 'FACILITY' | 'STATE_MISMATCH'
export type TicketStatus = 'PENDING' | 'PROCESSING' | 'MANUAL_REVIEW' | 'REPAIRED' | 'CLOSED'

export interface FeedbackSubmitResult {
  ticketNo: string
  status: string
  createdAt: string
}

export interface MyFeedbackItem {
  ticketNo: string
  status: string
  type: string
  description: string
  createdAt: string
  updatedAt: string
}

export interface PageResult<T> {
  items: T[]
  page: number
  pageSize: number
  total: number
}

export interface AdminTicketSummary {
  ticketNo: string
  status: TicketStatus | string
  type: string
  description: string
  roomId: string
  posId: string
  layoutVersion: number
  version: number
  createdAt: string
  observedAt: string | null
  source: string
}

export interface TicketAuditItem {
  action: string
  operatorId: string
  occurredAt: string
  conclusion: string | null
}

export interface TicketEvidenceItem {
  evidenceId: string
  description: string
}

export interface TicketDetail {
  ticket: AdminTicketSummary
  audit: TicketAuditItem[]
  evidence: TicketEvidenceItem[]
}

export interface TicketTransitionResult {
  ticketNo: string
  status: string
  version: number
}

export interface VerifyTransitionResult extends TicketTransitionResult {
  conditionId: string | null
}

interface SeatDetail {
  layoutVersion: number
  seats: Array<{ seatKey: string; displayState: string }>
}

interface FeedbackContextData {
  ctx: string
  expiresAt: string
}

export interface DemoFeedbackContext {
  ctx: string
  expiresAt: string
  roomId: string
  seatDisplayState: string
}

export function todayInCampus(): string {
  return new Intl.DateTimeFormat('en-CA', {
    timeZone: 'Asia/Shanghai',
    year: 'numeric',
    month: '2-digit',
    day: '2-digit',
  }).format(new Date())
}

export async function fetchDemoFeedbackContext(
  roomId: string,
  date: string,
  slot: string,
): Promise<DemoFeedbackContext> {
  const detail = await apiGet<SeatDetail>(
    `/api/v1/seatmap/rooms/${encodeURIComponent(roomId)}?date=${encodeURIComponent(date)}&slot=${encodeURIComponent(slot)}`,
    { role: 'STUDENT' },
  )
  const pageId = detail.headers.get('x-page-id')
  if (!pageId) {
    throw new ApiError('D 服务未返回页面标识 X-Page-Id', 50301, detail.envelope.traceId, 503)
  }
  const seats = detail.data.seats ?? []
  const target = seats.find((seat) => seat.displayState === 'FREE') ?? seats[0]
  if (!target) {
    throw new ApiError('当前教室没有可用座位，无法生成反馈上下文', 40401, detail.envelope.traceId, 404)
  }
  const issued = await apiPost<FeedbackContextData>(
    `/api/v1/seatmap/rooms/${encodeURIComponent(roomId)}/feedback-contexts`,
    { seatKey: target.seatKey, layoutVersion: detail.data.layoutVersion },
    { role: 'STUDENT', headers: { 'X-Page-Id': pageId } },
  )
  return {
    ctx: issued.data.ctx,
    expiresAt: issued.data.expiresAt,
    roomId,
    seatDisplayState: target.displayState,
  }
}

export function submitFeedback(input: {
  ctx: string
  type: ProblemType
  description: string
}) {
  return apiPost<FeedbackSubmitResult>('/api/v1/governance/feedbacks', input, { role: 'STUDENT' })
}

export function listMyFeedbacks(params: {
  page: number
  pageSize: number
  status?: string
}) {
  const query = new URLSearchParams({
    page: String(params.page),
    pageSize: String(params.pageSize),
  })
  if (params.status) query.set('status', params.status)
  return apiGet<PageResult<MyFeedbackItem>>(
    `/api/v1/governance/feedbacks/mine?${query.toString()}`,
    { role: 'STUDENT' },
  )
}

export function listTickets(params: {
  page: number
  pageSize: number
  status?: string
  type?: string
  roomId?: string
}) {
  const query = new URLSearchParams({
    page: String(params.page),
    pageSize: String(params.pageSize),
  })
  if (params.status) query.set('status', params.status)
  if (params.type) query.set('type', params.type)
  if (params.roomId) query.set('roomId', params.roomId)
  return apiGet<PageResult<AdminTicketSummary>>(
    `/api/v1/governance/tickets?${query.toString()}`,
    { role: 'GOVERNANCE_ADMIN' },
  )
}

export function getTicket(ticketNo: string) {
  return apiGet<TicketDetail>(
    `/api/v1/governance/tickets/${encodeURIComponent(ticketNo)}`,
    { role: 'GOVERNANCE_ADMIN' },
  )
}

export function acceptTicket(ticketNo: string, version: number) {
  return apiPost<TicketTransitionResult>(
    `/api/v1/governance/tickets/${encodeURIComponent(ticketNo)}/accept`,
    { version },
    { role: 'GOVERNANCE_ADMIN', idempotencyKey: `accept-${ticketNo}-${version}` },
  )
}

export function verifyTicket(
  ticketNo: string,
  body: { version: number; affectsUse: boolean; conclusion: string; evidence: string },
) {
  return apiPost<VerifyTransitionResult>(
    `/api/v1/governance/tickets/${encodeURIComponent(ticketNo)}/verify`,
    body,
    { role: 'GOVERNANCE_ADMIN', idempotencyKey: `verify-${ticketNo}-${body.version}` },
  )
}

export function repairTicket(
  ticketNo: string,
  body: { version: number; conditionId: string; evidence: string; conclusion: string },
) {
  return apiPost<TicketTransitionResult>(
    `/api/v1/governance/tickets/${encodeURIComponent(ticketNo)}/repair`,
    body,
    { role: 'GOVERNANCE_ADMIN', idempotencyKey: `repair-${ticketNo}-${body.version}` },
  )
}

export function closeTicket(
  ticketNo: string,
  body: { version: number; conclusion: string; closeReason: string },
) {
  return apiPost<TicketTransitionResult>(
    `/api/v1/governance/tickets/${encodeURIComponent(ticketNo)}/close`,
    body,
    { role: 'GOVERNANCE_ADMIN', idempotencyKey: `close-${ticketNo}-${body.version}` },
  )
}

export const PROBLEM_TYPE_OPTIONS: Array<{ value: ProblemType; label: string }> = [
  { value: 'DAMAGED', label: '座位损坏' },
  { value: 'FACILITY', label: '公共设施问题' },
  { value: 'STATE_MISMATCH', label: '显示状态与现场不符' },
]

export const ROLE_LABELS: Record<DemoRole, string> = {
  STUDENT: '学生',
  RESOURCE_ADMIN: '资源管理员',
  MONITOR_ADMIN: '监测管理员',
  GOVERNANCE_ADMIN: '治理管理员',
}
