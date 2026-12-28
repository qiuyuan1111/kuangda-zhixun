import { readDemoRole } from '@/stores/session'
import type { SeatState } from './api'

export interface Channel {
  room: string
  ref: string
  capacity: number
  samples: number
  version: number
  gaps: number
  slow: number
  p95: number | null
  level: 'ok' | 'check' | 'error'
  issues: string[]
  recurring: number
  mapping: number
}

export interface Report {
  total: number
  checked: number
  expected: number
  checkedAt: string
  rooms: Channel[]
  capacity: number
  errors: number
  watch: number
  mappedMissing: number
  restored?: number
  changes?: (Focus & {revision:number; original:SeatState; state:SeatState})[]
  freeGiB: number
}

export interface Focus {
  ref: string
  room: string
  number: number
  mediaMs: number
  position: string
  row: number
  col: number
}

export interface Plan {
  focus?: Focus | null
  source: 'rules' | 'openai' | 'deepseek'
  fallback: boolean
  model: string
  finding: string
  label: string
  advice: string
  options?: string[]
  execution?: string
  hits?: (keyof typeof hitName)[]
}

export interface Seat {
  id: string
  row: number
  col: number
  state: SeatState
  reason: string | null
  canCheck: boolean
  uncertain: number
  region?: boolean
}

export interface Snapshot {
  ref: string
  room: string
  sample: number
  mediaMs: number
  frameSeq: number
  counts: Record<SeatState, number>
  inferenceMs: number
  seats: Seat[]
  causes: {code: string; label: string; action: string; count: number}[]
  timeline: {sample: number; mediaMs: number; unknown: number}[]
}

export const hitName = { PERSON:'检测到人', ITEM:'检测到物品', AMBIGUOUS:'归属不明', NO_HIT:'未命中' }
export const opinion = {
  PERSON:'连续检测到人，建议核实是否有人就座',
  ITEM:'连续检测到物品，建议核实是否为占座',
  INSUFFICIENT:'证据不足，需人工判断',
  CONFLICT:'相邻画面证据不一致，需人工判断',
}
export interface Review {
  manual?: {ticket:string; revision:number}
  confirmed?: SeatState
  proposal?: {ticket:string; revision:number; state:SeatState} | null
  points: {number: number; target: boolean; before: SeatState; mediaMs: number; hit: keyof typeof hitName;
    score: number | null; jpeg: string}[]
  opinion: keyof typeof opinion
}

export const actions = [
  { id: 'patrol', label: '一键巡检', hint: '从十路汇总中选择优先检查项' },
  { id: 'diagnose', label: '异常诊断', hint: '分析当前教室的异常原因' },
  { id: 'review', label: '视觉复核', hint: '比较相邻帧和本机复检结果' },
] as const
export type Switches = Record<typeof actions[number]['id'], boolean>
export interface Startup {
  provider: 'openai' | 'deepseek'
  model: string
  features: Switches
  apiKey?: string
}
export interface Control {
  running: boolean
  provider: Startup['provider'] | 'rules'
  model: string
  features: Switches
  hasKey: boolean
  remaining: number
}
export interface ModelCatalog {
  default: string
  presets: Record<string, string>
  shutdown: Record<string, string>
  retired: string[]
}
export interface Overview {
  survey: Report
  control: Control
  modelCatalog: ModelCatalog
  openaiCatalog: ModelCatalog
  model: string
  indexed: string
}
interface Replies {
  open: Overview
  frame: Snapshot
  diagnose: {plan: Plan; control: Control}
  patrol: {survey: Report; plan: Plan; control: Control}
  review: {review: Review; plan: Plan; control: Control}
  confirm: {survey:Report}
  manual: {survey:Report}
  undo: {survey:Report}
}

export function localAgent(host: string, flag?: string) {
  return host === '127.0.0.1' && flag === 'local'
}

