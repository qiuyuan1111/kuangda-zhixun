<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import AsyncPanel from '@/components/AsyncPanel.vue'
import RoomCard from '../components/RoomCard.vue'
import {
  isSortOption,
  searchRooms,
  SLOT_OPTIONS,
  SORT_OPTIONS,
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
  /^S([1-9]|1[0-2])$/.test(queryString(route.query.slot)) ? queryString(route.query.slot) : 'S1',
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
  slot.value = 'S1'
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
  if (!isRecommendable(room)) return
  const conditions = resultConditions.value
  if (!conditions) return
  router.push(seatMapPathForConditions(room.roomId, conditions))
}

onMounted(load)
onBeforeUnmount(() => {
  controller?.abort()
  controller = null
})
</script>

<template>
  <div class="search-page">
    <div class="page-card">
      <h1 class="page-title">寻座首页</h1>
      <p class="page-subtitle">
        按日期、时段、楼宇与最低空座筛选可用教室，调用 IF-C-01 候选教室查询；仅展示资格可用教室，未知空座不按 0 处理，过期数据不推荐。
      </p>

      <form class="filter-form" aria-label="候选教室筛选" @submit.prevent="onSearch">
        <div class="filter-field">
          <label class="filter-label" for="c-date">日期</label>
          <el-date-picker
            id="c-date"
            v-model="date"
            type="date"
            value-format="YYYY-MM-DD"
            format="YYYY-MM-DD"
            placeholder="选择日期"
            :clearable="false"
            style="width: 100%"
          />
        </div>
        <div class="filter-field">
          <label class="filter-label" for="c-slot">时段</label>
          <el-select id="c-slot" v-model="slot" style="width: 100%">
            <el-option
              v-for="item in SLOT_OPTIONS"
              :key="item.value"
              :label="item.label"
              :value="item.value"
            />
          </el-select>
        </div>
        <div class="filter-field">
          <label class="filter-label" for="c-building">楼宇（楼栋编号）</label>
          <el-input
            id="c-building"
            v-model="building"
            maxlength="16"
            clearable
            placeholder="如 B2，留空为全部楼宇"
          />
        </div>
        <div class="filter-field">
          <label class="filter-label" for="c-minfree">最低空座</label>
          <el-input-number
            id="c-minfree"
            v-model="minFree"
            :min="0"
            :max="200"
            :step="1"
            :precision="0"
            controls-position="right"
            style="width: 100%"
          />
        </div>
        <div class="filter-field">
          <label class="filter-label" for="c-sort">排序</label>
          <el-select id="c-sort" v-model="sort" style="width: 100%">
            <el-option
              v-for="item in SORT_OPTIONS"
              :key="item.value"
              :label="item.label"
              :value="item.value"
            />
          </el-select>
        </div>
        <div class="filter-actions">
          <el-button type="primary" native-type="submit" :loading="loading">查询候选</el-button>
          <el-button :disabled="loading" @click="onReset">重置</el-button>
        </div>
      </form>

      <section
        v-if="!loading && !errorMessage && unavailableScopes.length > 0"
        class="scope-panel"
        aria-label="当前不可用范围"
      >
        <el-alert
          type="warning"
          :closable="false"
          show-icon
          title="当前不可用范围（来源数据不可用，不代表 0 空座）"
        >
          <ul class="scope-list">
            <li v-for="(scope, index) in unavailableScopes" :key="index">
              {{ describeUnavailableScope(scope) }}
            </li>
          </ul>
        </el-alert>
      </section>

      <el-alert
        v-if="conditionsChanged && resultConditions"
        type="warning"
        :closable="false"
        show-icon
        class="dirty-notice"
        :title="`筛选条件已修改，当前仍展示 ${resultConditions.date} ${resultConditions.slot} 的上次查询结果；请点击“查询候选”更新。点击卡片只会按该结果对应的日期与时段进入座位分布。`"
      />

      <div v-if="searched && !loading && !errorMessage" class="result-summary">
        <div>
          <strong>共 {{ total }} 间候选教室</strong>
          <span v-if="resultConditions" class="muted">
            （结果条件：{{ resultConditions.date }} {{ resultConditions.slot }} · 第
            {{ resultConditions.page }} 页 · 每页 {{ PAGE_SIZE }} 间）
          </span>
        </div>
        <div class="muted sort-rule">排序依据：{{ sortRule }}</div>
      </div>

      <AsyncPanel
        :loading="loading"
        :error="errorMessage"
        :empty="isEmpty"
        :empty-text="emptyText"
        @retry="load"
      >
        <div class="room-list">
          <RoomCard
            v-for="room in items"
            :key="room.roomId"
            :room="room"
            @open="onOpenRoom(room)"
          />
        </div>
        <div v-if="hasPagination" class="pager">
          <el-pagination
            layout="total, prev, pager, next"
            :total="total"
            :page-size="PAGE_SIZE"
            :current-page="page"
            :disabled="loading"
            @current-change="onPageChange"
          />
        </div>
      </AsyncPanel>
    </div>
  </div>
</template>

<style scoped>
.filter-form {
  display: grid;
  grid-template-columns: repeat(5, minmax(0, 1fr));
  gap: 12px;
  align-items: end;
  margin-bottom: 16px;
}
.filter-field {
  display: flex;
  flex-direction: column;
  gap: 4px;
  min-width: 0;
}
.filter-label {
  font-size: 13px;
  color: var(--c-text);
  font-weight: 600;
}
.filter-actions {
  grid-column: 1 / -1;
  display: flex;
  gap: 8px;
}
.scope-panel {
  margin-bottom: 14px;
}
.dirty-notice {
  margin-bottom: 12px;
}
.scope-list {
  margin: 4px 0 0;
  padding-left: 18px;
  font-size: 13px;
}
.result-summary {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  padding: 10px 12px;
  margin-bottom: 12px;
  border-radius: var(--radius);
  background: #f7f9fc;
  border: 1px solid var(--c-border);
  font-size: 14px;
}
.sort-rule {
  font-size: 12px;
}
.room-list {
  display: grid;
  grid-template-columns: 1fr;
  gap: 12px;
}
.pager {
  margin-top: 14px;
  display: flex;
  justify-content: flex-end;
}
@media (max-width: 860px) {
  .filter-form {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}
@media (max-width: 520px) {
  .filter-form {
    grid-template-columns: 1fr;
  }
}
</style>