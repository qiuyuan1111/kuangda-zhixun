<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import CampusArt from '../components/CampusArt.vue'
import Glyph from '@/studio/Glyph.vue'
import { buildingName, slotText, rooms, videoRooms } from '@/studio/context'
import RoomCard from '../components/RoomCard.vue'
import {
  isSortOption,
  searchRooms,
  SLOT_OPTIONS,
  todayInCampus,
  type RoomItem,
  type SortOption,
  type UnavailableScope,
} from '../api'
import {
  createSearchConditions,
  describeSearchError,
  describeUnavailableScope,
  emptyResultText,
  isRecommendable,
  sameSearchConditions,
  seatMapPathForConditions,
  validateRoomQuery,
  type SearchConditions,
} from '../rules'

const route = useRoute()
const router = useRouter()

const grid = ref(true)
const buildings = [...new Set(Object.keys(rooms).map(k => k.split('-')[0]!))]
const PAGE_SIZE = 20

function queryString(value: unknown): string {
  return typeof value === 'string' ? value : ''
}

function initialMinFree(): number {
  const parsed = Number.parseInt(queryString(route.query.minFree), 10)
  if (Number.isFinite(parsed) && parsed >= 0 && parsed <= 200) return parsed
  return 0
}

const date = ref(queryString(route.query.date) || todayInCampus())
const slot = ref(
  /^S([1-9]|1[0-2])$/.test(queryString(route.query.slot)) ? queryString(route.query.slot) : 'S3',
)
const building = ref(queryString(route.query.building))
const minFree = ref<number>(initialMinFree())
const sort = ref<SortOption>(
  isSortOption(route.query.sort) ? route.query.sort : 'FREE_DESC',
)
const page = ref(Math.max(1, Number.parseInt(queryString(route.query.page), 10) || 1))

const items = ref<RoomItem[]>([])
const total = ref(0)
const sortRule = ref('')
const unavailableScopes = ref<UnavailableScope[]>([])
const loading = ref(false)
const searched = ref(false)
const errorMessage = ref('')
const resultConditions = ref<SearchConditions | null>(null)
let controller: AbortController | null = null

const isEmpty = computed(() => !loading.value && !errorMessage.value && items.value.length === 0)
const emptyText = computed(() => emptyResultText(unavailableScopes.value.length))
const hasPagination = computed(() => total.value > PAGE_SIZE)
const formConditions = computed(() =>
  createSearchConditions({
    date: date.value,
    slot: slot.value,
    building: building.value,
    minFree: minFree.value,
    sort: sort.value,
    page: page.value,
  }),
)
const conditionsChanged = computed(() => {
  const result = resultConditions.value
  if (!searched.value || loading.value || errorMessage.value || !result) return false
  return !sameSearchConditions(formConditions.value, result)
})

function syncQuery() {
  const query: Record<string, string> = {
    date: date.value,
    slot: slot.value,
    minFree: String(minFree.value),
    sort: sort.value,
  }
  if (building.value.trim()) query.building = building.value.trim()
  if (page.value > 1) query.page = String(page.value)
  router.replace({ path: '/search', query }).catch(() => undefined)
}

async function load() {
  const invalid = validateRoomQuery({
    date: date.value,
    slot: slot.value,
    building: building.value,
    minFree: minFree.value,
  })
  if (invalid) {
    controller?.abort()
    controller = null
    loading.value = false
    errorMessage.value = invalid
    items.value = []
    total.value = 0
    unavailableScopes.value = []
    resultConditions.value = null
    searched.value = true
    return
  }

  controller?.abort()
  const current = new AbortController()
  controller = current
  loading.value = true
  errorMessage.value = ''
  searched.value = true
  const requestConditions = createSearchConditions({
    date: date.value,
    slot: slot.value,
    building: building.value,
    minFree: minFree.value,
    sort: sort.value,
    page: page.value,
  })
  syncQuery()

  try {
    const result = await searchRooms(
      {
        date: requestConditions.date,
        slot: requestConditions.slot,
        building: requestConditions.building || undefined,
        minFree: requestConditions.minFree,
        sort: requestConditions.sort,
        page: requestConditions.page,
        pageSize: PAGE_SIZE,
      },
      current.signal,
    )
    if (current.signal.aborted) return
    items.value = result.data.items
    total.value = result.data.total
    sortRule.value = result.data.sortRule
    unavailableScopes.value = result.data.unavailableScopes ?? []
    const resultPage = result.data.page || requestConditions.page
    if (resultPage !== page.value) page.value = resultPage
    resultConditions.value = { ...requestConditions, page: resultPage }
  } catch (error) {
    if (error instanceof DOMException && error.name === 'AbortError') return
    if (current.signal.aborted) return
    items.value = []
    total.value = 0
    sortRule.value = ''
    unavailableScopes.value = []
    resultConditions.value = null
    errorMessage.value = describeSearchError(error)
  } finally {
    if (controller === current) {
      loading.value = false
      controller = null
    }
  }
}

