<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import type { RoomItem } from '@/modules/c/api'
import { describeSearchError, seatMapPath } from '@/modules/c/rules'
import { buildingName, classroom, slots, slotText } from '@/studio/context'
import Glyph from '@/studio/Glyph.vue'
import { buildingRooms, buildings, roomVacancies } from '../boxue'
import { floorText, todayInCampus } from '../rules'
import BoxueMap from './BoxueMap.vue'
import BoxueRoomCard from './BoxueRoomCard.vue'
import './seatmap.css'

const route = useRoute()
const router = useRouter()
const query = route.query
const date = ref(typeof query.date === 'string' ? query.date : classroom.businessDate || todayInCampus())
const slot = ref(typeof query.slot === 'string' && slots.includes(query.slot) ? query.slot : classroom.slot || 'S3')
const building = ref(buildings.find(b => b.id === query.building)?.id ?? 'B2')
const floor = ref(typeof query.floor === 'string' ? query.floor : '')
const onlyFree = ref(query.free === '1')
const compact = ref(query.compact === '1')
const map = ref<HTMLElement>()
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

async function enter(id: string) {
  const refresh = building.value === id
  if (!refresh) {
    floor.value = ''
    building.value = id
  }
  await load(refresh)
  await nextTick()
  // 小屏只补足第一张卡片所需的滚动距离，保留地图，方便连续换楼。
  if (building.value !== id || loading.value || !window.matchMedia('(max-width: 680px)').matches) return
  results.value?.querySelector('.rooms li, .blank')?.scrollIntoView({ block: 'nearest' })
}

async function toggleMap() {
  compact.value = !compact.value
  await nextTick()
  map.value?.scrollIntoView({ block: 'nearest' })
}

function open(room: RoomItem) {
  if (!loading.value && roomVacancies(room) !== null) {
    void router.push(seatMapPath(room.roomId, date.value, slot.value))
  }
}

watch([date, slot], () => {
  floor.value = ''
  void load()
})
watch([building, date, slot, floor, onlyFree, compact], () => {
  void router.replace({ name: 'seatmap-boxue', query: {
    building: building.value, date: date.value, slot: slot.value,
    floor: floor.value || undefined, free: onlyFree.value ? '1' : undefined,
    compact: compact.value ? '1' : undefined,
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
      <div class="intro">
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
      <section ref="map" id="building-picker" class="panel padded map" aria-label="选择教学楼">
        <div class="split">
          <h2>选择教学楼</h2>
          <span class="muted">俯视示意 · 非等比例</span>
        </div>
        <BoxueMap :selected="building" :compact="compact" @enter="enter"/>
        <p class="muted">点选楼栋查看该节次开放的教室。空座数仅统计已确认且未暂停推荐的座位。</p>
      </section>
      <section ref="results" class="panel padded results" aria-label="空教室查询结果" :aria-busy="loading">
        <div class="split result-heading">
          <h2>{{ buildingName(building) }}</h2>
          <span v-if="!error && rooms.length" class="chip">{{ rooms.length }} 间开放教室</span>
          <button type="button" class="map-switch" aria-controls="building-picker"
            :aria-expanded="!compact" @click="toggleMap">
            {{ compact ? '展开地图' : '收起地图' }}<Glyph name="ArrowDown" :size="15"/>
          </button>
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
            <li v-for="room of visible" :key="date + '/' + slot + '/' + room.roomId">
              <BoxueRoomCard :room="room" :date="date" :slot="slot" :disabled="loading" @open="open(room)"/>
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
.map-switch {display: none}
.filters, .floors, .toggle, .toggle span {display: flex; align-items: center}
.filters {justify-content: space-between; flex-wrap: wrap; gap: 5px}
.floors {flex-wrap: wrap; gap: 4px}
.floors button, .toggle {background: transparent; padding: 5px 10px; color: var(--muted); font-size: 14px; border-radius: 9px}
.floors button[aria-pressed="true"], .floors button:hover {color: var(--accent); background: var(--pale); font-weight: 600}
.toggle {gap: 7px; padding: 4px}
.toggle span {justify-content: center; width: 17px; height: 17px; border-radius: 5px; border: 1px solid #6b8278}
.toggle[aria-pressed="true"] span {background: var(--accent); color: white; border-color: var(--accent)}
.rooms {margin: 0; padding: 0; list-style: none; max-height: min(66vh, 554px); overflow-y: auto}
.rooms li + li {margin-top: 12px}
@media (min-width: 681px) and (max-width: 900px) {
  .guide {grid-template-columns: 1fr 1fr; gap: 12px}
  .guide .padded {padding: 12px; gap: 10px}
  .criteria {grid-template-columns: auto auto auto}
}
@media (max-width: 680px) {
  .topline {gap: 9px; margin-bottom: 10px}
  .intro {width: 100%; display: flex; align-items: center; justify-content: space-between; gap: 4px}
  .intro h1 {font-size: 20px; flex: none}
  .campus-name {margin: 0; gap: 3px}
  .criteria {grid-template-columns: minmax(0, 1.6fr) minmax(90px, 1fr) 44px; gap: 7px; width: 100%}
  .criteria input, .criteria select {width: 100%; padding: 6px 8px; font-size: 16px}
  .criteria button {padding: 0}
  .criteria button span {display: none}
  .guide {grid-template-columns: minmax(0, 1fr); gap: 8px}
  .guide .padded {padding: 0; background: none; border: 0; box-shadow: none; gap: 8px}
  .map .split, .map p {display: none}
  .map {scroll-margin-top: 8px}
  .result-heading {justify-content: flex-start; gap: 8px}
  .result-heading h2 {font-size: 19px}
  .result-heading .chip {padding: 4px 7px}
  .map-switch {margin-left: auto; display: inline-flex; align-items: center; gap: 4px;
    font-size: 14px; padding: 0 3px; background: none; color: var(--accent)}
  .map-switch[aria-expanded="true"] .el-icon {transform: rotate(180deg)}
  .filters {margin-top: -5px}
  .floors {gap: 2px}
  .floors button {font-size: 15px; padding: 5px 11px}
  .floors button[aria-pressed="true"] {background: var(--accent); color: white}
  .toggle {color: var(--ink); padding-inline: 3px}
  .toggle span {background: white}
  .rooms {max-height: none; overflow: visible}
  .rooms li + li {margin-top: 10px}
}
@media (max-width: 360px) {
  .intro .campus-name {font-size: 12px}
  .criteria input {padding-inline: 4px; font-size: 14px}
  .criteria {gap: 5px; grid-template-columns: minmax(0, 1fr) 85px 44px}
  .result-heading {gap: 5px}
  .result-heading h2 {font-size: 17px}
  .floors button {padding-inline: 6px}
  .toggle {gap: 4px; padding-inline: 1px}
  .map-switch {font-size: 13px}
}
</style>
