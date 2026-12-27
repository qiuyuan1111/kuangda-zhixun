<script setup lang="ts">
import { computed, onUnmounted, ref, watch } from 'vue'
import { ApiError } from '@/api/client'
import { useRoute } from 'vue-router'
import Glyph from '@/studio/Glyph.vue'
import SeatBoard, { type SeatMark } from '@/studio/SeatBoard.vue'
import { buildingName, chinaInput, classroom, hasLauncher, showPictures, clock, videoRooms as roomIds, rooms, shortTime, mediaClock, archiveFor } from '@/studio/context'
import { useSessionStore } from '@/stores/session'
import { getHistory, getReplayAt, getLatest, ROOM_ID, seatLabels, seatSummary, type Frame } from '../api'

const session = useSessionStore()
const localConsole = ['127.0.0.1', 'localhost', '[::1]'].includes(window.location.hostname)
const route=useRoute()
const requestedRoom = typeof route.query.roomId === 'string' ? route.query.roomId.trim() : ''
const current = ref(requestedRoom && (!roomIds.length || roomIds.includes(requestedRoom))
  ? requestedRoom : roomIds[0] ?? ROOM_ID)
const input=ref(current.value)
const query=ref('')
const ids=computed(()=>roomIds.filter(id=> (id+buildingName(id.split('-')[0]!)+(rooms[id]?.clip||'')).toLowerCase().includes(query.value.trim().toLowerCase())))
const room=computed(()=>rooms[current.value])
const selected = ref('')
const history = ref(false)
const useEcs = hasLauncher
const link=ref<'connecting'|'connected'|'offline'>('connecting')
const incoming=ref(0)
const available=ref<string[]>([])
const eligible=ref<string[]|null>(null)
const isClosed=(id:string)=>link.value==='connected' && eligible.value!==null && !eligible.value.includes(id)
const waitingMessage=()=>isClosed(current.value)?'本节未开放，已暂停采样。可查看历史观测。':'等待云端返回这间教室的新画面。'
const statusText=computed(()=>link.value==='offline'?'云端连接中断，正在重试':link.value==='connecting'?'正在连接云端':incoming.value?`云端监测 ${incoming.value}/${roomIds.length}`:'正在等待首轮云端识别')
let updating=false
let customRange=false
let waitingArchive=false
async function connection(){
  if (!useEcs || updating || !session.isMonitorAdmin) return
  updating=true
  try {
    const res=await fetch('/local/status',{cache:'no-store',signal:AbortSignal.timeout(5000)})
    if(!res.ok)throw new Error()
    const info=await res.json()
    const wasReady=available.value.includes(current.value)
    link.value=info.vision??'offline'
    incoming.value=info.active??0
    eligible.value=Array.isArray(info.scope?.eligible) ? info.scope.eligible : null
    available.value=link.value==='connected'?Object.keys(info.latest||{}):[]
    if (history.value && waitingArchive && !loading.value && !document.hidden && info.frames>(classroom.archive?.length ?? 0)) {
      if(!customRange) to.value=chinaInput(Date.now()+1000)
      void load()
    }
    if(!history.value && !loading.value && !document.hidden){
      if(available.value.includes(current.value)){
        if (!wasReady || frame.value?.captureTime!==info.latest[current.value].captureTime) void load(1,true)
      } else if(wasReady || frame.value || isClosed(current.value)) { reset();error.value=waitingMessage() }
    }
  } catch {link.value='offline';incoming.value=0;available.value=[]}
  finally {updating=false}
}
const frame = ref<Frame | null>(null)
const loading = ref(false)
const error = ref('')
const now = ref(Date.now())
const page = ref(1)
const total = ref(0)
const from = ref('')
const to = ref('')
let request: AbortController | undefined

const summary = computed(() =>
  frame.value ? seatSummary(frame.value, history.value, now.value) : null,
)

