<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import { ApiError } from '@/api/client'
import AsyncPanel from '@/components/AsyncPanel.vue'
import {
  getRoomEligibility,
  getRoomLayout,
  listBuildings,
  listRoomLayouts,
  listRooms,
  SLOT_OPTIONS,
  todayInCampus,
  type BuildingItem,
  type LayoutHistoryItem,
  type RoomEligibilityDetail,
  type RoomEligibilityItem,
  type RoomLayoutDetail,
  type UnavailableScopeItem,
} from '../api'
import {
  buildingTypeLabel,
  eligibilityLabel,
  eligibilityReasonLabel,
  filterRoomsByKeyword,
  formatCampusTime,
  layoutStatusLabel,
  normalizeRoomIdInput,
  seatPointPercent,
} from '../rules'

const filters = reactive({
  date: todayInCampus(),
  slot: 'S3',
  building: '',
  keyword: '',
})

const buildings = ref<BuildingItem[]>([])
const rooms = ref<RoomEligibilityItem[]>([])
const unavailableScopes = ref<UnavailableScopeItem[]>([])
const snapshotVersion = ref('')
const listTraceId = ref('')
const page = ref(1)
const pageSize = ref(20)
const total = ref(0)
const loading = ref(false)
const errorMessage = ref('')

const drawerVisible = ref(false)
const selectedRoomId = ref('')
const detailLoading = ref(false)
const detailError = ref('')
const detailTraceId = ref('')
const eligibilityDetail = ref<RoomEligibilityDetail | null>(null)

const layoutHistory = ref<LayoutHistoryItem[]>([])
const selectedLayoutVersion = ref<number | undefined>(undefined)
const layoutDetail = ref<RoomLayoutDetail | null>(null)
const layoutLoading = ref(false)
const layoutEmptyMessage = ref('')
const layoutError = ref('')

let listController: AbortController | null = null
let detailController: AbortController | null = null
let layoutController: AbortController | null = null

const teachingBuildings = computed(() =>
  buildings.value.filter((item) => item.buildingType === 'TEACHING'),
)

const filteredRooms = computed(() => filterRoomsByKeyword(rooms.value, filters.keyword))

const availableCount = computed(
  () => filteredRooms.value.filter((item) => item.eligibility === 'AVAILABLE').length,
)

const seatPoints = computed(() => {
  const seats = layoutDetail.value?.seats ?? []
  return seats.map((seat) => {
    const px = 40 + (seatPointPercent(seat.x) / 100) * 560
    const py = 58 + (seatPointPercent(seat.y) / 100) * 268
    return { ...seat, px, py }
  })
})

function errorText(error: unknown): string {
  if (error instanceof ApiError) {
    return `${error.message}（错误码: ${error.code}${error.traceId ? `，traceId: ${error.traceId}` : ''}）`
  }
  return error instanceof Error ? error.message : '请求失败'
}

function isAbortError(error: unknown): boolean {
  return error instanceof DOMException && error.name === 'AbortError'
}

function eligibilityTagType(eligibility: string): 'success' | 'danger' | 'info' {
  if (eligibility === 'AVAILABLE') return 'success'
  if (eligibility === 'UNAVAILABLE') return 'danger'
  return 'info'
}

async function loadBuildings() {
  try {
    const result = await listBuildings(true)
    buildings.value = result.data.items
  } catch {
    // 楼栋下拉加载失败不阻塞主清单查询，用户仍可查询全楼栋或直查教室
  }
}

async function loadRooms() {
  listController?.abort()
  const controller = new AbortController()
  listController = controller
  loading.value = true
  errorMessage.value = ''
  try {
    const result = await listRooms(
      {
        date: filters.date,
        slot: filters.slot,
        building: filters.building || undefined,
        page: page.value,
        pageSize: pageSize.value,
      },
      controller.signal,
    )
    rooms.value = result.data.items
    unavailableScopes.value = result.data.unavailableScopes ?? []
    snapshotVersion.value = result.data.snapshotVersion
    total.value = result.data.total
    listTraceId.value = result.envelope.traceId
  } catch (error) {
    if (isAbortError(error)) return
    errorMessage.value = errorText(error)
  } finally {
    if (listController === controller) {
      loading.value = false
    }
  }
}

