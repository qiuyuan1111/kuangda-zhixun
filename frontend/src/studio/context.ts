type Room = { clip?: string; capacity: number; camera: string; grid: [number, number][] }
export type ArchivePoint = {ref:string;room:string;at:string;media:number;n:number}
type Config = { pictures?:boolean;visionMode?:'ecs';archive:ArchivePoint[];active:string[];slot:string;businessDate:string; rooms: Record<string, Room>; start: string; end: string }
// Only the loopback launcher annotates index.html. A normal Vite or gateway deployment
// uses the /api/v1 contracts and has no access to private frames or the local collector.
export function launcherConfig(host: string, json: string | null): Partial<Config> {
  if (!['localhost', '127.0.0.1', '[::1]'].includes(host) || !json) return {}
  try {
    const cfg = JSON.parse(json) as Config
    if (cfg?.visionMode !== 'ecs' || !Array.isArray(cfg.archive) || !cfg.rooms) return {}
    if (!Object.values(cfg.rooms).some(r => r.camera && r.clip && Array.isArray(r.grid))) return {}
    return cfg
  } catch {
    return {}
  }
}

export const classroom = launcherConfig(
  typeof location === 'undefined' ? '' : location.hostname,
  typeof document === 'undefined' ? null : document.getElementById?.('classroom')?.textContent ?? null,
)
export const hasLauncher = classroom.visionMode === 'ecs'
export const showPictures = hasLauncher && classroom.pictures !== false
export const rooms = classroom.rooms ?? {}
export const roomIds = Object.keys(rooms).sort()
const names: Record<string, string> = { B1: '博学一楼', B5: '博学五楼', B2: '博学二楼', B3: '博学三楼', B4: '博学四楼' }
export const buildingName = (key: string) => names[key] || key
export const dayCN = (value: number | string = Date.now()) =>
  new Date(+new Date(value) + 8 * 3600_000).toISOString().slice(0, 10)
export const chinaInput = (value: number | string) =>
  new Date(+new Date(value) + 8 * 3600_000).toISOString().slice(0, 19)
export const clock = (value?: string | null) => value && Number.isFinite(Date.parse(value)) ? chinaInput(value).slice(11) : '暂无'
export const shortTime = (value?: string | null) => value && Number.isFinite(Date.parse(value)) ? chinaInput(value).slice(5).replace('T', ' ') : '暂无'
export const slotText = (value: string) => '第 ' + value.slice(1) + ' 节'
export const slots = Array.from({ length: 12 }, (_, i) => 'S' + (i + 1))


export const videoRooms = roomIds.filter(id => Boolean(rooms[id]?.camera))
export const mediaClock = (ms:number) => [Math.floor(ms/60000), Math.floor(ms/1000)%60].map(n=>String(n).padStart(2,'0')).join(':')
export async function archiveFor(roomId:string,signal?:AbortSignal) {
  if (!hasLauncher) return []
  if (classroom.archive && classroom.archive.length < videoRooms.length*20) {
    const response=await fetch('/local/archive',{signal})
    if (!response.ok) throw new Error('读取回放索引失败，请稍后刷新。')
    const points: ArchivePoint[] = await response.json()
    if (!Array.isArray(points)) throw new Error('回放索引格式异常。')
    classroom.archive = points
  }
  return (classroom.archive??[]).filter(x=>x.room===roomId).sort((a,b)=>a.ref.localeCompare(b.ref)||a.media-b.media)
}
