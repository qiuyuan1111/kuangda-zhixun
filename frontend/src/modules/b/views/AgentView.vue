<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import Glyph from '@/studio/Glyph.vue'
import { mediaClock } from '@/studio/context'
import { seatLabels, type SeatState } from '../api'
import {
  actions, configureAgent, type Control, requestAgent, reviewQueue, position,
  type Overview, type Plan, type Channel, type Snapshot, type Review, type Focus,
} from '../agent'
import AgentSettings from './AgentSettings.vue'
import AgentDialog from './AgentDialog.vue'

const info = ref<Overview>()
const setup = ref(false)
const control = computed(() => info.value?.control)
function updateControl(state: Control) {
  if (info.value) info.value.control = state
}
function appliedSettings(state: Control) {
  updateControl(state)
  error.value = ''
  setup.value = false
  notice.value = state.provider === 'rules' ? '已启用本机规则，未连接模型。' : '助手已启动，配置已生效。'
}
function stop() {
  void run('正在停止助手', async () => {
    updateControl(await configureAgent())
    notice.value = '已停止助手并清除会话密钥。仍可使用本机规则和人工复核。'
  })
}
const channel = ref<Channel>()
const detail = ref<Snapshot>()
const selected = ref('')
const query = ref('')
const busy = ref('')
const error = ref('')
const sheet = ref<'patrol'|'review'|'diagnose'>()
const plan = ref<Plan>()
const result = ref<Review>()
const report = computed(()=>info.value?.survey)
const applied = computed(()=>report.value?.changes?.find(s=>s.ref===channel.value?.ref &&
  s.number===detail.value?.sample && s.position===selected.value))
const notice=ref('')
const filtered = computed(()=>report.value?.rooms.filter(c=>
  (c.room+c.ref).toLowerCase().includes(query.value.trim().toLowerCase())) ?? [])
const seat = computed(()=>detail.value?.seats.find(x=>x.id===selected.value))
const queue = computed(()=>reviewQueue(detail.value?.seats ?? []))
const cause = computed(()=>detail.value?.causes.find(c=>c.code===seat.value?.reason))
const xCount = computed(()=>Math.max(1,...(detail.value?.seats.map(s=>s.col) ?? [])))
const stateKeys = Object.keys(seatLabels) as SeatState[]
const expected = computed(()=>report.value?.rooms.filter(c=>!c.gaps && !c.issues.some(s=>s.includes('乱序'))).length)
const recurring = computed(()=>report.value?.rooms.reduce((n,c)=>n+c.recurring,0))
const maxBar = computed(()=>Math.max(1,...(detail.value?.timeline.map(f=>f.unknown) ?? [])))
function advance() {
  const at=queue.value.findIndex(s=>s.id===selected.value)
  selected.value = queue.value[(at+1)%queue.value.length]?.id ?? ''
}

async function run(message: string, task: ()=>Promise<void>) {
  if (busy.value) return
  busy.value=message
  error.value=''
  notice.value=''
  try { await task() }
  catch (e) {
    error.value = e instanceof Error && e.message !== 'Failed to fetch' ? e.message : '助手连接中断，请检查本机服务。'
  } finally { busy.value='' }
}

