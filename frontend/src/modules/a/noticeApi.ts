import {
  apiGet,
  apiRequest,
  ApiError,
  createIdempotencyKey,
  createTraceId,
  parseEnvelope,
  type ApiResult,
} from '@/api/client'
import type { CollectionScope } from './noticeRules'

export interface NoticeDiffSummary {
  added: number
  removed: number
  seatCountChanged: number
  becameZero: boolean
}

export interface NoticeListItem {
  noticeId: string
  noticeVersion: string | null
  taskId: string
  roundId: string | null
  sourceType: 'ACADEMIC_EXCEL' | 'WECHAT_IMAGE' | string
  date: string
  buildingId: string
  venueCategory: string
  periodPair: string
  status: 'PENDING_REVIEW' | 'PUBLISHED' | 'REJECTED' | 'ARCHIVED' | string
  reviewVersion: number
  comparedNoticeVersion: string | null
  isZeroEmptyList: boolean
  unresolvedErrorCount: number
  capacityDiffCount: number
  diffSummary: NoticeDiffSummary | null
  capturedAt: string
  reviewDueAt: string
}

export interface NoticeListResult {
  items: NoticeListItem[]
  page: number
  pageSize: number
  total: number
}

export interface NoticeSourceFileMeta {
  fileId: string
  fileRole: string
  originalFilename: string
  contentType: string
  fileSizeBytes: number
  sha256Checksum: string
  uploadMode: string
  createdAt: string
}

export interface NoticeRowItem {
  rowId: string
  rowNo: number
  rawVenueName: string | null
  rawSeatCountText: string | null
  draftVenueName: string | null
  matchedRoomId: string | null
  academicSeatCount: number | null
  layoutCapacitySnapshot: number | null
  hasCapacityDiff: boolean
  rowStatus: 'VALID' | 'ERROR' | 'REMOVED' | 'CORRECTED' | string
  errorField: string | null
  errorReason: string | null
}

export interface NoticeDetailResult {
  notice: NoticeListItem
  scope: CollectionScope
  expectedRowCount: number | null
  files: NoticeSourceFileMeta[]
  rows: NoticeRowItem[]
}

export interface UploadNoticeParams {
  file: File
  annotatedFile?: File | null
  sourceType: 'ACADEMIC_EXCEL' | 'WECHAT_IMAGE'
  date: string
  capturedAt: string
  scope: CollectionScope
  taskId?: string
  roundId?: string
  expectedRowCount?: number
  idempotencyKey?: string
}

export interface UploadNoticeResult {
  noticeId: string
  taskId: string
  status: string
  reviewVersion: number
  comparedNoticeVersion: string | null
  isZeroEmptyList: boolean
  totalRowCount: number
  unresolvedErrorCount: number
  capacityDiffCount: number
  reviewDueAt: string
}

export interface PatchNoticeRowRequest {
  reviewVersion: number
  correctionReason: string
  draftVenueName?: string
  matchedRoomId?: string
  academicSeatCount?: number
}

export interface PatchNoticeRowResult {
  noticeId: string
  rowId: string
  reviewVersion: number
  row: NoticeRowItem
  unresolvedErrorCount: number
}

export interface VerifyNoticeRequest {
  action: 'CONFIRM' | 'REJECT'
  reviewVersion: number
  comparedNoticeVersion?: string | null
  baseVersion?: string | null
  remark?: string
}

export interface VerifyNoticeResult {
  noticeId: string
  status: string
  noticeVersion: string | null
  reviewVersion: number
  effectiveAt: string | null
  reviewedAt: string
}

export interface DownloadedNoticeFile {
  blob: Blob
  filename: string
  contentType: string
  traceId: string
}

