import {afterEach,describe,it,expect,vi} from 'vitest'
import { fixedRoster,pairFor,schoolIndex,listedText,collectSchool,readSchool,readCollectionTasks,type School } from './school'
import type { RoomEligibilityItem } from './api'

describe('A 固定教室与教务核对',()=>{
  const videos=new Map(Array.from({length:10},(_,i)=>['R'+i,'clip'+i] as const))
  const all=Array.from({length:243},(_,i)=>({roomId:'R'+i} as RoomEligibilityItem))
  const sample:School={
    pair:'3-4',date:'2026-12-23',captured:null,week:16,state:'complete',target:'3-4',
    rooms:Array.from(videos,([room,clip],i)=>({room,clip,capacity:137,mapped:130,listed:i===1,academic:i===1?211:null}))
  }
  it('外部台账按视频绑定交集显示，不截取前十条',()=>{
    expect(fixedRoster([...all].reverse(),videos).map(r=>r.roomId)).toEqual([...videos.keys()].reverse())
    expect(fixedRoster(all,new Map())).toHaveLength(243)
  })
  it('节次配对，缺失时不误用相邻时段',()=>{
    expect(['S1','S2','S3','S4','S10','S11','S12'].map(pairFor)).toEqual(['1-2','1-2','3-4','3-4','9-10',undefined,undefined])
    expect(schoolIndex(sample,'2026-12-23','S1').size).toBe(0)
    expect(schoolIndex(sample,'2026-12-24','S3').size).toBe(0)
    expect(listedText()).toBe('未采集')
  })
  it('名单只影响教务标记，保留未命中教室和原坐标容量',()=>{
    const index=schoolIndex(sample,'2026-12-23','S4')
    expect(index.size).toBe(10)
    expect(listedText(index.get('R0'))).toBe('未列入名单')
    expect(listedText(index.get('R1'))).toBe('空闲名单内')
    expect(index.get('R1')).toMatchObject({capacity:137,academic:211})
  })
})


afterEach(() => vi.unstubAllGlobals())

describe('标准部署下的教务采集', () => {
  it('仅按资源管理员身份读取 A 的采集任务台账', async () => {
    const data = { items: [], total: 0, page: 1, pageSize: 20 }
    const fetcher = vi.fn().mockResolvedValue(new Response(JSON.stringify({ code: 0, message: 'ok', traceId: 'test', data })))
    vi.stubGlobal('fetch', fetcher)
    await expect(readCollectionTasks(1)).resolves.toEqual(data)
    const [url, options] = fetcher.mock.calls[0]!
    expect(url).toBe('/api/v1/resource/collection-tasks?page=1&pageSize=20')
    expect(new Headers(options.headers).get('X-Demo-Role')).toBe('RESOURCE_ADMIN')
  })

  it('没有本机启动器时不会请求本地教务桥接', async () => {
    const fetcher = vi.fn()
    vi.stubGlobal('fetch', fetcher)
    await expect(readSchool(new Map())).rejects.toThrow('十路联调')
    await expect(collectSchool('3-4')).rejects.toThrow('资源服务')
    expect(fetcher).not.toHaveBeenCalled()
  })
})
