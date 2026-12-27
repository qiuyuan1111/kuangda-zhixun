import { searchRooms, type RoomItem } from '@/modules/c/api'
import { isRecommendable } from '@/modules/c/rules'
import { clock } from '@/studio/context'
import { locationText } from './rules'

// A 的楼栋编号。百分比相对南湖校区博学楼示意图，非测绘坐标。
export const buildings = [
  { id: 'B1', label: '博一', left: 25, top: 32 },
  { id: 'B2', label: '博二', left: 49, top: 29 },
  { id: 'B3', label: '博三', left: 25, top: 56 },
  { id: 'B4', label: '博四', left: 46, top: 71 },
  { id: 'B5', label: '博五', left: 73, top: 71 },
]

export function roomVacancies(room: RoomItem): number | null {
  const count = room.recommendableFree
  return isRecommendable(room) && count !== null && Number.isInteger(count) && count >= 0 ? count : null
}

export function cardSlotLabel(slot?: string | null) {
  const label = locationText(slot)
  return label.replace(/^S?(\d{1,2})-S?(\d{1,2})$/, '第 $1–$2 节')
}

export function roomCardInfo(room: RoomItem, capacity?: number) {
  const free = roomVacancies(room)
  const status = free !== null ? '可自习' : room.stale === 'EXPIRED' ? '已过期' : '待确认'
  // 版本切换时列表与布局可能暂时不一致，不能把超出容量的比例画成满格。
  const total = typeof capacity === 'number' && Number.isSafeInteger(capacity) && capacity > 0 && capacity >= (free ?? 0)
    ? capacity : null
  const ratio = total !== null && free !== null ? free / total : null
  const updated = clock(room.latestCaptureTime)
  return { free, status, total, ratio, updated: updated === '暂无' ? null : updated }
}

export async function buildingRooms(building: string, date: string, slot: string, signal: AbortSignal) {
  const rooms = new Map<string, RoomItem>()
  let partial = false
  let total: number | undefined
  for (let page = 1; ; page++) {
    const { data } = await searchRooms({ building, date, slot, sort: 'LOCATION_ASC', page, pageSize: 100 }, signal)
    total ??= data.total
    if (total !== data.total || data.page !== page || data.pageSize < 1 ||
        data.items.length !== Math.min(data.pageSize, total - rooms.size)) {
      throw new Error('开放教室列表已变动，请刷新。')
    }
    partial ||= data.unavailableScopes.some(scope => scope.buildingId === building)
    for (const room of data.items) {
      if (rooms.has(room.roomId) || room.building !== building || room.eligibility !== 'AVAILABLE') {
        throw new Error('教室信息不一致，请刷新。')
      }
      rooms.set(room.roomId, room)
    }
    if (rooms.size === total) return { rooms: [...rooms.values()], partial }
  }
}