/** IF-A-10a：按状态/轮次/日期/楼栋分页查询待审与历史公告清单。 */
export function listNotices(
  params: {
    status?: string
    roundId?: string
    date?: string
    buildingId?: string
    page: number
    pageSize: number
  },
  signal?: AbortSignal,
) {
  const query = new URLSearchParams({
    page: String(params.page),
    pageSize: String(params.pageSize),
  })
  if (params.status) query.set('status', params.status)
  if (params.roundId) query.set('roundId', params.roundId)
  if (params.date) query.set('date', params.date)
  if (params.buildingId) query.set('buildingId', params.buildingId)
  return apiGet<NoticeListResult>(`/api/v1/resource/notices?${query.toString()}`, {
    role: 'RESOURCE_ADMIN',
    signal,
  })
}

/** IF-A-10b：获取单份公告详情、归档文件元数据与逐行校验明细。 */
export function getNoticeDetail(noticeId: string, signal?: AbortSignal) {
  return apiGet<NoticeDetailResult>(
    `/api/v1/resource/notices/${encodeURIComponent(noticeId)}`,
    { role: 'RESOURCE_ADMIN', signal },
  )
}

/** IF-A-07a：上传教务 Excel 原件/副本或备用公众号原图并进入待审队列。 */
export async function uploadNoticeSource(
  params: UploadNoticeParams,
  signal?: AbortSignal,
): Promise<ApiResult<UploadNoticeResult>> {
  const form = new FormData()
  form.append('file', params.file)
  if (params.sourceType === 'ACADEMIC_EXCEL' && params.annotatedFile) {
    form.append('annotatedFile', params.annotatedFile)
  }
  form.append('sourceType', params.sourceType)
  form.append('date', params.date)
  form.append('capturedAt', params.capturedAt)
  form.append('scope', JSON.stringify(params.scope))
  if (params.taskId) form.append('taskId', params.taskId)
  if (params.roundId) form.append('roundId', params.roundId)
  if (params.expectedRowCount !== undefined) {
    form.append('expectedRowCount', String(params.expectedRowCount))
  }

  const traceId = createTraceId()
  const headers = new Headers({
    Accept: 'application/json',
    'X-Trace-Id': traceId,
    'X-Demo-Role': 'RESOURCE_ADMIN',
    'Idempotency-Key': params.idempotencyKey ?? createIdempotencyKey('notice-upload'),
  })

  let response: Response
  try {
    response = await fetch('/api/v1/resource/notices', {
      method: 'POST',
      headers,
      body: form,
      signal,
    })
  } catch (cause) {
    if (cause instanceof DOMException && cause.name === 'AbortError') throw cause
    throw new ApiError('无法连接资源服务，请确认测试环境已启动', 0, traceId, 0)
  }

  const raw = await response.text()
  if (!raw) {
    throw new ApiError(
      `服务返回空响应（HTTP ${response.status}）`,
      response.status,
      traceId,
      response.status,
    )
  }
  const envelope = parseEnvelope<UploadNoticeResult>(
    raw,
    response.status,
    response.headers.get('x-trace-id') ?? undefined,
  )
  if (!response.ok) {
    throw new ApiError(
      envelope.message || `HTTP ${response.status}`,
      envelope.code,
      envelope.traceId,
      response.status,
    )
  }
  return { data: envelope.data, envelope, headers: response.headers }
}

/** 从 Content-Disposition 响应头解析 UTF-8 或回退文件名。 */
export function parseContentDispositionFilename(
  headerValue: string | null,
  fallback: string,
): string {
  if (!headerValue) return fallback
  const utf8Match = /filename\*\s*=\s*UTF-8''([^;]+)/i.exec(headerValue)
  if (utf8Match?.[1]) {
    try {
      return decodeURIComponent(utf8Match[1].trim())
    } catch {
      return utf8Match[1].trim()
    }
  }
  const plainMatch = /filename\s*=\s*"?([^";]+)"?/i.exec(headerValue)
  return plainMatch?.[1]?.trim() || fallback
}

