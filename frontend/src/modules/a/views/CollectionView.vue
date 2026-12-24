<script setup lang="ts">
import {computed,onBeforeUnmount,onMounted,ref} from 'vue'
import {hasLauncher,buildingName,dayCN,shortTime} from '@/studio/context'
import {videoBindings} from '../catalog'
import {readCollectionTasks,type CollectionTask,collectSchool,listedText,periods,readSchool,type School} from '../school'
import Glyph from '@/studio/Glyph.vue'

const videos=videoBindings()
const tab=ref<'all'|'bound'>('all')
const building=ref('')
const keyword=ref('')
const buildings=['B1','B2','B3','B4','B5']
const state=ref<School>()
const loading=ref(false)
const pending=ref(false)
const error=ref('')
const selected=ref('3-4')
const physical=computed(()=>state.value?.academicRooms?.filter(r=>!r.online))
const online=computed(()=>state.value?.academicRooms?.filter(r=>r.online)??[])
const shown=computed(()=>{
  const query=keyword.value.trim().toUpperCase().replace(/^博(?=\d)/,'B')
  return (physical.value??[]).filter(r=>(!building.value || building.value===r.building) &&
    (!query || r.room.toUpperCase().includes(query) || buildingName(r.building).includes(query)))
})
const listed=computed(()=>state.value?.rooms.filter(r=>r.listed).length??0)
const total=computed(()=>state.value?.rooms.reduce((s,r)=>s+r.capacity,0)??0)
const outdated=computed(()=>state.value?.date && state.value.date!==dayCN())
let timer:ReturnType<typeof setTimeout>|undefined
let leaving=false
let request=0

const tasks = ref<CollectionTask[]>([])
const taskPage = ref(1)
const taskTotal = ref(0)
let ledgerRequest: AbortController | undefined

async function refreshTasks(page = taskPage.value) {
  ledgerRequest?.abort()
  const controller = new AbortController()
  ledgerRequest = controller
  loading.value = true
  error.value = ''
  try {
    const data = await readCollectionTasks(page, controller.signal)
    if (controller.signal.aborted) return
    tasks.value = data.items
    taskTotal.value = data.total
    taskPage.value = page
  } catch (cause) {
    if (!controller.signal.aborted) {
      error.value = cause instanceof Error ? cause.message : '采集任务暂时无法读取。'
    }
  } finally {
    if (!controller.signal.aborted) loading.value = false
  }
}

async function load(first=false){
  const id=++request
  clearTimeout(timer)
  error.value=''
  loading.value=true
  try {
    const data=first ? await readSchool(videos) : await readSchool(videos,dayCN(),selected.value)
    if(leaving || id!==request) return
    state.value=data
    if(first && data.pair && periods.includes(data.pair))selected.value=data.pair
    pending.value=data.state==='running'
    if(pending.value){
      selected.value=data.target
      timer=setTimeout(()=>load(),2000)
    } else if(data.state==='failed' && selected.value===data.target) error.value='本次查询没有完成。保留上次结果，请检查教务登录后重试。'
  } catch {
    if(id===request){error.value='暂时无法读取教务名单，请刷新重试。';pending.value=false}
  } finally{if(id===request)loading.value=false}
}

