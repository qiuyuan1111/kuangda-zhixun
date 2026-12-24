import type { NoticeDetailResult, NoticeDiffSummary } from './noticeApi'

export interface CollectionScope {
  term: string
  campus: string
  week: number
  weekday: number
  buildingId: string
  venueCategory: string
  periods: number[]
}

export interface UploadNoticeFormInput {
  file: File | null
  sourceType: 'ACADEMIC_EXCEL' | 'WECHAT_IMAGE'
  date: string
  term: string
  campus: string
  week: number
  weekday: number
  buildingId: string
  venueCategory: string
  periodPair: string
}

export interface PatchNoticeRowFormInput {
  correctionReason: string
  draftVenueName: string
  matchedRoomId: string
  academicSeatCount: string
}

export const NOTICE_STATUS_OPTIONS: Array<{ value: string; label: string }> = [
  { value: '', label: '全部状态' },
  { value: 'PENDING_REVIEW', label: '待审核' },
  { value: 'PUBLISHED', label: '已发布' },
  { value: 'REJECTED', label: '已驳回' },
  { value: 'ARCHIVED', label: '已归档' },
]

export const PERIOD_PAIR_OPTIONS: Array<{ value: string; label: string }> = [
  { value: '1-2', label: '1-2 节（08:00-09:50）' },
  { value: '3-4', label: '3-4 节（10:10-12:00）' },
  { value: '5-6', label: '5-6 节（14:00-15:50）' },
  { value: '7-8', label: '7-8 节（16:10-18:00）' },
  { value: '9-10', label: '9-10 节（19:00-20:50）' },
  { value: '11-12', label: '11-12 节（晚间扩展）' },
]

export const FILE_ROLE_LABELS: Record<string, string> = {
  ACADEMIC_ORIGINAL: '教务原件',
  ACADEMIC_ANNOTATED_COPY: '查询信息副本',
  WECHAT_ORIGINAL_IMAGE: '公众号原图',
}

/** 返回公告状态的中文展示文本。 */
export function noticeStatusLabel(status: string): string {
  switch (status) {
    case 'PENDING_REVIEW':
      return '待审核'
    case 'PUBLISHED':
      return '已发布'
    case 'REJECTED':
      return '已驳回'
    case 'ARCHIVED':
      return '已归档'
    default:
      return status || '未知'
  }
}

/** 返回公告状态对应的 Element Plus Tag 类型。 */
export function noticeStatusTagType(
  status: string,
): 'warning' | 'success' | 'danger' | 'info' {
  switch (status) {
    case 'PENDING_REVIEW':
      return 'warning'
    case 'PUBLISHED':
      return 'success'
    case 'REJECTED':
      return 'danger'
    default:
      return 'info'
  }
}

/** 返回明细行状态的中文展示文本。 */
export function rowStatusLabel(status: string): string {
  switch (status) {
    case 'VALID':
      return '有效'
    case 'CORRECTED':
      return '已修正'
    case 'ERROR':
      return '异常'
    case 'REMOVED':
      return '已移除'
    default:
      return status || '未知'
  }
}

/** 返回明细行状态对应的 Element Plus Tag 类型。 */
export function rowStatusTagType(
  status: string,
): 'success' | 'warning' | 'danger' | 'info' {
  switch (status) {
    case 'VALID':
      return 'success'
    case 'CORRECTED':
      return 'warning'
    case 'ERROR':
      return 'danger'
    default:
      return 'info'
  }
}

/** 返回公告来源类型的中文展示文本。 */
export function sourceTypeLabel(sourceType: string): string {
  if (sourceType === 'ACADEMIC_EXCEL') return '教务导出 Excel'
  if (sourceType === 'WECHAT_IMAGE') return '公众号备用图'
  return sourceType || '未知'
}

/** 返回归档文件角色的中文展示文本。 */
export function fileRoleLabel(role: string): string {
  return FILE_ROLE_LABELS[role] ?? role
}

/** 格式化公告与现行版本的差异摘要。 */
export function formatDiffSummary(diff: NoticeDiffSummary | null, isZeroEmptyList = false): string {
  if (isZeroEmptyList) return '合法空表（0 间）'
  if (!diff) return '首次/无对比'
  if (diff.becameZero) return '变为 0 间'
  const parts: string[] = []
  if (diff.added > 0) parts.push(`+${diff.added}`)
  if (diff.removed > 0) parts.push(`-${diff.removed}`)
  if (diff.seatCountChanged > 0) parts.push(`容量变 ${diff.seatCountChanged}`)
  return parts.length > 0 ? parts.join(' / ') : '无变化'
}

