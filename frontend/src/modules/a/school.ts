import { apiGet, apiRequest, createIdempotencyKey } from '@/api/client'
import { hasLauncher } from '@/studio/context'
import type { RoomEligibilityItem } from './api'
import type { CollectionScope } from './noticeRules'

export type Entry = {
  room: string
  clip: string
  capacity: number
  mapped: number
  listed: boolean | null
  academic: number | null
}
export type Venue = {
  room: string
  building: string
  academic: number | null
  online: boolean
}
export type School = {
  academicRooms?: Venue[] | null
  academicCount?: number | null
  date: string | null
  week: number | null
  pair: string | null
  captured: string | null
  rooms: Entry[]
  state: 'idle' | 'running' | 'failed' | 'complete'
  target: string
}
export const periods = ['1-2','3-4','5-6','7-8','9-10']
export function pairFor(slot: string) {
  if (!/^S(?:[1-9]|1[0-2])$/.test(slot)) return undefined
  return periods[Math.floor((Number(slot.slice(1))-1)/2)]
}

export function fixedRoster(rows: RoomEligibilityItem[], videos: Map<string, string>) {
  return videos.size ? rows.filter(row => videos.has(row.roomId)) : rows
}
export function schoolIndex(info: School | undefined, date: string, slot: string) {
  if (!info || !info.date || info.date !== date || info.pair !== pairFor(slot)) return new Map<string, Entry>()
  return new Map(info.rooms.map(item => [item.room,item] as const))
}
export function listedText(entry?: Entry) {
  return entry?.listed == null ? '未采集' : entry.listed ? '空闲名单内' : '未列入名单'
}
export type CollectionTask = {
  taskId: string
  roundId?: string
  targetDate: string
  buildingId: string
  periodPair: string
  stage: string
  uploadIdempotencyKey?: string | null
  fallbackStrategy?: string | null
}

export interface CollectionTaskFilter {
  page: number
  pageSize?: number
  roundId?: string
  date?: string
  stage?: string
}

export interface RegisterCollectionTaskRequest {
  taskId: string
  roundId: string
  triggerMode: 'SCHEDULED' | 'MANUAL_TRIGGER' | 'MANUAL_UPLOAD'
  sourceType: 'ACADEMIC_EXCEL' | 'WECHAT_IMAGE'
  targetDate: string
  scope: CollectionScope
  scheduledAt: string
}

export interface ReportCollectionTaskStageRequest {
  stage:
    | 'REGISTERED'
    | 'FETCHING'
    | 'FETCH_RETRYING'
    | 'FETCH_FAILED'
    | 'UPLOADING'
    | 'UPLOAD_FAILED'
    | 'UPLOADED'
    | 'PARSED'
  fetchAttemptCount?: number
  uploadAttemptCount?: number
  expectedRowCount?: number
  uploadIdempotencyKey?: string
  errorCode?: string
  errorMessage?: string
}

export const COLLECTION_STAGE_OPTIONS: Array<{ value: string; label: string }> = [
  { value: 'REGISTERED', label: '已登记（REGISTERED）' },
  { value: 'FETCHING', label: '抓取中（FETCHING）' },
  { value: 'FETCH_RETRYING', label: '抓取重试（FETCH_RETRYING）' },
  { value: 'FETCH_FAILED', label: '抓取失败（FETCH_FAILED）' },
  { value: 'UPLOADING', label: '上传中（UPLOADING）' },
  { value: 'UPLOAD_FAILED', label: '上传失败（UPLOAD_FAILED）' },
  { value: 'UPLOADED', label: '已上传（UPLOADED）' },
  { value: 'PARSED', label: '已解析（PARSED）' },
]