async function collect(){
  if(pending.value || loading.value)return
  pending.value=true
  error.value=''
  try {
    await collectSchool(selected.value)
    tab.value='all'
    await load()
  }catch(e){
    pending.value=false
    error.value=e instanceof Error?e.message:'暂时无法开始查询。'
  }
}
function switchPeriod(){
  building.value=''
  keyword.value=''
  void load()
}
onMounted(() => hasLauncher ? load(true) : refreshTasks())
onBeforeUnmount(()=>{leaving=true;ledgerRequest?.abort();clearTimeout(timer)})
</script>
<template>
  <section v-if="!hasLauncher">
    <div class="split topline">
      <div>
        <h1>教务采集</h1>
        <p class="muted sub">采集由资源服务调度。教务会话过期时，请在采集端弹出的学校门户完成登录，再刷新任务。</p>
      </div>
      <button class="btn" :disabled="loading" @click="refreshTasks()">
        <Glyph name="Refresh" :size="15" />刷新任务
      </button>
    </div>
    <p v-if="error" class="alert" role="alert">{{ error }}</p>
    <div class="panel">
      <div class="split heading">
        <h2>采集任务 · {{ taskTotal }}</h2>
        <RouterLink to="/admin/resource/rooms">查看教室开放情况</RouterLink>
      </div>
      <div class="scroll">
        <table aria-label="采集任务">
          <thead>
            <tr><th>日期</th><th>教学楼</th><th>节次</th><th>采集阶段</th><th>任务编号</th></tr>
          </thead>
          <tbody>
            <tr v-for="task in tasks" :key="task.taskId">
              <td>{{ task.targetDate }}</td><td>{{ buildingName(task.buildingId) }}</td>
              <td>{{ task.periodPair }}</td><td>{{ task.stage }}</td><td>{{ task.taskId }}</td>
            </tr>
          </tbody>
        </table>
        <p v-if="loading" class="empty" role="status">正在读取采集任务…</p>
        <p v-else-if="!error && !tasks.length" class="empty">暂无采集任务</p>
      </div>
      <div v-if="taskTotal > 20 || taskPage > 1" class="row heading">
        <button class="btn compact" :disabled="loading || taskPage === 1" @click="refreshTasks(taskPage-1)">上一页</button>
        <span>第 {{ taskPage }} 页</span>
        <button class="btn compact" :disabled="loading || taskPage * 20 >= taskTotal" @click="refreshTasks(taskPage+1)">下一页</button>
      </div>
    </div>
  </section>
  <template v-else>
  <div class="split topline">
    <div><h1>教务采集</h1><p class="muted sub">按节次查看博学一楼至五楼的空闲教室。已绑定 {{ videos.size }} 间视频教室。</p></div>
    <div class="tools">
      <select v-model="selected" aria-label="采集节次" :disabled="pending||loading" @change="switchPeriod">
        <option v-for="p in periods" :key="p" :value="p">今天 · 第 {{p}} 节</option>
      </select>
      <button class="btn query" :disabled="loading||pending" @click="collect">{{pending?'查询中…':'查询教务'}}</button>
      <button class="btn" @click="load()" :disabled="loading||pending"><Glyph name="Refresh" :size="15"/>刷新结果</button>
    </div>
  </div>
  <p v-if="pending" role="status" class="alert">正在查询今天第 {{selected}} 节。若弹出学校门户，请登录并进入教务系统。查询完成后此页自动更新。</p>
  <p v-if="error" class="alert" role="alert">{{error}}</p>
  <div v-if="state" class="panel">
    <div class="split heading">
      <div v-if="state.date"><h2>{{state.date}}　<span>第 {{state.week}} 周 · 第 {{state.pair}} 节</span></h2>
        <div class="muted">{{outdated?'历史记录 · ':''}}采集于 {{shortTime(state.captured)}}（北京时间）</div></div>
      <h2 v-else>今天第 {{selected}} 节<span>　暂无采集记录</span></h2>
      <div class="row stats" v-if="state.date">
        <span v-if="physical">空闲实体教室 <b>{{physical.length}}</b> 间</span>
        <span v-else-if="state.academicCount!=null">教务记录 <b>{{state.academicCount}}</b> 条</span>
        <span>其中已接视频 <b>{{listed}}</b> 间</span>
      </div>
    </div>
    <div class="view-bar">
      <div class="tabs">
        <button :aria-pressed="tab==='all'" @click="tab='all'">全部空闲教室</button>
        <button :aria-pressed="tab==='bound'" @click="tab='bound'">十路对照</button>
      </div>
      <div v-if="tab==='all' && physical" class="tools filters">
        <select v-model="building" aria-label="教学楼">
          <option value="">全部教学楼</option>
          <option v-for="id in buildings" :value="id" :key="id">{{buildingName(id)}} · {{physical.filter(x=>x.building===id).length}}</option>
        </select>
        <input v-model="keyword" type="search" aria-label="搜索教室" placeholder="搜索教室号" />
        <span class="muted counter" aria-live="polite">{{shown.length}} / {{physical.length}} 间</span>
      </div>
      <span v-else-if="tab==='bound'" class="muted">{{ videos.size }} 路视频 · {{total.toLocaleString()}} 个位置</span>
    </div>
    <template v-if="tab==='all'">
      <div v-if="!physical" class="empty">
        <p v-if="pending">正在读取五栋教学楼的教务数据…</p>
        <p v-else-if="state.date">本机只保存了该节次的十路对照。点击「查询教务」获取全部空闲教室。</p>
        <p v-else>点击「查询教务」获取这个节次的空闲教室。</p>
      </div>
      <template v-else>
        <div v-if="online.length" class="note">另有 {{online.length}} 条线上教室记录（{{online.map(x=>x.room).join('、')}}），已从实体教室数中扣除。</div>
        <div class="scroll full" :key="(state.captured??'')+building+keyword">
          <table aria-label="教务空闲教室">
            <thead><tr><th>教学楼</th><th>教室</th><th>教务容量</th><th>视频绑定</th></tr></thead>
            <tbody>
              <tr v-for="row in shown" :key="row.room">
                <td>{{buildingName(row.building)}}</td>
                <td class="id">{{row.room}}</td>
                <td>{{row.academic==null?'—':row.academic+' 座'}}</td>
                <td><span v-if="videos.has(row.room)" class="tag">{{videos.get(row.room)}}</span><span v-else class="muted">未接视频</span></td>
              </tr>
            </tbody>
          </table>
          <div class="empty" v-if="!shown.length">{{physical.length?'没有匹配的教室':'该节次没有空闲实体教室'}}</div>
        </div>
        <p class="muted foot">教务空闲表示该节次可安排使用。实际空座数需查看视频监测结果。</p>
      </template>
    </template>
    <template v-else>
    <div class="scroll">
      <table aria-label="十路对照">
        <thead><tr><th>视频</th><th>教学楼</th><th>教室</th><th>视频布局</th><th>已标定</th><th>教务容量</th><th>本次教务结果</th></tr></thead>
        <tbody>
        <tr v-for="room in state.rooms" :key="room.room">
          <td><span class="tag">{{room.clip}}</span></td>
          <td>{{buildingName(room.room.split('-')[0]!)}}</td>
          <td class="id">{{room.room}}</td><td>{{room.capacity}} 座</td><td>{{room.mapped}} 座</td>
          <td>{{room.academic==null?'—':room.academic+' 座'}}</td>
          <td><span class="chip" :class="{gray:!room.listed}"><i class="dot"/>{{listedText(room)}}</span></td>
        </tr>
        </tbody>
      </table>
    </div>
    <p class="muted foot">监测按实拍布局展示，未标定的位置显示为“未知”。教务查询不改变演示公告。</p>
    </template>
  </div>
  </template>
