import type { RoomEligibilityItem, SeatPositionItem } from './api'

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

/** 将二态资格枚举转换为中文展示文本。 */
export function eligibilityLabel(eligibility: string): string {
  return ELIGIBILITY_LABELS[eligibility] ?? eligibility
}

/** 将不可用原因码转换为中文展示文本；空值表示正常开放。 */
export function eligibilityReasonLabel(reason: string | null | undefined): string {
  if (!reason) return '正常开放'
  return REASON_LABELS[reason] ?? reason
}

/** 将楼栋类型枚举转换为中文标签。 */
export function buildingTypeLabel(type: string): string {
  return BUILDING_TYPE_LABELS[type] ?? type
}

/** 将布局版本状态枚举转换为中文标签。 */
export function layoutStatusLabel(status: string): string {
  return LAYOUT_STATUS_LABELS[status] ?? status
}

/** 规范化教室编号输入（去首尾空白并转大写）。 */
export function normalizeRoomIdInput(raw: string): string {
  return raw.trim().toUpperCase()
}

/** 按关键词在当前页教室列表中匹配 roomId、roomNo、buildingId 或 buildingName。 */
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

/** 将 [0, 1] 归一化座位坐标钳制并转换为百分比数值。 */
export function seatPointPercent(coord: number | string): number {
  const value = typeof coord === 'number' ? coord : Number(coord)
  if (!Number.isFinite(value)) return 0
  const clamped = Math.min(1, Math.max(0, value))
  return Number((clamped * 100).toFixed(2))
}

/** 将 ISO 时间字符串格式化为校园当地时区（Asia/Shanghai）可读时间。 */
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

/** 校验 IF-A-09 状态变更表单参数，返回错误提示或 null。 */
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

/** 从 40901 乐观锁冲突消息中提取服务端当前版本号。 */
export function extractConflictVersion(message: string | null | undefined): number | null {
  if (!message) return null
  const match = message.match(/当前\s*version\s*=\s*(\d+)/i)
  if (!match) return null
  const parsed = Number(match[1])
  return Number.isInteger(parsed) && parsed >= 1 ? parsed : null
}

/** 解析逗号/空格分隔的过道列号字符串（1 起始正整数集合）。 */
export function parseAisleCols(raw: string, gridCols: number): number[] {
  const trimmed = raw.trim()
  if (!trimmed) return []
  const result = new Set<number>()
  for (const part of trimmed.split(/[,\s，]+/)) {
    if (!part) continue
    if (!/^\d+$/.test(part)) {
      throw new Error(`非法过道列号: ${part}`)
    }
    const col = Number(part)
    if (!Number.isInteger(col) || col < 1 || col > gridCols) {
      throw new Error(`过道列号必须在 1..${gridCols} 范围内: ${col}`)
    }
    result.add(col)
  }
  return Array.from(result).sort((a, b) => a - b)
}

/**
 * 按讲台朝上俯视基准坐标系（x ∈ [0.06, 0.94], y ∈ [0.10, 0.92]，精确到 4 位小数）
 * 生成合法的无编号网格座位点位，自动跳过过道列。
 * 仅当网格尺寸与过道列结构与上一版一致时按 row:col 继承 prevPosId；结构变化时统一置 null，
 * 避免行列或过道位移导致不同物理座位错误串联。
 */
export function buildGridSeatPositions(input: {
  roomId: string
  gridRows: number
  gridCols: number
  nextVersion: number
  aisleCols?: number[]
  prevSeats?: SeatPositionItem[]
  prevGridRows?: number
  prevGridCols?: number
}): SeatPositionItem[] {
  const { roomId, gridRows, gridCols, nextVersion, prevGridRows, prevGridCols } = input
  if (!Number.isInteger(gridRows) || gridRows < 1 || gridRows > 60) {
    throw new Error('逻辑排数必须在 1..60 之间')
  }
  if (!Number.isInteger(gridCols) || gridCols < 1 || gridCols > 60) {
    throw new Error('逻辑列数必须在 1..60 之间')
  }
  const aisleSet = new Set(input.aisleCols ?? [])
  const prevSeats = input.prevSeats ?? []
  let canInheritPrev = prevSeats.length > 0
  if (canInheritPrev && prevGridRows !== undefined && prevGridRows !== gridRows) {
    canInheritPrev = false
  }
  if (canInheritPrev && prevGridCols !== undefined && prevGridCols !== gridCols) {
    canInheritPrev = false
  }
  if (canInheritPrev && prevGridRows !== undefined && prevGridCols !== undefined) {
    const prevOccupiedCols = new Set(prevSeats.map((s) => s.col))
    const prevAisleSet = new Set<number>()
    for (let c = 1; c <= prevGridCols; c++) {
      if (!prevOccupiedCols.has(c)) prevAisleSet.add(c)
    }
    if (
      prevAisleSet.size !== aisleSet.size ||
      Array.from(prevAisleSet).some((c) => !aisleSet.has(c))
    ) {
      canInheritPrev = false
    }
  }
  const prevMap = new Map<string, string>()
  if (canInheritPrev) {
    for (const seat of prevSeats) {
      prevMap.set(`${seat.row}:${seat.col}`, seat.posId)
    }
  }
  const normalizedRoom = roomId.replace(/[^A-Za-z0-9]/g, '').toUpperCase()
  const seats: SeatPositionItem[] = []
  for (let row = 1; row <= gridRows; row++) {
    const yRatio = gridRows === 1 ? 0.5 : (row - 1) / (gridRows - 1)
    const y = Number((0.1 + yRatio * 0.82).toFixed(4))
    for (let col = 1; col <= gridCols; col++) {
      if (aisleSet.has(col)) continue
      const xRatio = gridCols === 1 ? 0.5 : (col - 1) / (gridCols - 1)
      const x = Number((0.06 + xRatio * 0.88).toFixed(4))
      const rowCode = String(row).padStart(2, '0')
      const colCode = String(col).padStart(2, '0')
      seats.push({
        posId: `P-${normalizedRoom}-V${nextVersion}-${rowCode}${colCode}`,
        row,
        col,
        x,
        y,
        prevPosId: canInheritPrev ? (prevMap.get(`${row}:${col}`) ?? null) : null,
      })
    }
  }
  return seats
}