async function loadFrame(room: Channel, number: number) {
  const frame = room.samples ? await requestAgent('frame',room.ref,number) : undefined
  if (frame && (frame.room!==room.room || frame.ref!==room.ref || frame.sample!==number)) {
    throw new Error('教室与采样记录不一致，请重新巡检。')
  }
  const keep=channel.value?.ref===room.ref ? selected.value : ''
  channel.value=room
  detail.value=frame
  selected.value=frame?.seats.find(s=>s.id===keep)?.id ?? queue.value[0]?.id ?? frame?.seats[0]?.id ?? ''
}
function openRoom(room: Channel, number = Math.max(0,room.samples-1)) {
  void run('正在读取观测',()=>loadFrame(room,number))
}
function open() {
  void run('正在读取十路观测', async()=>{
    info.value=await requestAgent('open')
    const first=info.value.survey.rooms.find(c=>c.samples) ?? info.value.survey.rooms[0]
    if(first) await loadFrame(first,Math.max(0,first.samples-1))
    if (window.location.hash === '#setup') {
      window.history.replaceState(window.history.state, '', window.location.pathname)
      setup.value = true
    }
  })
}
function inspect() {
  void run('正在核对录像、选择检查项并验证证据',async()=>{
    const data=await requestAgent('patrol')
    updateControl(data.control)
    if(info.value) info.value.survey=data.survey
    plan.value=data.plan
    sheet.value='patrol'
  })
}
function diagnose() {
  const frame=detail.value
  if (!frame) return
  void run('正在分析观测原因',async()=>{
    const data=await requestAgent('diagnose',frame.ref,frame.sample)
    updateControl(data.control)
    plan.value=data.plan
    sheet.value='diagnose'
  })
}
function review() {
  const frame=detail.value, target=seat.value
  if (!frame || !target?.canCheck) return
  void run('正在放大局部画面并重新检测',async()=>{
    const data=await requestAgent('review',frame.ref,frame.sample,target.id)
    updateControl(data.control)
    plan.value=data.plan
    result.value=data.review
    sheet.value='review'
  })
}
function close() {
  sheet.value=undefined
  result.value=undefined
  plan.value=undefined
}
function correct(undo=false, decision?:SeatState) {
  const frame=detail.value, target=seat.value, proposal=decision?result.value?.manual:result.value?.proposal
  const revision=undo ? applied.value?.revision : proposal?.revision
  if (!frame || !target || revision==null || !channel.value) return
  const current=channel.value
  close()
  void run('正在更新回放记录',async()=>{
    const data=await requestAgent(undo?'undo':decision?'manual':'confirm',frame.ref,frame.sample,target.id,
      revision,undo?'':proposal!.ticket,decision)
    if(info.value) info.value.survey=data.survey
    await loadFrame(data.survey.rooms.find(c=>c.ref===frame.ref)??current,frame.sample)
    notice.value=(undo?'已恢复原判':target.state===seat.value!.state?'已确认原判':'已确认纠错')+' · '+frame.room+' · '+mediaClock(frame.mediaMs)+
      ' · '+position(target)+'　'+seatLabels[target.state]+' → '+seatLabels[seat.value!.state]
  })
}
function jump(room: Channel) {
  close()
  query.value=''
  openRoom(room)
}
function locate(target: Focus, inspectNow=false) {
  const room = report.value?.rooms.find(r=>r.ref===target.ref && r.room===target.room)
  if (!room) return
  close()
  query.value=''
  void run('正在定位异常座位',async()=>{
    await loadFrame(room,target.number)
    const match=detail.value?.seats.find(s=>s.id===target.position && s.row===target.row && s.col===target.col)
    if (!match) throw new Error('座位映射已变更，请重新读取。')
    selected.value=match.id
    if(inspectNow && match.canCheck){
      busy.value='正在打开局部画面供人工确认'
      const data=await requestAgent('review',room.ref,target.number,match.id)
      updateControl(data.control)
      plan.value=data.plan
      result.value=data.review
      sheet.value='review'
    }
  })
}
function focusReason(code: string) {
  close()
  selected.value = (code==='UNCERTAIN' ? queue.value[0] : detail.value?.seats.find(s=>s.reason===code))?.id ?? ''
}
onMounted(open)
</script>