/** A-API-19：按轮次、日期或阶段分页查询采集任务台账。 */
export async function readCollectionTasks(
  pageOrFilter: number | CollectionTaskFilter,
  signal?: AbortSignal,
) {
  const filter: CollectionTaskFilter =
    typeof pageOrFilter === 'number' ? { page: pageOrFilter } : pageOrFilter
  const pageSize = filter.pageSize ?? 20
  const params = new URLSearchParams({
    page: String(filter.page),
    pageSize: String(pageSize),
  })
  if (filter.roundId?.trim()) params.set('roundId', filter.roundId.trim())
  if (filter.date?.trim()) params.set('date', filter.date.trim())
  if (filter.stage?.trim()) params.set('stage', filter.stage.trim())
  const { data } = await apiGet<{ items: CollectionTask[]; total: number; page: number }>(
    '/api/v1/resource/collection-tasks?' + params,
    { role: 'RESOURCE_ADMIN', signal },
  )
  if (!Array.isArray(data?.items) || data.page !== filter.page || !Number.isInteger(data.total)) {
    throw new Error('采集任务列表格式异常，请刷新。')
  }
  return data
}

/** A-API-17：在筛选查询教务系统前登记采集任务（带 Idempotency-Key）。 */
export function registerCollectionTask(
  body: RegisterCollectionTaskRequest,
  signal?: AbortSignal,
) {
  return apiRequest<{ taskId: string; stage: string; createdAt: string }>(
    '/api/v1/resource/collection-tasks',
    {
      method: 'POST',
      body,
      role: 'RESOURCE_ADMIN',
      idempotencyKey: createIdempotencyKey(`reg-task-${body.taskId}`),
      signal,
    },
  )
}

/** A-API-18：上报采集任务双阶段状态并按需触发失败兜底。 */
export function reportCollectionTaskStage(
  taskId: string,
  body: ReportCollectionTaskStageRequest,
  signal?: AbortSignal,
) {
  const payload: ReportCollectionTaskStageRequest = { stage: body.stage }
  if (body.fetchAttemptCount !== undefined) payload.fetchAttemptCount = body.fetchAttemptCount
  if (body.uploadAttemptCount !== undefined) payload.uploadAttemptCount = body.uploadAttemptCount
  if (body.expectedRowCount !== undefined) payload.expectedRowCount = body.expectedRowCount
  if (body.uploadIdempotencyKey?.trim()) {
    payload.uploadIdempotencyKey = body.uploadIdempotencyKey.trim()
  }
  if (body.errorCode?.trim()) payload.errorCode = body.errorCode.trim()
  if (body.errorMessage?.trim()) payload.errorMessage = body.errorMessage.trim()
  return apiRequest<{
    taskId: string
    stage: string
    fallbackStrategy: string | null
    fallbackHandled: boolean
  }>(`/api/v1/resource/collection-tasks/${encodeURIComponent(taskId)}/stage`, {
    method: 'PATCH',
    body: payload,
    role: 'RESOURCE_ADMIN',
    idempotencyKey: createIdempotencyKey(`task-stage-${taskId}-${body.stage}`),
    signal,
  })
}

// Only the loopback demo has the school portal helper. The deployed collector owns its session.
const headers = { 'X-Demo-Role':'RESOURCE_ADMIN' }
export async function readSchool(videos: Map<string,string>, date?: string, pair?: string, signal?: AbortSignal): Promise<School> {
  if (!hasLauncher) throw new Error('需从十路联调入口查询教务对照。')
  const query = date && pair ? '?' + new URLSearchParams({date,pair}).toString() : ''
  const response = await fetch('/local/school'+query,{headers,signal,cache:'no-store'})
  if (!response.ok) throw new Error('教务数据暂时不可用。')
  const data:School = await response.json()
  if (!videos.size || data.rooms.length !== videos.size || new Set(data.rooms.map(r=>r.room)).size !== videos.size ||
      data.rooms.some(r=>videos.get(r.room)!==r.clip)) throw new Error('教务列表与视频绑定不一致，请核对教室编号。')
  return data
}
export async function collectSchool(pair:string) {
  if (!hasLauncher) throw new Error('采集由资源服务调度。')
  if(!periods.includes(pair)) throw new Error('请选择支持的节次。')
  const response=await fetch('/local/school',{
    method:'POST',
    headers:{...headers,'Content-Type':'application/json','X-Collection':'school-ten'},
    body:JSON.stringify({pair})
  })
  if (!response.ok) {
    const result=await response.json().catch(()=>null)
    throw new Error(result?.message ?? '未能启动查询，请稍后重试。')
  }
}
