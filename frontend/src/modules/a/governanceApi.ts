import { apiGet, apiRequest, createIdempotencyKey } from '@/api/client'

export interface OpeningRuleData {
  ruleVersion: string
  versionSeq: number
  baseVersion: string | null
  isCurrent: boolean
  reviewTimeoutMinutes: number
  prefetchHourLocal: number
  slotMapping: Record<string, unknown>
  validityPolicy: Record<string, unknown>
  disablePolicy: Record<string, unknown>
  changeReason: string
  effectiveAt: string
}

export interface PutOpeningRuleRequest {
  baseVersion: string
  reviewTimeoutMinutes: number
  prefetchHourLocal: number
  slotMapping: Record<string, unknown>
  validityPolicy: Record<string, unknown>
  disablePolicy: Record<string, unknown>
  changeReason: string
}

export interface CalendarItem {
  calendarDate: string
  termCode: string
  academicWeek: number
  weekday: number
  dayType: string
  collectionEnabled: boolean
}

export interface CalendarListResult {
  items: CalendarItem[]
}

export interface UpsertCalendarRequest {
  termCode: string
  academicWeek: number
  weekday: number
  dayType: string
  collectionEnabled: boolean
  remark?: string
}

export interface UpsertCalendarResult {
  calendarDate: string
  termCode: string
  academicWeek: number
  weekday: number
  collectionEnabled: boolean
}

export interface AuditLogItem {
  auditId: string
  eventCategory: string
  actionType: string
  targetType: string
  targetId: string
  resultCode: string
  operatorId: string
  operatorRole: string
  traceId: string
  beforeSnapshot: Record<string, unknown> | null
  afterSnapshot: Record<string, unknown> | null
  createdAt: string
}

export interface AuditLogListResult {
  items: AuditLogItem[]
  page: number
  pageSize: number
  total: number
}

export interface ReceiveNoticeHandoverRequest {
  ticketNo: string
  roomId: string
  date: string
  periodPair: string
  origNoticeVersion?: string | null
  evidenceSummary: string
  handedOverBy: string
  handedOverAt: string
  expectedTicketVersion: number
}

export interface HandoverReceiptResult {
  handoverId: string
  ticketNo: string
  status: string
  createdAt: string
}

export interface ResolveNoticeHandoverRequest {
  version: number
  status: 'CORRECTED' | 'CLOSED_NO_CHANGE'
  correctedNoticeVersion: string | null
  conclusion: string
}

export interface ResolveNoticeHandoverResult {
  handoverId: string
  ticketNo: string
  status: string
  receiverId: string
  correctedNoticeVersion: string | null
  resolvedAt: string
}

/** IF-A-11a：读取当前生效或指定历史版本的开放规则。 */
export function getOpeningRules(version?: string, signal?: AbortSignal) {
  const trimmed = version?.trim()
  const suffix = trimmed ? `?version=${encodeURIComponent(trimmed)}` : ''
  return apiGet<OpeningRuleData>(`/api/v1/resource/opening-rules${suffix}`, {
    role: 'RESOURCE_ADMIN',
    signal,
  })
}

/** IF-A-11b：发布新版开放规则（严格 7 个契约允许字段 + Idempotency-Key）。 */
export function putOpeningRules(body: PutOpeningRuleRequest, signal?: AbortSignal) {
  const payload: PutOpeningRuleRequest = {
    baseVersion: body.baseVersion.trim(),
    reviewTimeoutMinutes: body.reviewTimeoutMinutes,
    prefetchHourLocal: body.prefetchHourLocal,
    slotMapping: body.slotMapping,
    validityPolicy: body.validityPolicy,
    disablePolicy: body.disablePolicy,
    changeReason: body.changeReason.trim(),
  }
  return apiRequest<OpeningRuleData>('/api/v1/resource/opening-rules', {
    method: 'PUT',
    body: payload,
    role: 'RESOURCE_ADMIN',
    idempotencyKey: createIdempotencyKey(`put-rule-${payload.baseVersion}`),
    signal,
  })
}

/** A-API-20：按日期区间与可选学期码查询校历与教学周映射。 */
export function listCalendars(
  params: { from?: string; to?: string; termCode?: string },
  signal?: AbortSignal,
) {
  const query = new URLSearchParams()
  if (params.from) query.set('from', params.from)
  if (params.to) query.set('to', params.to)
  if (params.termCode?.trim()) query.set('termCode', params.termCode.trim())
  const suffix = query.toString() ? `?${query.toString()}` : ''
  return apiGet<CalendarListResult>(`/api/v1/resource/calendars${suffix}`, {
    role: 'RESOURCE_ADMIN',
    signal,
  })
}

