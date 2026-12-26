<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import type { RoomItem } from '@/modules/c/api'
import { describeSearchError, seatMapPath } from '@/modules/c/rules'
import { buildingName, classroom, slots, slotText } from '@/studio/context'
import Glyph from '@/studio/Glyph.vue'
import { buildingRooms, buildings, roomVacancies } from '../boxue'
import { floorText, locationText, todayInCampus } from '../rules'
import BoxueMap from './BoxueMap.vue'
import './seatmap.css'

const route = useRoute()
const router = useRouter()
const query = route.query
const date = ref(typeof query.date === 'string' ? query.date : classroom.businessDate || todayInCampus())
const slot = ref(typeof query.slot === 'string' && slots.includes(query.slot) ? query.slot : classroom.slot || 'S3')
const building = ref(buildings.find(b => b.id === query.building)?.id ?? 'B2')
const floor = ref(typeof query.floor === 'string' ? query.floor : '')
const onlyFree = ref(query.free === '1')
const rooms = ref<RoomItem[]>([])
const partial = ref(false)
const loading = ref(false)
const error = ref('')
const results = ref<HTMLElement>()
const floors = computed(() => [...new Set(rooms.value.map(r => r.floor))].sort((a, b) => a - b))
const visible = computed(() => rooms.value.filter(room =>
  (!floor.value || floor.value === String(room.floor)) && (!onlyFree.value || (roomVacancies(room) ?? 0) > 0),
))

let controller: AbortController | null = null
let timer: number

async function load(refresh = false) {
  controller?.abort()
  const request = new AbortController()
  controller = request
  loading.value = true
  error.value = ''
  if (!refresh) {
    rooms.value = []
    partial.value = false
  }
  try {
    if (!date.value) throw new Error('请选择查询日期。')
    const result = await buildingRooms(building.value, date.value, slot.value, request.signal)
    if (request.signal.aborted) return
    rooms.value = result.rooms
    partial.value = result.partial
    if (!floors.value.some(f => String(f) === floor.value)) floor.value = ''
  } catch (reason) {
    if (request.signal.aborted) return
    rooms.value = []
    partial.value = false
    error.value = describeSearchError(reason)
  } finally {
    if (controller === request) loading.value = false
  }
}

function enter(id: string) {
  if (building.value === id) void load(true)
  else building.value = id
  if (window.matchMedia('(max-width: 900px)').matches) {
    results.value?.scrollIntoView({ block: 'start' })
  }
}

function open(room: RoomItem) {
  if (!loading.value && roomVacancies(room) !== null) {
    void router.push(seatMapPath(room.roomId, date.value, slot.value))
  }
}

watch([building, date, slot], () => {
  floor.value = ''
  void load()
})
watch([building, date, slot, floor, onlyFree], () => {
  void router.replace({ name: 'seatmap-boxue', query: {
    building: building.value, date: date.value, slot: slot.value,
    floor: floor.value || undefined, free: onlyFree.value ? '1' : undefined,
  } })
})
onMounted(() => {
  void load()
  timer = window.setInterval(() => {
    if (!document.hidden && !loading.value && !error.value) void load(true)
  }, 30_000)
})
onBeforeUnmount(() => {
  controller?.abort()
  window.clearInterval(timer)
})
</script>