const marks=computed<SeatMark[]>(()=>{
  const seats=summary.value?.seats??[]
  const codes={AVAILABLE:'free',OCCUPIED:'used',RESERVED_BY_ITEM:'bag',UNKNOWN:'lost'} as const
  const width=Math.ceil(Math.sqrt(seats.length*1.3))
  const grid=room.value?.grid.length===seats.length ? room.value.grid : undefined
  return seats.map((s,i)=>{
    const [y,x]=grid?.[i] || [Math.floor(i/width),i%width]
    return {key:s.posId,x,y,state:codes[s.status],label:s.posId+' · '+seatLabels[s.status]}
  })
})
const chosen=computed(()=>marks.value.find(s=>s.key===selected.value))
const label = computed(() => {
  const source = frame.value?.source
  if (source === 'LIVE') return '实时监测'
  if (source === 'REPLAY') return '历史回放'
  return useEcs ? '实拍推理 · 联调' : '模拟序列'
})

// 日期输入和展示均为北京时间，与浏览器所在时区无关。
function localTime(ms: number) {
  return new Date(ms + 8 * 3600_000).toISOString().slice(0, 19)
}

function withZone(value: string) {
  return value.length === 16 ? value + ':00+08:00' : value + '+08:00'
}

function explain(cause: unknown) {
  if (cause instanceof ApiError) {
    const messages: Record<number, string> = {
      40101: '身份验证失败，请检查登录状态。',
      40301: '没有该教室或所选时段的查询权限。',
      40302: '教室当前未开放，可切换到历史记录。',
      40401: '未找到该教室的监测快照。',
      50301: '暂时无法核实教室或座位信息，请稍后重试。',
    }
    const reason = messages[cause.code] ?? cause.message
    return cause.traceId ? `${reason}（请求编号 ${cause.traceId}）` : reason
  }
  return cause instanceof Error ? cause.message : '查询失败，请稍后重试。'
}

function reset() {
  waitingArchive=false
  request?.abort()
  error.value = ''
  loading.value = false
  frame.value = null
  selected.value = ''
  total.value = 0
  page.value = 1
}

async function load(target = 1, background = false) {
  if (!session.isMonitorAdmin) return
  request?.abort()
  const controller = new AbortController()
  const { signal } = controller
  request = controller
  error.value = ''
  loading.value = true
  if (!background) frame.value = null
  page.value = target
  try {
    if (history.value) {
      const start=Date.parse(withZone(from.value)), end=Date.parse(withZone(to.value))
      if (!(start<end)) throw new Error('结束时间应晚于开始时间。')
      // Standard deployments page IF-B-03 directly. Only the launcher has a media-time index.
      if (!useEcs) {
        const result = await getHistory(
          { from: withZone(from.value), to: withZone(to.value), page: target },
          signal,
          current.value,
        )
        if (signal.aborted) return
        frame.value = result.frame
        total.value = result.total
        if (!result.frame) error.value = '该时间段没有观测记录，请修改起止时间。'
        return
      }
      const all=await archiveFor(current.value, signal)
      if (signal.aborted) return
      waitingArchive=useEcs && all.length===0
      const list=all.filter(p=>Date.parse(p.at)>=start && Date.parse(p.at)<end)
      const point=list[target-1]
      const result=point ? await getReplayAt(current.value,point.at,signal) : null
      if (signal.aborted) return
      frame.value=result
      total.value=list.length
      if (!result) error.value = waitingArchive
        ? (link.value==='offline' ? '等待云端连接后生成历史观测。' : '正在生成这间教室的历史观测，完成后会自动显示。')
        : '该时间段没有观测记录，请修改起止时间。'
    } else {
      if (useEcs){
        await connection()
        if (signal.aborted) return
        if (!available.value.includes(current.value)) {
          frame.value=null
          error.value=waitingMessage()
          return
        }
      }
      const latest = await getLatest(signal, current.value)
      if (signal.aborted) return
      now.value = Date.now()
      frame.value = latest
    }
  } catch (cause) {
    if (!signal.aborted) {
      error.value = useEcs && !history.value && cause instanceof ApiError && [40401,50301].includes(cause.code)
        ? '这间教室还没有可用的云端采样。连接恢复后会自动更新。' : explain(cause)
      frame.value = null
      total.value = 0
    }
  } finally {
    if (!signal.aborted) loading.value = false
  }
}