/** IF-A-10c：下载归档原件、副本或公众号原图。 */
export async function downloadNoticeOriginal(
  noticeId: string,
  fileRole?: string,
  signal?: AbortSignal,
): Promise<DownloadedNoticeFile> {
  const traceId = createTraceId()
  const suffix = fileRole ? `?fileRole=${encodeURIComponent(fileRole)}` : ''
  const headers = new Headers({
    'X-Trace-Id': traceId,
    'X-Demo-Role': 'RESOURCE_ADMIN',
  })

  let response: Response
  try {
    response = await fetch(
      `/api/v1/resource/notices/${encodeURIComponent(noticeId)}/original${suffix}`,
      { method: 'GET', headers, signal },
    )
  } catch (cause) {
    if (cause instanceof DOMException && cause.name === 'AbortError') throw cause
    throw new ApiError('无法连接资源服务，下载失败', 0, traceId, 0)
  }

  if (!response.ok) {
    const raw = await response.text()
    if (raw) {
      parseEnvelope<unknown>(
        raw,
        response.status,
        response.headers.get('x-trace-id') ?? traceId,
      )
    }
    throw new ApiError(`下载归档文件失败（HTTP ${response.status}）`, response.status, traceId, response.status)
  }

  const blob = await response.blob()
  const contentType = response.headers.get('content-type') || blob.type || 'application/octet-stream'
  const fallback = `${noticeId}_${fileRole || 'original'}`
  const filename = parseContentDispositionFilename(
    response.headers.get('content-disposition'),
    fallback,
  )
  return {
    blob,
    filename,
    contentType,
    traceId: response.headers.get('x-trace-id') ?? traceId,
  }
}

/** IF-A-10d：手工修正待审公告明细行并重新校验（仅发送契约允许字段）。 */
export function patchNoticeRow(
  noticeId: string,
  rowId: string,
  body: PatchNoticeRowRequest,
  signal?: AbortSignal,
) {
  const payload: PatchNoticeRowRequest = {
    reviewVersion: body.reviewVersion,
    correctionReason: body.correctionReason.trim(),
  }
  if (body.draftVenueName !== undefined && body.draftVenueName.trim() !== '') {
    payload.draftVenueName = body.draftVenueName.trim()
  }
  if (body.matchedRoomId !== undefined && body.matchedRoomId.trim() !== '') {
    payload.matchedRoomId = body.matchedRoomId.trim()
  }
  if (body.academicSeatCount !== undefined) {
    payload.academicSeatCount = body.academicSeatCount
  }

  return apiRequest<PatchNoticeRowResult>(
    `/api/v1/resource/notices/${encodeURIComponent(noticeId)}/rows/${encodeURIComponent(rowId)}`,
    {
      method: 'PATCH',
      body: payload,
      role: 'RESOURCE_ADMIN',
      idempotencyKey: createIdempotencyKey(`patch-row-${rowId}-v${body.reviewVersion}`),
      signal,
    },
  )
}

/** IF-A-07b：人工核验确认发布（CONFIRM）或整份驳回（REJECT）。 */
export function verifyNotice(
  noticeId: string,
  body: VerifyNoticeRequest,
  signal?: AbortSignal,
) {
  const payload: Record<string, unknown> = {
    action: body.action,
    reviewVersion: body.reviewVersion,
  }
  if (body.action === 'CONFIRM') {
    // 契约要求 CONFIRM 必须显式传入 comparedNoticeVersion（无现行版传 null）
    payload.comparedNoticeVersion = body.comparedNoticeVersion ?? null
    const trimmedBaseVersion = body.baseVersion?.trim()
    if (trimmedBaseVersion) {
      payload.baseVersion = trimmedBaseVersion
    }
  }
  const trimmedRemark = body.remark?.trim()
  if (trimmedRemark) {
    payload.remark = trimmedRemark
  }
  return apiRequest<VerifyNoticeResult>(
    `/api/v1/resource/notices/${encodeURIComponent(noticeId)}/verify`,
    {
      method: 'POST',
      body: payload,
      role: 'RESOURCE_ADMIN',
      idempotencyKey: createIdempotencyKey(`verify-${noticeId}-${body.action.toLowerCase()}`),
      signal,
    },
  )
}