export const enabled = typeof document !== 'undefined' && typeof location !== 'undefined' &&
  localAgent(location.hostname, document.querySelector<HTMLMetaElement>('meta[name="b-monitor-workbench"]')?.content)

export async function requestAgent<K extends keyof Replies>(
  action: K, ref = '', number = 0, position = '', revision = 0, ticket = '', decision?: SeatState,
): Promise<Replies[K]> {
  return send({action, ref, number, position, revision, ticket, decision})
}

export async function configureAgent(settings?: Startup) {
  const result = await send<{control: Control}>(settings ? { ...settings, action: 'start' } : { action: 'stop' })
  return result.control
}

export async function readAgentModels(apiKey: string | undefined, provider: Startup['provider']) {
  const result = await send<{models: string[]}>({ action: 'models', apiKey, provider })
  return result.models
}

export function modelChoices(catalog: ModelCatalog, visible: string[] | null) {
  const presets = Object.keys(catalog.presets)
  const ids = visible ?? presets
  const eligible = ids.filter(id => !catalog.retired.includes(id))
  return [
    { label: '常用模型', ids: presets.filter(id => eligible.includes(id) && !catalog.shutdown[id]) },
    { label: '其他候选', ids: eligible.filter(id => !presets.includes(id) && !catalog.shutdown[id]) },
    { label: '即将停用', ids: eligible.filter(id => catalog.shutdown[id]) },
  ].filter(group => group.ids.length)
}

async function send<T>(payload: object): Promise<T> {
  if (!enabled || readDemoRole() !== 'MONITOR_ADMIN') throw new Error('请从本机监测管理员入口打开助手。')
  const req = await fetch('/local/b-agent', {
    method: 'POST', credentials: 'same-origin', cache: 'no-store',
    headers: {'Content-Type':'application/json', 'X-Demo-Role':readDemoRole()},
    body: JSON.stringify(payload), signal: AbortSignal.timeout(60000),
  })
  const body = await req.json()
  if (!req.ok) throw new Error(body.message || '助手暂时无法读取观测，请重试。')
  return body as T
}

export function reviewQueue(seats: Seat[]) {
  return seats.filter(s=>s.canCheck && (s.reason === 'UNCERTAIN'||s.reason==='REGION_ONLY'))
    .sort((a,b)=>b.uncertain-a.uncertain || a.row-b.row || a.col-b.col)
}

export function position(s: Seat) {
  return '第 ' + s.row + ' 排 · 第 ' + s.col + ' 列'
}

export function exportText(data: Report, plan: Plan) {
  return [
    'B 模块监测巡检记录 · 实拍回放', data.checkedAt,
    '教室 ' + data.total + ' 间，采样 ' + data.checked + '/' + data.expected + '，区域恢复 '+(data.restored??0)+' 座，待补定位 ' + data.mappedMissing + ' 座。',
    '管理员已确认的回放记录 '+(data.changes?.length??0)+' 处。',
    ...(data.changes??[]).map(x=>[x.room,x.number*30+' 秒',x.row+' 排 '+x.col+' 列',x.original+' → '+x.state].join(' ')),
    '巡检按录像时间每 30 秒一个采样点。反复不确定指同一位置至少 3 次识别不确定。',
    '分析方式 ' + (plan.model || '本地规则'), plan.finding, plan.advice,
    '所选检查 '+plan.label, plan.execution ?? '',
    ...(plan.hits?['复检结果 '+plan.hits.map(k=>hitName[k]).join(' / ')]:[]),
    ...(plan.focus ? [plan.focus.room+' 第 '+plan.focus.row+' 排第 '+plan.focus.col+' 列，录像第 '+plan.focus.number*30+' 秒。'] : []),
    ...data.rooms.map(r => [r.ref, r.room, '布局 V'+r.version, r.samples+' 个采样点',
      r.p95 == null ? '未读取' : '推理 P95 '+r.p95+' ms', r.issues.join('，') || '未发现异常'].join('  ')),
  ].join('\n')
}