<template>
  <section class="workbench" :aria-busy="!!busy">
    <div class="heading flex">
      <div>
        <div class="title"><h1>智能监测助手</h1><span class="tag">实拍回放</span></div>
        <p v-if="info" class="muted">每 30 秒一个采样点 · {{info.model}}</p>
      </div>
      <div v-if="control" class="launch">
        <button v-if="control.running" class="btn" :disabled="!!busy" @click="stop">停止助手</button>
        <button class="btn" :class="{primary:!control.running}" :disabled="!!busy" @click="setup=true">
          <Glyph :name="control.running ? 'Setting' : 'Switch'"/>{{control.running ? '启动配置' : '启动助手'}}
        </button>
        <button class="btn" :class="{primary:control.running}" :disabled="!!busy" @click="inspect"><Glyph name="CircleCheck"/>一键巡检</button>
      </div>
    </div>
    <div v-if="control" class="service panel">
      <span class="service-state" :class="{on:control.running}">
        <i></i>{{!control.running ? '助手未启动' : control.provider==='rules' ? '本机规则' :
          (control.provider === 'deepseek' ? 'DeepSeek' : 'OpenAI') + ' · ' + control.model}}
      </span>
      <small v-if="control.hasKey">服务剩余 {{control.remaining}} 次调用{{ control.remaining ? '' : '，当前使用规则' }}</small>
      <div class="modes">
        <span v-for="item in actions" :key="item.id">{{item.label}}
          <b v-if="control.features[item.id] && control.hasKey && control.remaining>0" class="ai">AI</b>
          <b v-else>本机</b>
        </span>
      </div>
    </div>
    <AgentSettings v-if="setup && control && info" :current="control" :catalog="info.modelCatalog" :openai-catalog="info.openaiCatalog"
      @close="setup=false" @applied="appliedSettings"/>
    <div v-if="error" role="alert" class="notice">{{error}} <button @click="open">重新读取</button></div>
    <div class="busy" v-if="busy" role="status"><i/>{{busy}}</div>
    <template v-if="report">
      <div class="metrics">
        <article class="panel"><span class="ico"><Glyph name="Monitor" :size="22"/></span><div>采样完整的教室<b>{{expected}}<small> / {{report.total}} 间</small></b></div></article>
        <article class="panel"><span class="ico blue"><Glyph name="Timer" :size="22"/></span><div>已分析采样点<b>{{report.checked}}<small> / {{report.expected}}</small></b></div></article>
        <article class="panel" title="座位图上有座位，录像中还没有可核对的区域"><span class="ico sand"><Glyph name="Aim" :size="22"/></span><div>待补画面定位<b>{{report.mappedMissing}}<small> / {{report.capacity}} 座</small></b></div></article>
        <article class="panel" title="同一位置在本段录像中至少有三次识别不确定"><span class="ico violet"><Glyph name="View" :size="22"/></span><div>反复识别不确定<b>{{recurring}}<small> 个位置</small></b></div></article>
      </div>
      <p v-if="notice" role="status" class="confirmed">{{notice}}</p>
      <details v-if="report.changes?.length" class="changed">
        <summary>本机已确认 {{report.changes.length}} 处 · 查看记录</summary>
        <button v-for="x in report.changes" :key="x.revision" :disabled="!!busy" @click="locate(x)">
          {{x.room}} · {{mediaClock(x.mediaMs)}} · {{x.row}} 排 {{x.col}} 列　{{seatLabels[x.original]}} → {{seatLabels[x.state]}}　查看 ›
        </button>
      </details>
      <div class="workspace">
        <aside class="panel rooms">
          <div class="roomtop"><h3>教室列表</h3><span class="muted">{{filtered.length}} 间</span></div>
          <label class="search"><Glyph name="Search"/><input v-model="query" class="roominput" placeholder="搜索教室或视频编号" aria-label="搜索教室或视频编号"></label>
          <div class="roomlist">
            <button v-for="r in filtered" :key="r.ref" class="room" :aria-pressed="r.ref===channel?.ref" :disabled="!!busy" @click="openRoom(r)">
              <span class="code">{{r.ref}}</span><b>{{r.room}}</b>
              <small :class="r.level">{{r.level==='error'?'异常':r.capacity+' 座'}}</small>
            </button>
            <p v-if="!filtered.length" class="muted">没有匹配的教室。</p>
          </div>
        </aside>
        <article v-if="channel" class="panel main">
          <header class="flex">
            <div class="title"><h2>{{channel.room}}</h2><span class="muted">{{channel.capacity}} 座 · 布局 V{{channel.version}}</span></div>
            <button class="btn" :disabled="!detail || !!busy" @click="diagnose"><Glyph name="DataAnalysis"/>异常诊断</button>
          </header>
          <p v-if="!detail" class="notice">{{channel.issues.join('，') || '无可读取的观测'}}</p>
          <template v-else>
            <div class="taglist">
              <span v-for="k in stateKeys" :key="k"><i :class="k"/>{{seatLabels[k]}} <b>{{detail.counts[k]}}</b></span>
            </div>
            <div class="evidence">
              <div class="floor">
                <div class="desk">讲　台</div>
                <div class="layout" :style="{gridTemplateColumns:'repeat('+xCount+',1fr)'}" aria-label="座位分布">
                  <button v-for="s in detail.seats" :key="s.id" :aria-pressed="s.id===selected"
                    :disabled="!!busy" :style="{gridColumn:s.col,gridRow:s.row}"
                    :class="[s.state,{inspectable:s.reason==='UNCERTAIN'}]"
                    :title="position(s)+' · '+seatLabels[s.state]" :aria-label="position(s)+' · '+seatLabels[s.state]"
                    @click="selected=s.id">{{s.reason==='UNCERTAIN'?'?':s.state==='UNKNOWN'?'·':''}}</button>
                </div>
                <div class="mapkey">? 识别不确定　· 其他未知　　选中座位可查看详情</div>
              </div>
              <section class="analysis">
                <div class="flex"><h3>座位复核</h3><small>{{queue.length}} 个疑点</small></div>
                <template v-if="seat">
                  <h2>{{position(seat)}}</h2>
                  <span class="pill" :class="{warn:seat.reason}">{{cause?.label ?? seatLabels[seat.state]}}</span>
                  <p v-if="applied">已由管理员确认。原判为{{seatLabels[applied.original]}}。<button :disabled="!!busy" class="undo" @click="correct(true)">撤销纠错</button></p>
                  <p v-else>{{cause?.action ?? '可查看相邻采样点的放大画面，核对原始判断。'}}</p>
                  <p v-if="seat.region">定位来自原机位的座位区域。</p>
                  <p v-if="seat.uncertain">本段录像中有 <b>{{seat.uncertain}}</b> 次识别不确定。</p>
                  <div class="actions">
                    <button class="btn primary" :disabled="!!busy||!seat.canCheck" @click="review"><Glyph name="View"/>视觉复核</button>
                    <button v-if="queue.length" class="next" :disabled="!!busy" @click="advance">下一个疑点 <Glyph name="ArrowRight" :size="14"/></button>
                  </div>
                </template>
              </section>
            </div>
            <div class="times">
              <div class="flex"><b>录像时间　{{mediaClock(detail.mediaMs)}}</b>
                <span class="muted">{{detail.sample+1}} / {{channel.samples}}　·　推理 {{detail.inferenceMs}} ms</span>
              </div>
              <div class="bars" aria-label="按录像时间选择采样点">
                <button v-for="t in detail.timeline" :key="t.sample" :title="mediaClock(t.mediaMs)+' · 未知 '+ t.unknown+' 座'"
                  :aria-label="mediaClock(t.mediaMs)" :aria-pressed="t.sample===detail.sample" :disabled="!!busy" @click="openRoom(channel,t.sample)">
                  <span :style="{height:Math.max(8,t.unknown/maxBar*100)+'%'}"/>
                </button>
              </div>
              <div class="flex muted"><small>00:00</small><small>柱高代表未知座位数</small><small>{{mediaClock(detail.timeline[detail.timeline.length-1]!.mediaMs)}}</small></div>
            </div>
          </template>
        </article>
      </div>
      <p class="footer muted">从原机位区域恢复定位 {{report.restored??0}} 座。纠错只影响选中的回放采样点，原记录可恢复。</p>
      <AgentDialog v-if="sheet && plan" :mode="sheet" :plan="plan" :report="report" :snapshot="detail" :seat="seat"
        :review="result" @confirm="correct(false,$event)" @undo="correct(true)" @close="close" @room="jump" @locate="locate" @inspect="locate($event,true)" @reason="focusReason"/>
    </template>
  </section>
</template>

<style scoped src="./agent.css"></style>
