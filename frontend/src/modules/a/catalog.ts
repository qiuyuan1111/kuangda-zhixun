import { rooms } from '@/studio/context'
import type { RoomEligibilityItem, RoomEligibilityListResult } from './api'

type Page = { data: RoomEligibilityListResult; envelope: {traceId: string} }

// An A snapshot covers every page for one date, slot and building.
export async function readCatalog(fetchPage: (page: number) => Promise<Page>) {
  for (let attempt = 0; attempt < 3; attempt++) {
    const items: RoomEligibilityItem[] = []
    const seen = new Set<string>()
    let first: Page | undefined
    for (let page = 1; page <= 50; page++) {
      const result = await fetchPage(page)
      first ??= result
      const data = result.data
      const { total, pageSize, snapshotVersion } = first.data
      if (snapshotVersion !== data.snapshotVersion || total !== data.total || pageSize !== data.pageSize) break
      if (!snapshotVersion || data.page !== page || !(pageSize > 0 && pageSize <= 100)
        || !Number.isInteger(total) || total < 0 || data.items.length !== Math.min(pageSize, total - items.length)) {
        throw new Error('教室清单不完整，请重新查询。')
      }
      for (const room of data.items) {
        if (!room.roomId || seen.has(room.roomId)) throw new Error('教室编号重复或缺失，请重新查询。')
        seen.add(room.roomId)
        items.push(room)
      }
      if (items.length === total) return { items, snapshotVersion, unavailableScopes: first.data.unavailableScopes ?? [], traceId: first.envelope.traceId }
    }
  }
  throw new Error('教室清单在翻页时发生变化，请重新查询。')
}

// The local demo injects only configured cameras. A's room registry always comes from IF-A-01.
export function videoBindings() {
  const map = new Map<string, string>()
  for (const [room, value] of Object.entries(rooms)) {
    if (value.camera && value.clip) map.set(room, value.clip)
  }
  return map
}
