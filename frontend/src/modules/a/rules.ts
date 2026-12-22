import type { RoomEligibilityItem } from './api'

const ELIGIBILITY_LABELS: Record<string, string> = {
  AVAILABLE: '可自习',
  UNAVAILABLE: '不可自习',
}

const REASON_LABELS: Record<string, string> = {
  DISABLED: '已停用',
  CLOSED: '临时关闭',
  SOURCE_UNAVAILABLE: '公告源暂不可用',
  NO_NOTICE: '暂无有效公告',
  EXPIRED: '公告已过期',
  NOT_LISTED: '不在开放清单内',
}

const BUILDING_TYPE_LABELS: Record<string, string> = {
  TEACHING: '教学楼',
  DORM: '宿舍',
  CANTEEN: '食堂',
}

const LAYOUT_STATUS_LABELS: Record<string, string> = {
  PUBLISHED: '已发布（现行）',
  ARCHIVED: '已归档',
}

export function eligibilityLabel(eligibility: string): string {
  return ELIGIBILITY_LABELS[eligibility] ?? eligibility
}

export function eligibilityReasonLabel(reason: string | null | undefined): string {
  if (!reason) return '正常开放'
  return REASON_LABELS[reason] ?? reason
}

export function buildingTypeLabel(type: string): string {
  return BUILDING_TYPE_LABELS[type] ?? type
}

export function layoutStatusLabel(status: string): string {
  return LAYOUT_STATUS_LABELS[status] ?? status
}

export function normalizeRoomIdInput(raw: string): string {
  return raw.trim().toUpperCase()
}

export function filterRoomsByKeyword(
  items: RoomEligibilityItem[],
  keyword: string,
): RoomEligibilityItem[] {
  const q = keyword.trim().toLowerCase()
  if (!q) return items
  return items.filter(
    (item) =>
      item.roomId.toLowerCase().includes(q) ||
      item.roomNo.toLowerCase().includes(q) ||
      item.buildingId.toLowerCase().includes(q) ||
      item.buildingName.toLowerCase().includes(q),
  )
}

export function seatPointPercent(coord: number | string): number {
  const value = typeof coord === 'number' ? coord : Number(coord)
  if (!Number.isFinite(value)) return 0
  const clamped = Math.min(1, Math.max(0, value))
  return Number((clamped * 100).toFixed(2))
}

export function formatCampusTime(iso: string | null | undefined): string {
  if (!iso) return '—'
  const date = new Date(iso)
  if (Number.isNaN(date.getTime())) return iso
  return new Intl.DateTimeFormat('zh-CN', {
    timeZone: 'Asia/Shanghai',
    year: 'numeric',
    month: '2-digit',
    day: '2-digit',
    hour: '2-digit',
    minute: '2-digit',
    second: '2-digit',
    hour12: false,
  }).format(date)
}

export function validatePatchRoomForm(input: {
  version: number
  enabled?: boolean
  temporarilyClosed?: boolean
  closeReason?: string
}): string | null {
  if (!Number.isInteger(input.version) || input.version < 1) {
    return '乐观锁版本号 version 必须是大于等于 1 的整数'
  }
  const hasEnabled = typeof input.enabled === 'boolean'
  const hasClosed = typeof input.temporarilyClosed === 'boolean'
  if (!hasEnabled && !hasClosed) {
    return 'enabled 与 temporarilyClosed 至少需要指定一项'
  }
  if (input.closeReason !== undefined && input.closeReason.trim().length > 255) {
    return '关闭原因长度不能超过 255 个字符'
  }
  return null
}

export function extractConflictVersion(message: string | null | undefined): number | null {
  if (!message) return null
  const match = message.match(/当前\s*version\s*=\s*(\d+)/i)
  if (!match) return null
  const parsed = Number(match[1])
  return Number.isInteger(parsed) && parsed >= 1 ? parsed : null
}