watch([() => session.isMonitorAdmin, history], ([allowed, past]) => {
  const capture = frame.value?.captureTime
  reset()
  if (!allowed) return
  if (past) {
    customRange=false
    const end = capture ? Date.parse(capture) : Date.now()
    from.value = classroom.start ? chinaInput(classroom.start) : localTime(end - 10 * 60_000)
    to.value = useEcs ? chinaInput(Date.now()+1000) : (classroom.end ? chinaInput(classroom.end) : localTime(end + 1000))
  }
  void load()
}, { immediate: true })

function switchTo(id: string, past = history.value) {
  if (!id) return
  current.value = id
  if (useEcs && past && !customRange) to.value=chinaInput(Date.now()+1000)
  if (history.value !== past) {
    history.value = past
  } else {
    reset()
    void load()
  }
}
function rangeEdited() {
  customRange=true
  reset()
  error.value = '时间范围已更改，点击查询加载记录。'
}
function restore() {
  customRange=false
  from.value = chinaInput(classroom.start || Date.now() - 10 * 60_000)
  to.value = chinaInput(useEcs ? Date.now()+1000 : (classroom.end || Date.now() + 1000))
  void load()
}
const still=ref('')
const clip=ref('')
const pictureStatus=ref('')
watch([() => frame.value?.captureTime, () => frame.value?.roomId], async ([at], _, clean) => {
  if (!at || !frame.value || !showPictures) return
  const ctl=new AbortController()
  let objectUrl=''
  clean(()=>{ctl.abort();if(objectUrl) URL.revokeObjectURL(objectUrl);still.value='';clip.value=''})
  pictureStatus.value='正在读取采样画面…'
  try {
    const resp=await fetch('/local/still?'+new URLSearchParams({room:frame.value.roomId,at}),{
      headers:{'X-Demo-Role':'MONITOR_ADMIN'},signal:ctl.signal,
    })
    if(!resp.ok || !resp.headers.get('Content-Type')?.includes('image/jpeg')) throw new Error()
    const blob=await resp.blob()
    if(ctl.signal.aborted)return
    if(useEcs && resp.headers.get('X-Compute')!=='ECS') throw new Error()
    clip.value=(useEcs?'云端 · ':'')+resp.headers.get('X-Clip')+' · '+mediaClock(Number(resp.headers.get('X-Media-Ms')))
    still.value=objectUrl=URL.createObjectURL(blob)
  } catch {if(!ctl.signal.aborted)pictureStatus.value='暂无对应的采样画面'}
})
const ping = useEcs ? window.setInterval(() => { if (!document.hidden) void connection() }, 5000) : undefined
let last = Math.floor(Date.now() / 30000)
const timer = window.setInterval(() => {
  if (!history.value && frame.value) now.value = Date.now()
  const n = Math.floor(Date.now() / 30000)
  if (!useEcs && !history.value && !loading.value && !document.hidden && n !== last) {
    last = n
    void load(1, true)
  }
}, 1000)