<template>
  <div class="d-screen">
    <div class="split topline">
      <div>
        <h1>博学楼导览</h1>
        <p class="muted campus-name"><Glyph name="Location" :size="16"/>中国矿业大学 · 南湖校区</p>
      </div>
      <form class="criteria" @submit.prevent="load()">
        <input type="date" aria-label="查询日期" v-model="date" required/>
        <select aria-label="查询节次" v-model="slot">
          <option v-for="s of slots" :key="s" :value="s">{{ slotText(s) }}</option>
        </select>
        <button class="btn primary" :disabled="loading" aria-label="刷新教室">
          <Glyph name="Refresh" :size="16"/><span>刷新</span>
        </button>
      </form>
    </div>
    <div class="guide">
      <section class="panel padded map">
        <div class="split">
          <h2>选择教学楼</h2>
          <span class="muted">俯视示意 · 非等比例</span>
        </div>
        <BoxueMap :selected="building" @enter="enter"/>
        <p class="muted">点选楼栋查看该节次开放的教室。空座数仅统计已确认且未暂停推荐的座位。</p>
      </section>
      <section ref="results" class="panel padded results" aria-label="空教室查询结果" :aria-busy="loading">
        <div class="split">
          <h2>{{ buildingName(building) }}</h2>
          <span v-if="!error && rooms.length" class="chip">{{ rooms.length }} 间开放教室</span>
        </div>
        <div v-if="loading && !rooms.length" class="blank" role="status">正在查询开放教室…</div>
        <div v-else-if="error" class="blank" role="alert">
          {{ error }}<button class="btn" @click="load()">重新查询</button>
        </div>
        <template v-else>
          <p v-if="partial" role="status" class="alert">部分教室的公告来源不可用，未计入结果。</p>
          <div v-if="rooms.length" class="filters">
            <div class="floors" role="group" aria-label="按楼层筛选">
              <button :aria-pressed="!floor" @click="floor = ''">全部</button>
              <button v-for="f in floors" :key="f" :aria-pressed="floor === String(f)" @click="floor = String(f)">
                {{ floorText(f) }}
              </button>
            </div>
            <button class="toggle" :aria-pressed="onlyFree" @click="onlyFree = !onlyFree">
              <span><Glyph v-if="onlyFree" name="Check" :size="13"/></span>仅看有空座
            </button>
          </div>
          <div v-if="!visible.length" class="blank" role="status">
            <Glyph name="OfficeBuilding" :size="30"/>
            {{ onlyFree && rooms.length ? '暂无已确认有空座的教室。' : partial ? '暂无可确认的开放信息。' : '此节次暂无开放教室，可切换楼栋或节次。' }}
          </div>
          <ul v-else class="rooms">
            <li v-for="room of visible" :key="room.roomId">
              <button :disabled="loading || roomVacancies(room) === null" @click="open(room)">
                <span>
                  <b>{{ locationText(room.roomNo) }}</b>
                  <small>{{ floorText(room.floor) }} · {{ locationText(room.noticeSlot) }}</small>
                </span>
                <span v-if="roomVacancies(room) === null" class="unknown">
                  {{ room.stale === 'EXPIRED' ? '已过期' : '空座数未知' }}
                </span>
                <span v-else class="vacancy"><b>{{ roomVacancies(room) }}</b> 可推荐空座</span>
                <Glyph v-if="roomVacancies(room) !== null" name="ArrowRight" :size="16"/>
              </button>
            </li>
          </ul>
        </template>
      </section>
    </div>
  </div>
</template>

<style scoped>
.campus-name {display: flex; align-items: center; gap: 5px; margin-top: 6px}
.criteria {display: grid; grid-template-columns: minmax(0, 174px) auto auto; gap: 10px}
.guide {display: grid; grid-template-columns: minmax(0, 1.4fr) minmax(365px, 1fr); align-items: start; gap: 20px}
.map, .results {min-width: 0; display: grid; grid-template-columns: minmax(0, 1fr); gap: 18px}
.results {scroll-margin-top: 10px; gap: 12px}
.filters, .floors, .toggle, .toggle span, .rooms button, .vacancy {display: flex; align-items: center}
.filters {justify-content: space-between; flex-wrap: wrap; gap: 5px}
.floors {flex-wrap: wrap; gap: 4px}
.floors button, .toggle {background: transparent; padding: 5px 10px; color: var(--muted); font-size: 14px; border-radius: 9px}
.floors button[aria-pressed="true"], .floors button:hover {color: var(--accent); background: var(--pale); font-weight: 600}
.toggle {gap: 7px; padding: 4px}
.toggle span {justify-content: center; width: 17px; height: 17px; border-radius: 5px; border: 1px solid #6b8278}
.toggle[aria-pressed="true"] span {background: var(--accent); color: white; border-color: var(--accent)}
.rooms {margin: 0; padding: 0; list-style: none; max-height: min(57vh, 500px); overflow-y: auto}
.rooms li {border-top: 1px solid var(--line)}
.rooms button {width: 100%; text-align: left; background: transparent; padding: 14px 8px; gap: 12px; outline-offset: -3px}
.rooms button:not(:disabled):hover {background: #f1f8f5}
.rooms button:disabled {opacity: 1; cursor: default}
.rooms b {font-weight: 650; font-size: 20px}
.rooms small {display: block; color: var(--muted); font-size: 13px}
.vacancy, .unknown {margin-left: auto; gap: 7px; font-size: 14px; color: var(--muted)}
.vacancy b {font-size: 22px; color: var(--accent)}
@media (max-width: 900px) {
  .guide {grid-template-columns: minmax(0, 1fr); gap: 14px}
  .map, .results {gap: 11px}
  .rooms {max-height: none}
}
@media (max-width: 650px) {
  .criteria {grid-template-columns: minmax(0, 1fr) auto 44px; gap: 6px; width: 100%}
  .criteria input, .criteria select {width: 100%; padding: 8px 5px; font-size: 14px}
  .criteria button {padding: 0}
  .criteria button span {display: none}
  .rooms button {padding-inline: 3px; gap: 6px}
  .vacancy {font-size: 13px; gap: 4px}
}
</style>