function onSearch() {
  page.value = 1
  loadRooms()
}

function onReset() {
  filters.date = todayInCampus()
  filters.slot = 'S3'
  filters.building = ''
  filters.keyword = ''
  page.value = 1
  loadRooms()
}

function onPageChange(nextPage: number) {
  page.value = nextPage
  loadRooms()
}

function onPageSizeChange(nextSize: number) {
  pageSize.value = nextSize
  page.value = 1
  loadRooms()
}

async function loadLayoutByVersion(roomId: string, version?: number) {
  layoutController?.abort()
  const controller = new AbortController()
  layoutController = controller
  layoutLoading.value = true
  layoutError.value = ''
  layoutEmptyMessage.value = ''
  try {
    const result = await getRoomLayout(roomId, version, controller.signal)
    layoutDetail.value = result.data
    selectedLayoutVersion.value = result.data.layoutVersion
  } catch (error) {
    if (isAbortError(error)) return
    layoutDetail.value = null
    if (error instanceof ApiError && (error.code === 40401 || error.status === 404)) {
      layoutEmptyMessage.value = error.message || '该教室尚未发布座位布局'
    } else {
      layoutError.value = errorText(error)
    }
  } finally {
    if (layoutController === controller) {
      layoutLoading.value = false
    }
  }
}

async function openRoomDetail(roomIdInput: string) {
  const roomId = normalizeRoomIdInput(roomIdInput)
  if (!roomId) return
  detailController?.abort()
  layoutController?.abort()
  const controller = new AbortController()
  detailController = controller

  selectedRoomId.value = roomId
  drawerVisible.value = true
  detailLoading.value = true
  detailError.value = ''
  detailTraceId.value = ''
  eligibilityDetail.value = null
  layoutHistory.value = []
  layoutDetail.value = null
  selectedLayoutVersion.value = undefined
  layoutEmptyMessage.value = ''
  layoutError.value = ''

  try {
    const [eligResult, historyResult] = await Promise.all([
      getRoomEligibility(roomId, filters.date, filters.slot, controller.signal),
      listRoomLayouts(roomId, controller.signal),
    ])
    eligibilityDetail.value = eligResult.data
    detailTraceId.value = eligResult.envelope.traceId
    layoutHistory.value = historyResult.data.items ?? []
    if (layoutHistory.value.length > 0) {
      const preferred =
        layoutHistory.value.find((item) => item.status === 'PUBLISHED') ?? layoutHistory.value[0]
      await loadLayoutByVersion(roomId, preferred.layoutVersion)
    } else {
      layoutEmptyMessage.value = '该教室尚未发布座位布局'
    }
  } catch (error) {
    if (isAbortError(error)) return
    detailError.value = errorText(error)
  } finally {
    if (detailController === controller) {
      detailLoading.value = false
    }
  }
}

function onDirectLookup() {
  const target = normalizeRoomIdInput(filters.keyword) || 'B2-B204'
  openRoomDetail(target)
}

function onLayoutVersionChange(nextVersion: number) {
  if (!selectedRoomId.value) return
  loadLayoutByVersion(selectedRoomId.value, nextVersion)
}

onMounted(() => {
  loadBuildings()
  loadRooms()
})

onBeforeUnmount(() => {
  listController?.abort()
  detailController?.abort()
  layoutController?.abort()
})
</script>