/** 判断指定公告当前是否允许执行 CONFIRM 发布，并返回阻断原因。 */
export function canConfirmNotice(detail: NoticeDetailResult): {
  allowed: boolean
  reason: string
} {
  const { notice, rows } = detail
  if (notice.status !== 'PENDING_REVIEW') {
    return { allowed: false, reason: `当前状态为「${noticeStatusLabel(notice.status)}」，不可重复确认发布` }
  }
  if (notice.unresolvedErrorCount > 0) {
    return {
      allowed: false,
      reason: `仍有 ${notice.unresolvedErrorCount} 条异常明细未修正，请先修正或驳回`,
    }
  }
  if (notice.sourceType === 'WECHAT_IMAGE') {
    const effectiveRows = rows.filter((row) => row.rowStatus !== 'REMOVED')
    if (effectiveRows.length === 0) {
      return {
        allowed: false,
        reason: '公众号图片公告尚未录入有效明细行，禁止直接发布',
      }
    }
  }
  return { allowed: true, reason: '' }
}

/** 将双节段字符串（如 "3-4"）解析为起止节次数组（如 [3, 4]）。 */
export function buildScopePeriods(periodPair: string): [number, number] {
  const match = /^(\d{1,2})-(\d{1,2})$/.exec(periodPair.trim())
  if (!match) {
    throw new Error(`非法双节段: ${periodPair}`)
  }
  const first = Number(match[1])
  const second = Number(match[2])
  if (!Number.isInteger(first) || !Number.isInteger(second) || second !== first + 1 || first < 1 || second > 12) {
    throw new Error(`非法双节段范围: ${periodPair}`)
  }
  return [first, second]
}

/** 校验公告上传表单必填项与边界范围，通过返回 null。 */
export function validateUploadNoticeForm(input: UploadNoticeFormInput): string | null {
  if (!input.file) return '请选择待上传的公告原件文件'
  if (!/^\d{4}-\d{2}-\d{2}$/.test(input.date)) return '请选择有效的目标日期'
  if (!input.term.trim() || input.term.trim().length > 32) return '学期编码必填且不超过 32 字符'
  if (!input.campus.trim() || input.campus.trim().length > 32) return '校区名称必填且不超过 32 字符'
  if (!Number.isInteger(input.week) || input.week < 1 || input.week > 255) {
    return '教学周必须为 1~255 的整数'
  }
  if (!Number.isInteger(input.weekday) || input.weekday < 1 || input.weekday > 7) {
    return '星期必须为 1~7 的整数'
  }
  if (!input.buildingId.trim()) return '请选择所属教学楼'
  if (!input.venueCategory.trim() || input.venueCategory.trim().length > 32) {
    return '场地类别必填且不超过 32 字符'
  }
  try {
    buildScopePeriods(input.periodPair)
  } catch (cause) {
    return cause instanceof Error ? cause.message : '双节段格式非法'
  }
  return null
}

/** 校验明细行手工修正表单，通过返回 null。 */
export function validatePatchNoticeRowForm(input: PatchNoticeRowFormInput): string | null {
  const reason = input.correctionReason.trim()
  if (!reason) return '请填写修正原因'
  if (reason.length > 255) return '修正原因不能超过 255 字符'
  if (input.draftVenueName.trim().length > 128) return '修正场地名不能超过 128 字符'
  if (input.matchedRoomId.trim().length > 64) return '匹配教室编号不能超过 64 字符'
  const seatText = input.academicSeatCount.trim()
  if (seatText !== '') {
    if (!/^\d+$/.test(seatText)) return '核定座位数必须为非负整数'
    const value = Number(seatText)
    if (!Number.isSafeInteger(value) || value < 0) return '核定座位数必须为非负整数'
  }
  if (!input.draftVenueName.trim() && !input.matchedRoomId.trim() && seatText === '') {
    return '请至少修改场地名、匹配教室编号或座位数中的一项'
  }
  return null
}

/** 返回校园当地时区（Asia/Shanghai）的当前 ISO 8601 秒级时间戳。 */
export function nowOffsetIsoInCampus(now = new Date()): string {
  const parts = new Intl.DateTimeFormat('en-CA', {
    timeZone: 'Asia/Shanghai',
    year: 'numeric',
    month: '2-digit',
    day: '2-digit',
    hour: '2-digit',
    minute: '2-digit',
    second: '2-digit',
    hour12: false,
  }).formatToParts(now)
  const map: Record<string, string> = {}
  for (const part of parts) {
    map[part.type] = part.value
  }
  const hour = map.hour === '24' ? '00' : map.hour
  return `${map.year}-${map.month}-${map.day}T${hour}:${map.minute}:${map.second}+08:00`
}