</template>
<style scoped>
.tools{display:flex;gap:10px;flex-wrap:wrap}.tools select,.tools input{padding:8px 12px;background:white;color:var(--ink);border:1px solid var(--line);border-radius:9px;font-size:14px}
.tools .query{color:white;background:#086654;border-color:#086654}.tools button:disabled{opacity:.6;cursor:wait}
.sub{margin-top:7px}
.heading{padding:21px 26px}
h2{font-size:17px;margin-bottom:5px}h2 span{font-size:15px;font-weight:500}
.heading .row{gap:24px;font-size:13px;color:var(--muted)}
b{font-size:22px;color:var(--teal);padding:0 3px;font-variant-numeric:tabular-nums}
.scroll{overflow:auto}
table{width:100%;white-space:nowrap;border-collapse:collapse;font-size:14px;font-variant-numeric:tabular-nums;text-align:left}
th,td{padding:11px 25px;border-block:1px solid var(--line)}
th{background:#f5f8f7;color:#627371;font-size:13px;font-weight:500}
.id{font-weight:600}
.tag{font-size:13px;color:#176451;font-weight:600}
tbody tr:hover{background:#f7fbfa}
.foot{padding:16px 26px}
@media(max-width:800px){th,td{padding:10px 15px}.heading{padding:16px}.heading .row{gap:10px}.foot{padding:13px 16px}}
.view-bar{display:flex;align-items:center;justify-content:space-between;gap:12px;flex-wrap:wrap;padding:0 26px 14px}
.tabs{display:flex;gap:2px;background:#f0f5f4;border-radius:10px;padding:4px}
.tabs button{background:transparent;border:0;cursor:pointer;border-radius:7px;padding:8px 16px;font:inherit;color:#50615f;font-size:14px}
.tabs button[aria-pressed=true]{background:#fff;color:#086654;box-shadow:0 1px 4px #082d241a;font-weight:650}
.filters{align-items:center}.filters input{width:152px;min-width:0}.counter{font-size:13px;font-variant-numeric:tabular-nums}
.note{font-size:13px;color:#536864;padding:0 26px 14px}
.full{max-height:clamp(310px,calc(100vh - 405px),760px)}
.full th{position:sticky;top:0;z-index:1;box-shadow:0 1px 0 var(--line)}
.empty{padding:48px 22px;text-align:center;color:var(--muted)}
.stats{flex-wrap:wrap}.foot{font-size:13px}
@media(max-width:800px){.view-bar{padding:0 16px 12px}.note{padding:0 16px 12px}.tabs button{padding:8px 11px}.filters input{width:130px}}
</style>
