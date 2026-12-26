import { describe, expect, it, vi } from 'vitest'
import type { RoomItem } from '@/modules/c/api'
import { searchRooms } from '@/modules/c/api'
import { buildingRooms, buildings, roomVacancies } from './boxue'
import routes from './router'

vi.mock('@/modules/c/api', () => ({ searchRooms: vi.fn() }))

const room: RoomItem = {
  building: 'B2', roomId: 'B2-B204', roomNo: 'B204', floor: 2, eligibility: 'AVAILABLE',
  noticeSlot: 'S3-S4', recommendableFree: 3, stale: 'FRESH', latestCaptureTime: null, sortRule: '',
}

function page(item: RoomItem, page: number, total: number) {
  const data = { page, pageSize: 1, total, items: [item], sortRule: '', unavailableScopes: [
    { buildingId: 'B2', campus: '南湖校区', date: '2026-12-27', periodPair: '3-4',
      venueCategory: 'TEACHING', reason: 'SOURCE_UNAVAILABLE' },
  ] }
  return { data, headers: new Headers(), envelope: { data, code: 0, traceId: '', message: '' } }
}

describe('博学楼导览', () => {
  it('使用 A 台账中的五栋楼，导览及详情仅学生可访问，历史回放仅授权管理员可访问', () => {
    expect(buildings.map(b => [b.id, b.label])).toEqual([
      ['B1', '博一'], ['B2', '博二'], ['B3', '博三'], ['B4', '博四'], ['B5', '博五'],
    ])
    expect(routes.find(r => r.path === '/boxue')?.meta?.roles).toEqual(['STUDENT'])
    for (const route of routes) {
      expect(route.meta?.roles).toEqual(route.path.endsWith('/replay')
        ? ['MONITOR_ADMIN', 'GOVERNANCE_ADMIN'] : ['STUDENT'])
    }
  })

  it('仅展示开放且新鲜的可推荐空座，未知与零座区分', () => {
    expect(roomVacancies(room)).toBe(3)
    expect(roomVacancies({ ...room, recommendableFree: 0 })).toBe(0)
    expect(roomVacancies({ ...room, recommendableFree: null })).toBeNull()
    expect(roomVacancies({ ...room, stale: 'EXPIRED' })).toBeNull()
    expect(roomVacancies({ ...room, eligibility: 'UNAVAILABLE' })).toBeNull()
  })

  it('按楼栋请求完整分页，保留公告来源缺失标识', async () => {
    const signal = new AbortController().signal
    const next = { ...room, roomId: 'B2-A302', roomNo: 'A302', floor: 3 }
    vi.mocked(searchRooms).mockResolvedValueOnce(page(room, 1, 2)).mockResolvedValueOnce(page(next, 2, 2))
    expect(await buildingRooms('B2', '2026-12-27', 'S3', signal)).toEqual({ rooms: [room, next], partial: true })
    expect(searchRooms).toHaveBeenLastCalledWith({
      building: 'B2', date: '2026-12-27', slot: 'S3', sort: 'LOCATION_ASC', pageSize: 100, page: 2,
    }, signal)
  })

  it('拒绝跨楼栋、重复页和未开放教室', async () => {
    const read = () => buildingRooms('B2', '2026-12-27', 'S3', new AbortController().signal)
    vi.mocked(searchRooms).mockResolvedValueOnce(page({ ...room, building: 'B1' }, 1, 1))
    await expect(read()).rejects.toThrow('不一致')
    vi.mocked(searchRooms).mockResolvedValueOnce(page(room, 1, 2)).mockResolvedValueOnce(page(room, 2, 2))
    await expect(read()).rejects.toThrow('不一致')
    vi.mocked(searchRooms).mockResolvedValueOnce(page({ ...room, eligibility: 'UNAVAILABLE' }, 1, 1))
    await expect(read()).rejects.toThrow('不一致')
  })
})
