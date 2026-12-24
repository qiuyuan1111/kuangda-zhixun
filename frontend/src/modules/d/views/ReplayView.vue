<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { useRoute } from 'vue-router'
import { hasLauncher,classroom,rooms,videoRooms as roomIds,archiveFor,mediaClock,shortTime,type ArchivePoint } from '@/studio/context'
import Glyph from '@/studio/Glyph.vue'
import { ApiError } from '@/api/client'
import { fetchReplay, type ReplayData } from '../api'
import {
  campusDateTime,
  formatDateTime,
  normalizeReplayAt,
} from '../rules'
import SeatMapSvg from './SeatMapSvg.vue'

const route = useRoute()

const roomId = ref(typeof route.query.roomId === 'string' ? route.query.roomId : classroom.archive?.[0]?.room ?? roomIds[0] ?? 'B2-B204')
const at = ref('')
const points=ref<ArchivePoint[]>([])
const index=computed(()=>points.value.findIndex(p=>p.at===at.value))
const loading = ref(false)
const errorMessage = ref('')
const replay = ref<ReplayData | null>(null)

let abort: AbortController | null = null
let refresh: number | undefined
let requestId=0

function errorText(error: unknown): string {
  if (error instanceof ApiError) {
    return `${error.message}${error.traceId ? `（traceId: ${error.traceId}）` : ''}`
  }
  return error instanceof Error ? error.message : '查询失败'
}

function abortRequest() {
  if (abort) {
    abort.abort()
    abort = null
  }
}

async function queryReplay() {
  if (loading.value) return
  const targetRoom = roomId.value.trim()
  if (!targetRoom) {
    errorMessage.value = '请填写教室编号，例如 B2-B204'
    replay.value = null
    return
  }
  const normalizedAt = normalizeReplayAt(at.value)
  if (!normalizedAt) {
    errorMessage.value = '请填写有效的北京时间'
    replay.value = null
    return
  }
  abortRequest()
  const controller = new AbortController()
  abort = controller
  loading.value = true
  errorMessage.value = ''
  try {
    const result = await fetchReplay(targetRoom, normalizedAt, { signal: controller.signal })
    if (controller.signal.aborted) return
    if (result.data.source !== 'REPLAY' || result.data.roomId !== targetRoom) throw new Error('回放数据与选中的教室不匹配')
    replay.value = result.data
  } catch (error) {
    if (controller.signal.aborted) return
    if (error instanceof DOMException && error.name === 'AbortError') return
    replay.value = null
    errorMessage.value = errorText(error)
  } finally {
    if (abort === controller) {
      loading.value = false
      abort = null
    }
  }
}

function reset() {
  abortRequest()
  loading.value = false
  errorMessage.value = ''
  replay.value = null
}
async function changeRoom(requested?:string) {
  window.clearTimeout(refresh)
  const id=++requestId
  reset()
  points.value=[]
  at.value=''
  const room=roomId.value
  try {
    const data=await archiveFor(room)
    if(id!==requestId || room!==roomId.value)return
    points.value=data
    const match = requested ? data.find(p => Date.parse(p.at) === Date.parse(requested)) : data[0]
    at.value = match?.at ?? ''
    if (requested && !match) {
      // Never silently substitute the first frame for a deep link to another timestamp.
      at.value = ''
      errorMessage.value = '回放索引中没有所选时刻，请刷新或重新选择。'
      return
    }
    if(!at.value){
      errorMessage.value='该教室暂时没有回放记录，生成后将自动显示。'
      if (roomIds.includes(room)) refresh=window.setTimeout(()=>void changeRoom(requested),8000)
      return
    }
    await queryReplay()
  } catch {if(id===requestId)errorMessage.value='未能载入录像索引，请稍后刷新。'}
}
function shift(step:number) {
  const point=points.value[index.value+step]
  if(!point || loading.value)return
  at.value=point.at
  void queryReplay()
}
onMounted(() => {
  const requested = typeof route.query.at === 'string' ? route.query.at : undefined
  if (hasLauncher) {
    void changeRoom(requested)
    return
  }
  // The standard D endpoint supports an exact timestamp without a local replay index.
  at.value = requested ?? campusDateTime()
  if (requested || route.query.roomId) void queryReplay()
})
onBeforeUnmount(()=>{requestId++;window.clearTimeout(refresh);abortRequest()})
</script>
<template>
  <div class="split topline">
    <div><h1>历史回放</h1><p v-if="roomIds.length" class="muted subtitle">从录像中每 30 秒取一帧，查看当时的座位状态</p></div><span class="chip warm"><Glyph name="Clock" :size="15"/>回放不影响当前座位</span>
  </div>
  <div class="panel padded stack">
    <form class="row" @submit.prevent="queryReplay">
      <select aria-label="回放教室" v-if="roomIds.length" v-model="roomId" @change="changeRoom()"><option v-for="id in roomIds" :key="id" :value="id">{{id}}{{rooms[id]?.clip ? ' · '+rooms[id]?.clip : ''}}</option></select>
      <input v-else v-model="roomId" @input="reset" aria-label="教室编号" required/>
      <select v-if="hasLauncher" aria-label="回放时刻" :disabled="!points.length" v-model="at" @change="reset(); queryReplay()" required>
        <option v-if="!points.length" value="">等待回放数据</option>
        <option v-for="p in points" :key="p.at" :value="p.at">{{p.ref}} · 视频 {{mediaClock(p.media)}}</option>
      </select>
      <label v-else>历史时点
        <input v-model="at" @input="reset" aria-label="历史时点" placeholder="YYYY-MM-DDTHH:mm:ss+08:00" required />
      </label>
      <button v-if="!hasLauncher || points.length" class="btn primary" :disabled="loading">查看回放</button>
      <button v-else type="button" class="btn compact" @click="changeRoom()">刷新回放</button>
      <span v-if="classroom.start && points.length" class="muted">第 {{index+1}} / {{points.length}} 帧　·　服务器取帧时间 {{shortTime(at)}}（北京时间）</span>
    </form>
    <div class="blank" v-if="loading||!replay">{{loading?'正在获取回放…':errorMessage||'选择时间后查看回放'}}</div>
    <section v-else>
      <div class="split bar"><h2>{{replay.roomId}}　<span class="muted">{{points[index] ? '视频 '+mediaClock(points[index]!.media) : formatDateTime(replay.at)}} · 回放</span></h2>
        <div v-if="points.length" class="flex">
          <button class="btn compact" @click="shift(-1)" :disabled="index<=0 || loading">上一帧</button>
          <button class="btn compact" @click="shift(1)" :disabled="index>=points.length-1 || loading">下一帧</button>
        </div>
      </div>
      <SeatMapSvg :seats="replay.seats" replay/>
    </section>
  </div>
</template>
<style scoped>.subtitle{margin:5px 0 0} section{width:100%;max-width:895px;margin:auto;min-width:0}.bar{margin:9px 0 20px}.stack{grid-template-columns:minmax(0,1fr)}</style>