function onSearch() {
  page.value = 1
  load()
}

function onReset() {
  date.value = todayInCampus()
  slot.value = 'S3'
  building.value = ''
  minFree.value = 0
  sort.value = 'FREE_DESC'
  page.value = 1
  load()
}

function onPageChange(next: number) {
  page.value = next
  load()
}

function onOpenRoom(room: RoomItem) {
  if (conditionsChanged.value || loading.value || !isRecommendable(room)) return
  const conditions = resultConditions.value
  if (!conditions) return
  router.push(seatMapPathForConditions(room.roomId, conditions))
}

let refreshTimer: number
onMounted(() => {
  void load()
  refreshTimer = window.setInterval(() => {
    if (!document.hidden && !loading.value && !conditionsChanged.value && !errorMessage.value) void load()
  }, 30000)
})
onBeforeUnmount(() => {
  window.clearInterval(refreshTimer)
  controller?.abort()
  controller = null
})
</script>
<template>
  <section class="hero">
    <CampusArt class="campus"/>
    <div class="hello">
      <span class="campus-label"><Glyph name="Location" :size="16"/> 中国矿业大学 · 南湖校区</span>
      <h1>今天，去哪里自习？</h1>
      <p>{{ videoRooms.length ? '在 ' + videoRooms.length + ' 间演示教室中查找空座。' : '按时间和教学楼查找开放教室，查看可推荐的空座。' }}</p>
    </div>
  </section>
  <form class="filters panel" @submit.prevent="onSearch">
    <label><span><Glyph name="Calendar" :size="16"/>自习日期</span><input type="date" v-model="date" required aria-label="自习日期"></label>
    <label><span><Glyph name="Clock" :size="16"/>节次</span><select v-model="slot" aria-label="节次"><option v-for="s in SLOT_OPTIONS" :key="s.value" :value="s.value">{{slotText(s.value)}}</option></select></label>
    <label><span><Glyph name="OfficeBuilding" :size="16"/>教学楼</span>
      <select v-if="buildings.length" v-model="building" aria-label="教学楼"><option value="">全部教学楼</option><option v-for="b in buildings" :key="b" :value="b">{{buildingName(b)}}</option></select>
      <input v-else v-model.trim="building" placeholder="全部教学楼" maxlength="16"/>
    </label>
    <label><span><Glyph name="User" :size="16"/>最少空座</span><input type="number" min="0" max="200" step="1" required v-model.number="minFree" aria-label="最少空座"/></label>
    <button class="btn primary" :disabled="loading"><Glyph name="Search"/>查找教室</button>
  </form>
  <div class="split result-head">
    <div class="flex"><h2>{{ videoRooms.length ? '演示教室' : '开放教室' }}</h2><span v-if="searched && !errorMessage" class="number">{{total}}</span>
      <button type="button" aria-label="刷新结果" class="icon" @click="onSearch" :disabled="loading"><Glyph name="Refresh" :size="17"/></button>
    </div>
    <div class="flex">
      <select class="sort" v-model="sort" @change="onSearch" aria-label="教室排序"><option value="FREE_DESC">空座多优先</option><option value="LOCATION_ASC">按楼栋排序</option></select>
      <div class="seg"><button aria-label="网格" :class="{selected:grid}" @click="grid=true"><Glyph name="Grid" :size="16"/></button><button aria-label="列表" :class="{selected:!grid}" @click="grid=false"><Glyph name="List" :size="16"/></button></div>
    </div>
  </div>
  <p class="notice" v-if="conditionsChanged && !errorMessage">筛选条件已更改，点击“查找教室”后查看新的座位分布。</p>
  <div v-for="u in unavailableScopes" :key="describeUnavailableScope(u)" class="alert">{{describeUnavailableScope(u)}}</div>
  <div v-if="errorMessage" class="panel blank">{{errorMessage}}<button class="btn" @click="onReset">恢复默认查询</button></div>
  <div v-else-if="!searched || (loading && !items.length)" class="blank">正在查询开放教室…</div>
  <div v-else-if="isEmpty" class="panel blank"><Glyph name="Search" :size="28"/>{{emptyText}}<button class="btn" @click="onReset">重置筛选</button></div>
  <div v-else class="results" :data-sort-rule="sortRule" :class="{list:!grid}" :aria-busy="loading">
    <RoomCard v-for="room in items" :key="room.roomId" :room="room" :compact="!grid" :disabled="conditionsChanged || loading" @open="onOpenRoom(room)"/>
  </div>
  <el-pagination v-if="hasPagination" :page-size="PAGE_SIZE" :current-page="page" :total="total" :disabled="loading || conditionsChanged" @current-change="onPageChange" layout="prev, pager, next"/>