export interface ParsedNoticeFilenameMeta {
  date?: string
  weekday?: number
  buildingId?: string
  periodPair?: string
  venueCategory?: string
  sourceType?: 'ACADEMIC_EXCEL' | 'WECHAT_IMAGE'
}

/** 从 YYYY-MM-DD 推导 ISO 星期（1=周一 ... 7=周日）。 */
export function isoWeekdayFromDate(dateStr: string): number {
  const parsed = new Date(`${dateStr}T12:00:00+08:00`)
  if (Number.isNaN(parsed.getTime())) return 1
  const day = parsed.getUTCDay()
  return day === 0 ? 7 : day
}

function isValidCalendarDate(dateStr: string): boolean {
  const match = /^(\d{4})-(\d{2})-(\d{2})$/.exec(dateStr)
  if (!match) return false
  const year = Number(match[1])
  const month = Number(match[2])
  const day = Number(match[3])
  const candidate = new Date(Date.UTC(year, month - 1, day))
  return (
    candidate.getUTCFullYear() === year &&
    candidate.getUTCMonth() === month - 1 &&
    candidate.getUTCDate() === day
  )
}

function resolveBuildingIdFromToken(
  token: string,
  buildings?: Array<{ buildingId: string; buildingName?: string }>,
): string | undefined {
  let candidate: string | undefined
  const boShortMatch = /^博(\d{1,2})$/.exec(token)
  const boFullMatch = /^博学楼(\d{1,2})号楼$/.exec(token)
  const codeMatch = /^B(\d{1,2})$/i.exec(token)

  if (boShortMatch) {
    candidate = `B${Number(boShortMatch[1])}`
  } else if (boFullMatch) {
    candidate = `B${Number(boFullMatch[1])}`
  } else if (codeMatch) {
    candidate = `B${Number(codeMatch[1])}`
  } else if (buildings && buildings.length > 0) {
    const exact = buildings.find(
      (item) =>
        item.buildingId.toUpperCase() === token.toUpperCase() ||
        (item.buildingName !== undefined && item.buildingName === token),
    )
    return exact?.buildingId
  }

  if (!candidate) return undefined
  if (buildings && buildings.length > 0) {
    const matched = buildings.find(
      (item) => item.buildingId.toUpperCase() === candidate.toUpperCase(),
    )
    return matched?.buildingId
  }
  return candidate
}

/**
 * 从待上传文件名中尽力解析来源类型、日期/星期、楼栋编号、双节段与场地类别，
 * 用于前端自动回填范围并预警文件名与表单不一致的情况。
 */
export function parseNoticeFilenameMetadata(
  filename: string,
  buildings?: Array<{ buildingId: string; buildingName?: string }>,
): ParsedNoticeFilenameMeta {
  const result: ParsedNoticeFilenameMeta = {}
  const baseName = filename.split(/[\\/]/).pop()?.trim() ?? ''
  if (!baseName) return result

  const extMatch = /\.([a-zA-Z0-9]+)$/.exec(baseName)
  const ext = extMatch?.[1]?.toLowerCase() ?? ''
  if (ext === 'xlsx' || ext === 'xls') {
    result.sourceType = 'ACADEMIC_EXCEL'
  } else if (ext === 'png' || ext === 'jpg' || ext === 'jpeg' || ext === 'webp') {
    result.sourceType = 'WECHAT_IMAGE'
  }

  const stem = extMatch ? baseName.slice(0, -extMatch[0].length) : baseName
  const tokens = stem.split(/[_\s]+/).filter((part) => part.length > 0)
  let periodIndex = -1

  for (let i = 0; i < tokens.length; i++) {
    const token = tokens[i]!
    if (!result.date && isValidCalendarDate(token)) {
      result.date = token
      result.weekday = isoWeekdayFromDate(token)
      continue
    }
    if (!result.buildingId) {
      const matchedBuildingId = resolveBuildingIdFromToken(token, buildings)
      if (matchedBuildingId) {
        result.buildingId = matchedBuildingId
        continue
      }
    }
    if (!result.periodPair && /^(1-2|3-4|5-6|7-8|9-10|11-12)$/.test(token)) {
      result.periodPair = token
      periodIndex = i
    }
  }

  if (periodIndex >= 0 && periodIndex + 1 < tokens.length) {
    const nextToken = tokens[periodIndex + 1]!.trim()
    if (
      nextToken.length > 0 &&
      nextToken.length <= 32 &&
      /[\u4e00-\u9fa5]/.test(nextToken) &&
      !/^(LIVE-VERIFY|MANUAL|TASK|ROUND)-/i.test(nextToken)
    ) {
      result.venueCategory = nextToken
    }
  }

  return result
}