onUnmounted(() => {
  request?.abort()
  window.clearInterval(timer)
  window.clearInterval(ping)
})
</script>
<template>
  <div class="split topline">
    <div><h1>座位监测</h1><p class="muted caption">{{roomIds.length ? '固定监测 '+roomIds.length+' 间教室 · '+roomIds.reduce((sum,r)=>sum+rooms[r]!.capacity,0).toLocaleString()+' 个座位 · ':''}}每 30 秒采样<span class="cloud-state" v-if="useEcs" :class="{lost:link!=='connected'}"> · {{ statusText }}</span></p></div>
    <a v-if="localConsole && session.isMonitorAdmin" class="btn" href="http://127.0.0.1:5408/admin/monitor/agent#setup" target="_blank" rel="noopener noreferrer">
      <Glyph name="Setting" :size="16"/>启动监测助手
    </a>
    <div class="seg">
      <button :class="{selected:!history}" @click="switchTo(current,false)"><Glyph name="Monitor" :size="16"/>最新状态</button>
      <button :class="{selected:history}" @click="switchTo(current,true)"><Glyph name="Clock" :size="16"/>历史观测</button>
    </div>
  </div>
  <div class="monitor">
    <aside class="panel inventory" v-if="roomIds.length">
      <label class="search"><Glyph name="Search" :size="16"/><input v-model="query" placeholder="搜索教室或视频编号" class="finder" aria-label="搜索教室"/></label>
      <div class="room-list" aria-label="监测教室列表">
        <button v-for="id in ids" :key="id" :class="{active:id===current}" :aria-pressed="id===current" @click="switchTo(id)">
          <div><b>{{id}}</b><small>{{rooms[id]?.clip || rooms[id]?.camera}} · {{rooms[id]?.capacity}} 座<span v-if="isClosed(id)"> · 本节未开放</span></small></div>
          <Glyph v-if="current===id" name="ArrowRight" :size="16"/>
        </button>
        <p v-if="!ids.length" class="blank">没有匹配的教室</p>
      </div>
    </aside>
    <aside v-else class="panel padded"><form class="stack" @submit.prevent="switchTo(input.trim())">教室编号<input v-model="input" required maxlength="64"><button class="btn">查询教室</button></form></aside>
    <section class="panel mainpanel">
      <div class="split">
        <div class="row">
          <h2>{{current}}</h2>
          <span class="chip" v-if="frame" :class="{warm:history,gray:summary?.expired}"><i class="dot"/>{{summary?.expired?'数据已过期':label}}</span>
          <span class="muted" v-if="frame">{{frame.seats.length}} 座</span>
        </div>
        <button class="btn compact" :disabled="loading" @click="load(page)"><Glyph name="Refresh" :size="16"/>刷新</button>
      </div>
      <form class="range" v-if="history" @submit.prevent="load()">
        <input aria-label="起始时间" required type="datetime-local" v-model="from" step="1" @input="rangeEdited"><span>至</span>
        <input aria-label="截止时间" type="datetime-local" required step="1" v-model="to" @input="rangeEdited">
        <button class="btn primary compact">查询</button><button class="btn compact" type="button" @click="restore">重置</button>
      </form>
      <div class="blank" v-if="(loading && !frame) || error"><Glyph :name="loading?'Timer':'Warning'" :size="24"/>{{loading?'查询中…':error}}</div>
      <template v-if="frame && summary">
        <div class="details">
          <span>机位 <b>{{frame.cameraId}}</b></span><span>{{history && useEcs ? '服务器取帧时间' : '采集时间'}} <b>{{shortTime(frame.captureTime)}}</b></span>
          <span v-if="history">来源 <b>{{frame.source}}</b></span><span>模型 <b>{{frame.modelVersion}}</b></span><span>布局 <b>v{{frame.layoutVersion}}</b></span>
        </div>
        <div class="split timeline" v-if="history">
          <button class="btn compact" :disabled="page<=1" @click="load(page-1)">上一帧</button>
          <input type="range" min="1" :max="total" :value="page" aria-label="选择观测帧" @change="load(Number(($event.target as HTMLInputElement).value))"/>
          <b>{{page}} / {{total}}</b>
          <button class="btn compact" :disabled="page>=total" @click="load(page+1)">下一帧</button>
        </div>
        <div class="paired" :class="{single:!showPictures}">
          <figure v-if="showPictures">
            <figcaption><strong>采样画面</strong><span class="muted">{{clip}}</span></figcaption>
            <div class="picture">
              <a v-if="still" :href="still" target="_blank" rel="noopener noreferrer" title="放大查看"><img :src="still" :alt="current+' 采样画面'"/></a>
              <span v-else>{{pictureStatus}}</span>
            </div>
          </figure>
          <section class="mapbox">
          <SeatBoard :key="current" :flat="!room || room.grid.length!==frame.seats.length" :points="marks" interactive :selected="selected" @choose="selected=$event"/>
          </section>
        </div>
        <div class="split foot">
          <span>{{ chosen?.label || (room?.grid.length === frame.seats.length ? '点选座位查看状态' : '按接口顺序排列，点选查看状态') }}</span>
          <span v-if="!history">发布于 {{clock(frame.publishTime)}} · {{frame.source}}</span>
          <RouterLink v-if="history && frame.source==='REPLAY'" :to="{path:'/admin/seatmap/replay',query:{roomId:current,at:frame.captureTime}}">查看该时刻座位图 →</RouterLink>
        </div>
      </template>
    </section>
  </div>