<template>
  <section class="page-card rooms-page">
    <div class="rooms-header">
      <div>
        <h1 class="page-title">教室管理与开放资格</h1>
        <p class="page-subtitle">
          UI-07 最小验收页（RESOURCE_ADMIN）：实时调用模块 A 楼栋、教室开放资格与无编号座位布局接口。
        </p>
      </div>
      <div class="header-stats">
        <span class="stat-chip">当前页 <strong>{{ filteredRooms.length }}</strong> 间</span>
        <span class="stat-chip stat-chip-ok">可自习 <strong>{{ availableCount }}</strong> 间</span>
      </div>
    </div>

    <form class="filter-bar" @submit.prevent="onSearch">
      <div class="filter-field">
        <label for="a-date">日期</label>
        <el-date-picker
          id="a-date"
          v-model="filters.date"
          type="date"
          value-format="YYYY-MM-DD"
          :clearable="false"
          size="small"
          style="width: 145px"
        />
      </div>
      <div class="filter-field">
        <label for="a-slot">节次</label>
        <el-select id="a-slot" v-model="filters.slot" size="small" style="width: 160px">
          <el-option
            v-for="opt in SLOT_OPTIONS"
            :key="opt.value"
            :label="opt.label"
            :value="opt.value"
          />
        </el-select>
      </div>
      <div class="filter-field">
        <label for="a-building">教学楼</label>
        <el-select
          id="a-building"
          v-model="filters.building"
          placeholder="全部教学楼"
          clearable
          size="small"
          style="width: 150px"
        >
          <el-option
            v-for="b in teachingBuildings"
            :key="b.buildingId"
            :label="`${b.buildingName}（${b.buildingId}）`"
            :value="b.buildingId"
          />
        </el-select>
      </div>
      <div class="filter-field filter-keyword">
        <label for="a-keyword">筛选 / 直查</label>
        <el-input
          id="a-keyword"
          v-model="filters.keyword"
          placeholder="输入教室号（如 B2-B204）"
          clearable
          size="small"
          style="width: 210px"
          @keyup.enter="onDirectLookup"
        />
      </div>
      <div class="filter-actions">
        <el-button type="primary" size="small" @click="onSearch">查询清单</el-button>
        <el-button size="small" @click="onDirectLookup">
          直查 {{ normalizeRoomIdInput(filters.keyword) || 'B2-B204' }}
        </el-button>
        <el-button size="small" @click="onReset">重置</el-button>
      </div>
    </form>

    <div v-if="snapshotVersion || listTraceId" class="meta-strip">
      <span>接口：<code>IF-A-01 GET /api/v1/resource/rooms</code></span>
      <span v-if="snapshotVersion">快照版本：<code>{{ snapshotVersion }}</code></span>
      <span v-if="listTraceId">traceId：<code>{{ listTraceId }}</code></span>
      <span v-if="buildings.length > 0">
        已载入楼栋：{{ buildings.length }} 栋（教学楼 {{ teachingBuildings.length }} 栋）
      </span>
    </div>

    <el-alert
      v-if="unavailableScopes.length > 0"
      type="warning"
      show-icon
      :closable="false"
      class="scope-alert"
    >
      <template #title>存在公告源暂不可用范围（{{ unavailableScopes.length }} 项）</template>
      <div class="scope-list">
        <span
          v-for="(scope, idx) in unavailableScopes"
          :key="`${scope.buildingId}-${scope.venueCategory}-${idx}`"
        >
          {{ scope.buildingId }} / {{ scope.venueCategory }}（{{ scope.date }} {{ scope.periodPair }}：{{
            eligibilityReasonLabel(scope.reason)
          }}）
        </span>
      </div>
    </el-alert>

    <AsyncPanel
      :loading="loading"
      :error="errorMessage"
      :empty="!loading && !errorMessage && filteredRooms.length === 0"
      empty-text="当前筛选条件下暂无教室记录"
      @retry="loadRooms"
    >
      <el-table :data="filteredRooms" stripe border size="small" style="width: 100%">
        <el-table-column prop="roomId" label="教室编号" min-width="110">
          <template #default="{ row }">
            <strong>{{ row.roomId }}</strong>
          </template>
        </el-table-column>
        <el-table-column label="所属楼栋" min-width="130">
          <template #default="{ row }">
            {{ row.buildingName }}
            <span class="muted">（{{ row.buildingId }}）</span>
          </template>
        </el-table-column>
        <el-table-column prop="floor" label="楼层" width="66" align="center">
          <template #default="{ row }">{{ row.floor }}F</template>
        </el-table-column>
        <el-table-column prop="venueCategory" label="场地类别" min-width="110" />
        <el-table-column label="自习资格" width="118">
          <template #default="{ row }">
            <el-tag :type="eligibilityTagType(row.eligibility)" size="small" effect="light">
              <span class="status-dot" aria-hidden="true" />
              {{ eligibilityLabel(row.eligibility) }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="状态原因" min-width="140">
          <template #default="{ row }">
            <span>{{ eligibilityReasonLabel(row.reason) }}</span>
            <el-tag
              v-if="row.temporarilyClosed"
              type="warning"
              size="small"
              effect="plain"
              style="margin-left: 6px"
            >
              临关
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="公告 / 规则版本" min-width="190">
          <template #default="{ row }">
            <div class="ver-cell">
              <span>公告：{{ row.noticeVersion || '—' }}</span>
              <span class="muted">规则：{{ row.ruleVersion }}</span>
            </div>
          </template>
        </el-table-column>
        <el-table-column label="有效时段（Asia/Shanghai）" min-width="190">
          <template #default="{ row }">
            <div v-if="row.validFrom || row.validTo" class="ver-cell">
              <span>起：{{ formatCampusTime(row.validFrom) }}</span>
              <span>止：{{ formatCampusTime(row.validTo) }}</span>
            </div>
            <span v-else class="muted">—</span>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="138" fixed="right" align="center">
          <template #default="{ row }">
            <el-button type="primary" link size="small" @click="openRoomDetail(row.roomId)">
              查看资格与布局
            </el-button>
          </template>
        </el-table-column>
      </el-table>

      <div class="pagination-row">
        <el-pagination
          :current-page="page"
          :page-size="pageSize"
          :page-sizes="[10, 20, 50]"
          :total="total"
          layout="total, sizes, prev, pager, next"
          background
          small
          @current-change="onPageChange"
          @size-change="onPageSizeChange"
        />
      </div>
    </AsyncPanel>

    <div v-if="buildings.length > 0" class="building-strip">
      <span class="muted">楼栋台账（IF-A-12）：</span>
      <el-tag
        v-for="b in buildings"
        :key="b.buildingId"
        size="small"
        type="info"
        effect="plain"
      >
        {{ b.buildingName }} · {{ buildingTypeLabel(b.buildingType) }}
      </el-tag>
    </div>

    <el-drawer
      v-model="drawerVisible"
      :title="`教室详情：${selectedRoomId}`"
      size="680px"
      destroy-on-close
    >
      <AsyncPanel
        :loading="detailLoading"
        :error="detailError"
        :empty="false"
        @retry="openRoomDetail(selectedRoomId)"
      >
        <div v-if="eligibilityDetail" class="drawer-section">
          <h2 class="section-title">单室实时资格校验（IF-A-02）</h2>
          <el-descriptions :column="2" border size="small">
            <el-descriptions-item label="教室编号">
              <strong>{{ eligibilityDetail.roomId }}</strong>
            </el-descriptions-item>
            <el-descriptions-item label="日期 / 节次">
              {{ eligibilityDetail.date }} · {{ eligibilityDetail.slot }}（{{ eligibilityDetail.periodPair }}）
            </el-descriptions-item>
            <el-descriptions-item label="自习资格">
              <el-tag :type="eligibilityTagType(eligibilityDetail.eligibility)" size="small">
                <span class="status-dot" aria-hidden="true" />
                {{ eligibilityLabel(eligibilityDetail.eligibility) }}
              </el-tag>
            </el-descriptions-item>
            <el-descriptions-item label="原因说明">
              {{ eligibilityReasonLabel(eligibilityDetail.reason) }}
              <span v-if="eligibilityDetail.reason" class="muted">
                （{{ eligibilityDetail.reason }}）
              </span>
            </el-descriptions-item>
            <el-descriptions-item label="公告版本">
              {{ eligibilityDetail.noticeVersion || '—' }}
            </el-descriptions-item>
            <el-descriptions-item label="规则版本">
              {{ eligibilityDetail.ruleVersion }}
            </el-descriptions-item>
            <el-descriptions-item label="有效起时">
              {{ formatCampusTime(eligibilityDetail.validFrom) }}
            </el-descriptions-item>
            <el-descriptions-item label="有效止时">
              {{ formatCampusTime(eligibilityDetail.validTo) }}
            </el-descriptions-item>
            <el-descriptions-item label="traceId" :span="2">
              <code>{{ detailTraceId || '—' }}</code>
            </el-descriptions-item>
          </el-descriptions>
        </div>

        <div class="drawer-section">
          <div class="section-header">
            <h2 class="section-title">座位布局与版本历史（A-API-15 / IF-A-03）</h2>
            <el-select
              v-if="layoutHistory.length > 0"
              :model-value="selectedLayoutVersion"
              size="small"
              style="width: 210px"
              @change="onLayoutVersionChange"
            >
              <el-option
                v-for="item in layoutHistory"
                :key="item.layoutVersion"
                :label="`v${item.layoutVersion} · ${item.capacity}座（${layoutStatusLabel(item.status)}）`"
                :value="item.layoutVersion"
              />
            </el-select>
          </div>

          <el-alert
            type="info"
            :closable="false"
            show-icon
            title="内部位置标识 posId 仅资源管理员与内部服务可见，学生端严禁展示。"
            class="posid-alert"
          />

          <AsyncPanel
            :loading="layoutLoading"
            :error="layoutError"
            :empty="!layoutLoading && !layoutError && !layoutDetail"
            :empty-text="layoutEmptyMessage || '该教室尚未发布座位布局'"
            @retry="loadLayoutByVersion(selectedRoomId, selectedLayoutVersion)"
          >
            <template v-if="layoutDetail">
              <div class="layout-meta">
                <span>布局版本：<strong>v{{ layoutDetail.layoutVersion }}</strong></span>
                <span>座位数：<strong>{{ layoutDetail.capacity }}</strong></span>
                <span>逻辑网格：<strong>{{ layoutDetail.gridRows }} × {{ layoutDetail.gridCols }}</strong></span>
                <span>发布时间：{{ formatCampusTime(layoutDetail.publishedAt) }}</span>
              </div>

              <div class="svg-wrapper">
                <svg
                  viewBox="0 0 640 360"
                  class="seat-svg"
                  role="img"
                  :aria-label="`${layoutDetail.roomId} 第 ${layoutDetail.layoutVersion} 版无编号座位俯视图`"
                >
                  <rect x="8" y="8" width="624" height="344" rx="10" fill="#f8fafc" stroke="#cbd5e1" />
                  <rect x="190" y="20" width="260" height="24" rx="6" fill="#245b91" opacity="0.14" stroke="#245b91" />
                  <text x="320" y="36" text-anchor="middle" font-size="12" fill="#245b91" font-weight="600">
                    讲台方向（俯视基准坐标 · 无编号）
                  </text>
                  <g v-for="seat in seatPoints" :key="seat.posId">
                    <rect
                      :x="seat.px - 14"
                      :y="seat.py - 11"
                      width="28"
                      height="22"
                      rx="5"
                      fill="#e6f4ea"
                      stroke="#18794e"
                      stroke-width="1.5"
                    />
                    <text
                      :x="seat.px"
                      :y="seat.py + 4"
                      text-anchor="middle"
                      font-size="9"
                      fill="#18794e"
                      font-weight="600"
                    >
                      {{ seat.row }}-{{ seat.col }}
                    </text>
                    <title>第 {{ seat.row }} 排 第 {{ seat.col }} 列 · posId={{ seat.posId }}</title>
                  </g>
                </svg>
              </div>

              <el-table
                :data="layoutDetail.seats"
                border
                size="small"
                max-height="240"
                style="width: 100%"
              >
                <el-table-column prop="row" label="排" width="52" align="center" />
                <el-table-column prop="col" label="列" width="52" align="center" />
                <el-table-column prop="x" label="相对 X" width="84" />
                <el-table-column prop="y" label="相对 Y" width="84" />
                <el-table-column prop="posId" label="内部位置 ID（posId）" min-width="170">
                  <template #default="{ row }">
                    <code>{{ row.posId }}</code>
                  </template>
                </el-table-column>
                <el-table-column label="承接前版 ID" min-width="140">
                  <template #default="{ row }">
                    <code v-if="row.prevPosId">{{ row.prevPosId }}</code>
                    <span v-else class="muted">—</span>
                  </template>
                </el-table-column>
              </el-table>
            </template>
          </AsyncPanel>
        </div>
      </AsyncPanel>
    </el-drawer>
  </section>
</template>

<style scoped>
.rooms-header {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  gap: 16px;
  flex-wrap: wrap;
}
.header-stats {
  display: flex;
  gap: 8px;
  align-items: center;
}
.stat-chip {
  font-size: 13px;
  padding: 4px 10px;
  border-radius: 999px;
  background: #f1f5f9;
  color: var(--c-text);
  border: 1px solid var(--c-border);
}
.stat-chip-ok {
  background: #ecfdf3;
  border-color: #abefc6;
  color: var(--c-free);
}
.filter-bar {
  display: flex;
  flex-wrap: wrap;
  gap: 12px;
  align-items: flex-end;
  padding: 12px 14px;
  margin-bottom: 12px;
  background: #f8fafc;
  border: 1px solid var(--c-border);
  border-radius: 6px;
}
.filter-field {
  display: flex;
  flex-direction: column;
  gap: 4px;
  font-size: 12px;
  color: var(--c-muted);
}
.filter-actions {
  display: flex;
  gap: 8px;
  align-items: center;
}
.meta-strip {
  display: flex;
  flex-wrap: wrap;
  gap: 14px;
  font-size: 12px;
  color: var(--c-muted);
  margin-bottom: 12px;
}
.meta-strip code {
  color: var(--c-text);
  background: #f1f5f9;
  padding: 1px 4px;
  border-radius: 4px;
}
.scope-alert {
  margin-bottom: 12px;
}
.scope-list {
  display: flex;
  flex-direction: column;
  gap: 2px;
  font-size: 12px;
}
.ver-cell {
  display: flex;
  flex-direction: column;
  font-size: 12px;
  line-height: 1.4;
}
.pagination-row {
  display: flex;
  justify-content: flex-end;
  margin-top: 14px;
}
.building-strip {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  align-items: center;
  margin-top: 14px;
  padding-top: 12px;
  border-top: 1px dashed var(--c-border);
  font-size: 12px;
}
.drawer-section {
  margin-bottom: 20px;
}
.section-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
  margin-bottom: 8px;
}
.section-title {
  margin: 0 0 8px;
  font-size: 15px;
  color: var(--c-text);
}
.section-header .section-title {
  margin-bottom: 0;
}
.posid-alert {
  margin-bottom: 10px;
}
.layout-meta {
  display: flex;
  flex-wrap: wrap;
  gap: 14px;
  font-size: 12px;
  color: var(--c-muted);
  margin-bottom: 10px;
}
.svg-wrapper {
  margin-bottom: 12px;
}
.seat-svg {
  width: 100%;
  height: auto;
  display: block;
}
</style>