/** A-API-21：新增或更新单日校历映射（严格允许字段集 + Idempotency-Key）。 */
export function upsertCalendarDate(
  calendarDate: string,
  body: UpsertCalendarRequest,
  signal?: AbortSignal,
) {
  const payload: UpsertCalendarRequest = {
    termCode: body.termCode.trim(),
    academicWeek: body.academicWeek,
    weekday: body.weekday,
    dayType: body.dayType.trim(),
    collectionEnabled: body.collectionEnabled,
  }
  const remark = body.remark?.trim()
  if (remark) payload.remark = remark
  return apiRequest<UpsertCalendarResult>(
    `/api/v1/resource/calendars/${encodeURIComponent(calendarDate)}`,
    {
      method: 'PUT',
      body: payload,
      role: 'RESOURCE_ADMIN',
      idempotencyKey: createIdempotencyKey(`upsert-cal-${calendarDate}`),
      signal,
    },
  )
}

/** A-API-22：分页查询只追加审计日志。 */
export function listAuditLogs(
  params: {
    noticeId?: string
    taskId?: string
    targetId?: string
    traceId?: string
    from?: string
    to?: string
    page: number
    pageSize: number
  },
  signal?: AbortSignal,
) {
  const query = new URLSearchParams({
    page: String(params.page),
    pageSize: String(params.pageSize),
  })
  if (params.noticeId?.trim()) query.set('noticeId', params.noticeId.trim())
  if (params.taskId?.trim()) query.set('taskId', params.taskId.trim())
  if (params.targetId?.trim()) query.set('targetId', params.targetId.trim())
  if (params.traceId?.trim()) query.set('traceId', params.traceId.trim())
  if (params.from?.trim()) query.set('from', params.from.trim())
  if (params.to?.trim()) query.set('to', params.to.trim())
  return apiGet<AuditLogListResult>(`/api/v1/resource/audit-logs?${query.toString()}`, {
    role: 'RESOURCE_ADMIN',
    signal,
  })
}

/** A-API-23：登记模块 E 移交的公告错误线索（经治理管理员代理为 SERVICE_E）。 */
export function receiveNoticeHandover(
  body: ReceiveNoticeHandoverRequest,
  signal?: AbortSignal,
) {
  const payload: ReceiveNoticeHandoverRequest = {
    ticketNo: body.ticketNo.trim(),
    roomId: body.roomId.trim(),
    date: body.date.trim(),
    periodPair: body.periodPair.trim(),
    evidenceSummary: body.evidenceSummary.trim(),
    handedOverBy: body.handedOverBy.trim(),
    handedOverAt: body.handedOverAt.trim(),
    expectedTicketVersion: body.expectedTicketVersion,
  }
  if (body.origNoticeVersion !== undefined) {
    payload.origNoticeVersion = body.origNoticeVersion ? body.origNoticeVersion.trim() : null
  }
  return apiRequest<HandoverReceiptResult>('/api/v1/resource/notice-handovers', {
    method: 'POST',
    body: payload,
    role: 'GOVERNANCE_ADMIN',
    idempotencyKey: createIdempotencyKey(`recv-handover-${payload.ticketNo}`),
    signal,
  })
}

/** A-API-24：签收并处置公告错误移交工单（显式包含 correctedNoticeVersion）。 */
export function resolveNoticeHandover(
  ticketNo: string,
  body: ResolveNoticeHandoverRequest,
  signal?: AbortSignal,
) {
  const payload: ResolveNoticeHandoverRequest = {
    version: body.version,
    status: body.status,
    correctedNoticeVersion:
      body.correctedNoticeVersion && body.correctedNoticeVersion.trim() !== ''
        ? body.correctedNoticeVersion.trim()
        : null,
    conclusion: body.conclusion.trim(),
  }
  return apiRequest<ResolveNoticeHandoverResult>(
    `/api/v1/resource/notice-handovers/${encodeURIComponent(ticketNo.trim())}/resolve`,
    {
      method: 'POST',
      body: payload,
      role: 'RESOURCE_ADMIN',
      idempotencyKey: createIdempotencyKey(`resolve-handover-${ticketNo.trim()}`),
      signal,
    },
  )
}
