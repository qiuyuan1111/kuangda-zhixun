import { describe, expect, it } from 'vitest'
import { readCatalog } from './catalog'
import { filterRoomsByKeyword } from './rules'
import type { RoomEligibilityItem } from './api'

function pageOf(page: number, snapshotVersion = 'v1') {
  const items = Array.from({length: page === 3 ? 43 : 100}, (_, i) => {
    const n = (page - 1) * 100 + i + 1
    return {roomId: 'B5-R'+n, roomNo: 'R'+n, buildingId:'B5', buildingName:'博学楼5号楼',
      eligibility: n === 243 ? 'AVAILABLE' : 'UNAVAILABLE'} as RoomEligibilityItem
  })
  return { data:{page, snapshotVersion, pageSize:100, total:243, items, unavailableScopes:[]}, envelope:{traceId:'test'} }
}
describe('A 教室全量查询', () => {
  it('按全量台账搜索第三页上的教室', async () => {
    const full=await readCatalog(async i=>pageOf(i))
    expect(full.items).toHaveLength(243)
    expect(filterRoomsByKeyword(full.items, 'r243').map(x=>x.roomId)).toEqual(['B5-R243'])
  })
  it('分页中途变更时重新查询', async () => {
    const pages:number[]=[]
    const res=await readCatalog(async i=>{pages.push(i);return pageOf(i, pages.length === 2 ? 'v2' : 'v1')})
    expect(pages).toEqual([1,2,1,2,3])
    expect(res.items).toHaveLength(243)
  })
  it('不拼接不同版本的结果', async () => {
    await expect(readCatalog(async i=>pageOf(i,String(i)))).rejects.toThrow('发生变化')
  })
  it('缺失和重复均拒绝显示', async () => {
    await expect(readCatalog(async i=>{const p=pageOf(i);p.data.items.pop();return p})).rejects.toThrow('不完整')
    await expect(readCatalog(async i=>{const p=pageOf(i);p.data.items[0]!.roomId='dup';return p})).rejects.toThrow('重复')
  })
})