</template>
<style scoped>
.hero{position:relative;isolation:isolate;overflow:hidden;border-radius:20px;background:linear-gradient(100deg,#d9f0e5,#e5f2e6 50%,#d8ede2);height:218px}
.campus{position:absolute;right:0;bottom:0;width:56%;height:auto;z-index:-1}
.hello{padding:35px 4%}.campus-label{display:flex;align-items:center;gap:6px;color:#336c5e;font-size:13px;font-weight:600}
.hello h1{color:#123e34;font-size:clamp(28px,3vw,40px);font-weight:750;margin:13px 0 7px;letter-spacing:-1px}
.hello p{color:#506e66;font-size:15px}
.filters{position:relative;margin:-25px 24px 0;box-shadow:0 6px 22px #23483b09;display:grid;grid-template-columns:1.24fr .86fr 1.06fr .86fr auto;align-items:center;padding:19px 24px 18px}
.filters label{display:grid;gap:4px;padding:0 24px;border-left:1px solid var(--line);min-width:0}
.filters label:first-child{padding-left:0;border:0}.filters span{display:flex;align-items:center;gap:6px;color:#60766d;font-size:12px}
.filters input,.filters select,.sort{border:none;outline:0;box-shadow:none;background:transparent;width:100%;padding:0 2px 0 0;cursor:pointer;height:26px;color:var(--ink);font-size:15px;font-weight:600}
.filters label:focus-within span{color:var(--teal);font-weight:600}.filters .btn{padding:15px 30px;font-size:15px;font-weight:600}.sort{width:auto;font-weight:500;font-size:14px;color:#4a635c}
.result-head{margin:31px 0 16px}.result-head h2{font-size:21px}.seg button{padding:6px 8px}.number{font-size:13px;font-weight:700;background:#e0eee8;color:var(--teal);padding:2px 9px;border-radius:8px}
.icon{display:grid;place-items:center;background:transparent;color:var(--muted);padding:4px}
.notice{padding:10px 16px;background:#fff4dc;border-radius:9px;margin-bottom:16px;color:#844e13}
.results{display:grid;grid-template-columns:repeat(3,minmax(0,1fr));gap:18px}.results.list{grid-template-columns:1fr;gap:10px}
@media(max-width:995px){.filters{margin:-15px 12px 0;padding:16px}.filters label{padding:0 12px}.filters .btn{padding:14px}.results{grid-template-columns:repeat(2,minmax(0,1fr))}.hero{height:182px}.hello{padding-top:28px}}
@media(max-width:760px){.hero{height:175px}.campus{width:73%}.hello{padding:18px}.hello p{display:none}.filters{margin:10px 0 0;grid-template-columns:1fr 1fr;gap:12px 14px;padding:15px}.filters label{padding:0 0 6px;border:0;border-bottom:1px solid var(--line)}.filters .btn{grid-column:span 2;padding:11px}.hello h1{font-size:24px;margin-top:6px}.result-head{margin:22px 0 12px}.result-head h2{font-size:18px}.result-head .flex{gap:6px}.results{gap:12px}}
@media(max-width:560px){.hero{height:165px}.campus{width:87%}.results{grid-template-columns:1fr}.campus-label{font-size:11px}.sort{font-size:12px}.filters input,.filters select{font-size:14px}.seg button{padding:5px}.icon{display:none}}
</style>