</template>
<style scoped>
.cloud-state { color: #137858; font-weight: 600 }
.cloud-state.lost { color: #a3540d }
.paired.single{grid-template-columns:1fr;max-width:740px;margin:auto}
.paired{display:grid;grid-template-columns:minmax(0,1fr) minmax(0,1.04fr);gap:22px}
.paired figure{margin:0;min-width:0}
.paired figcaption{display:flex;justify-content:space-between;align-items:center;min-height:32px;font-size:14px;margin-bottom:12px;font-variant-numeric:tabular-nums}
.paired .picture{border-radius:12px;overflow:hidden;background:#eef5f2;color:var(--muted);display:grid;place-items:center;aspect-ratio:16/9}
.paired a,.paired img{width:100%;height:100%;display:block;object-fit:contain}
.paired a{cursor:zoom-in}
.mapbox{min-width:0}
.mapbox :deep(.stats){gap:5px;margin-bottom:12px;min-height:32px}
.mapbox :deep(.stat){font-size:12px;gap:4px;padding:3px}
.mapbox :deep(.stat b){font-size:15px}
@media(max-width:1120px){.paired{grid-template-columns:1fr}.paired figure{width:100%;max-width:710px;margin:auto}}

.monitor{display:grid;grid-template-columns:222px minmax(0,1fr);gap:20px;align-items:start}
.caption{margin-top:5px}.inventory{padding:12px}.search{display:flex;align-items:center;gap:8px;background:#f2f6f4;padding:9px 10px;border-radius:9px;color:#61756d;margin-bottom:12px}
.finder{border:none;background:transparent;outline:0;min-width:0;width:100%}
.room-list{display:grid;gap:3px}.room-list button{background:white;text-align:left;padding:8px 12px;border-radius:10px;display:flex;align-items:center;justify-content:space-between}
.room-list button:hover{background:#f5f9f7}.room-list button.active{background:#ddf2e9;color:#016654}
.room-list b{font-size:15px;letter-spacing:.3px}.room-list small{display:block;color:#667b75;font-size:12px}
.mainpanel{padding:24px 27px;min-width:0}.mainpanel h2{font-size:23px}
.details,.foot{display:flex;flex-wrap:wrap;color:var(--muted);gap:8px 22px;font-size:13px}
.details{margin:14px 0 17px;border-bottom:1px solid var(--line);padding-bottom:17px}
.details b{color:#334f49;margin-left:3px;font-weight:550}
.foot{margin-top:14px}.range,.timeline{display:flex;align-items:center;flex-wrap:wrap;gap:10px;margin:14px 0}
.range input{padding:7px 9px;font-size:13px}.timeline input{flex:1;width:100px;border:none;accent-color:var(--teal);padding:0}
@media(min-width:861px) and (max-height:845px){.room-list button{padding:5px 11px}.room-list b{font-size:14px}.room-list{gap:2px}.inventory{padding:11px}.mainpanel{padding:15px 22px}.details{margin:11px 0;padding-bottom:11px}}
@media(min-width:861px) and (max-height:760px){.room-list button div{display:flex;align-items:baseline;justify-content:space-between;gap:9px;flex:1}.room-list button{padding:10px 9px;gap:4px}.room-list small{font-size:11px}.room-list button svg{display:none}}
@media(max-width:860px){.monitor{grid-template-columns:1fr;gap:12px}.inventory{min-width:0;padding:9px}.room-list{display:flex;overflow-x:auto}.room-list button{white-space:nowrap;gap:6px;padding:8px 12px}.search{display:none}.mainpanel{padding:16px}.range span{display:none}.details{font-size:12px;gap:5px 12px}.timeline{gap:5px}.timeline .btn{padding:5px 9px}}
</style>
