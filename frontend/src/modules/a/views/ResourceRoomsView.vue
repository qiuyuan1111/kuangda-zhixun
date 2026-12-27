<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import { readCatalog, videoBindings } from '../catalog'
import {fixedRoster, listedText, pairFor, readSchool, schoolIndex, type School} from '../school'
import { rooms as layouts, shortTime } from '@/studio/context'
import { ApiError } from '@/api/client'
import AsyncPanel from '@/components/AsyncPanel.vue'
import {
  createBuilding,
  createClassroom,
  getRoomEligibility,
  getRoomLayout,
  listBuildings,
  listRoomLayouts,
  listRooms,
  patchBuildingStatus,
  patchRoomStatus,
  publishRoomLayout,
  SLOT_OPTIONS,
  todayInCampus,
  type BuildingItem,
  type LayoutHistoryItem,
  type PatchRoomStatusRequest,
  type RoomEligibilityDetail,
  type RoomEligibilityItem,
  type RoomLayoutDetail,
  type UnavailableScopeItem,
} from '../api'
import {
  buildingTypeLabel,
  buildGridSeatPositions,
  eligibilityLabel,
  eligibilityReasonLabel,
  extractConflictVersion,
  filterRoomsByKeyword,
  formatCampusTime,
  layoutStatusLabel,
  normalizeRoomIdInput,
  parseAisleCols,
  seatPointPercent,
  validatePatchRoomForm,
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
const video = videoBindings()
const school = ref<School>()
const schoolWarning = ref('')
const selectedPeriod = ref({date:filters.date,slot:filters.slot})
const lookup=computed(()=>schoolIndex(school.value,selectedPeriod.value.date,selectedPeriod.value.slot))
const academicRooms=computed(()=>matching.value.filter(row=>lookup.value.get(row.roomId)?.listed))
type RoomFilter = 'all' | 'available' | 'school'
const scope = ref<RoomFilter>('all')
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

type PatchAction = 'TEMP_CLOSE' | 'RESTORE_CLOSE' | 'DISABLE_ROOM' | 'ENABLE_ROOM'
const roomVersionCache = ref<Record<string, number>>({})
const patchForm = reactive<{
  action: PatchAction
  version: number
  closeReason: string
}>({
  action: 'TEMP_CLOSE',
  version: 1,
  closeReason: '',
})
const patchSubmitting = ref(false)
const patchSuccessMessage = ref('')
const patchErrorMessage = ref('')
const patchConflictVersion = ref<number | null>(null)

// 楼栋管理抽屉状态（A-API-13 / IF-A-08）
const buildingDrawerVisible = ref(false)
const buildingVersionCache = ref<Record<string, number>>({})
const buildingCreateForm = reactive({
  buildingId: '',
  buildingName: '',
  buildingType: 'TEACHING' as 'TEACHING' | 'DORM' | 'CANTEEN',
  academicBuildingCode: '',
  campus: '南湖校区',
})
const buildingCreateSubmitting = ref(false)
const buildingCreateError = ref('')
const buildingCreateSuccess = ref('')
const buildingPatchForm = reactive({
  buildingId: '',
  enabled: false,
  version: 1,
  reason: '',
})
const buildingPatchSubmitting = ref(false)
const buildingPatchError = ref('')
const buildingPatchSuccess = ref('')

// 新增教室弹窗状态（A-API-14）
const roomCreateVisible = ref(false)
const roomCreateSubmitting = ref(false)
const roomCreateError = ref('')
const roomCreateForm = reactive({
  buildingId: 'B2',
  floor: 1,
  roomNo: '',
  academicVenueName: '',
  venueCategory: '公用多媒体',
})

// 发布新版布局弹窗状态（A-API-16）
const layoutPublishVisible = ref(false)
const layoutPublishSubmitting = ref(false)
const layoutPublishError = ref('')
const layoutPublishForm = reactive({
  baseLayoutVersion: null as number | null,
  gridRows: 6,
  gridCols: 10,
  aisleColsRaw: '3,8',
  changeSummary: '',
})

const previewPublishSeats = computed(() => {
  if (!selectedRoomId.value) return { seats: [], error: '' }
  try {
    const aisles = parseAisleCols(layoutPublishForm.aisleColsRaw, layoutPublishForm.gridCols)
    const nextVersion = (layoutPublishForm.baseLayoutVersion ?? 0) + 1
    const seats = buildGridSeatPositions({
      roomId: selectedRoomId.value,
      gridRows: layoutPublishForm.gridRows,
      gridCols: layoutPublishForm.gridCols,
      nextVersion,
      aisleCols: aisles,
      prevSeats: layoutDetail.value?.seats,
      prevGridRows: layoutDetail.value?.gridRows,
      prevGridCols: layoutDetail.value?.gridCols,
    })
    return { seats, error: '' }
  } catch (cause) {
    return { seats: [], error: cause instanceof Error ? cause.message : '网格参数非法' }
  }
})

const derivedNewRoomId = computed(() => {
  const b = roomCreateForm.buildingId.trim().toUpperCase()
  const r = roomCreateForm.roomNo.trim().toUpperCase()
  return b && r ? `${b}-${r}` : ''
})

function openBuildingDrawer() {
  buildingCreateError.value = ''
  buildingCreateSuccess.value = ''
  buildingPatchError.value = ''
  buildingPatchSuccess.value = ''
  if (!buildingPatchForm.buildingId && buildings.value.length > 0) {
    const first = buildings.value[0]!
    buildingPatchForm.buildingId = first.buildingId
    buildingPatchForm.version = buildingVersionCache.value[first.buildingId] ?? 1
  }
  buildingDrawerVisible.value = true
  void loadBuildings()
}

function onSelectBuildingForPatch(buildingId: string) {
  buildingPatchForm.buildingId = buildingId
  buildingPatchForm.version = buildingVersionCache.value[buildingId] ?? 1
  buildingPatchError.value = ''
  buildingPatchSuccess.value = ''
}

async function submitCreateBuilding() {
  buildingCreateError.value = ''
  buildingCreateSuccess.value = ''
  if (!buildingCreateForm.buildingId.trim() || !buildingCreateForm.buildingName.trim()) {
    buildingCreateError.value = '请填写楼栋编号与名称'
    return
  }
  buildingCreateSubmitting.value = true
  try {
    const res = await createBuilding({
      buildingId: buildingCreateForm.buildingId,
      buildingName: buildingCreateForm.buildingName,
      buildingType: buildingCreateForm.buildingType,
      academicBuildingCode: buildingCreateForm.academicBuildingCode || undefined,
      campus: buildingCreateForm.campus || undefined,
    })
    buildingVersionCache.value[res.data.buildingId] = res.data.version
    buildingCreateSuccess.value = `楼栋 ${res.data.buildingId}（${res.data.buildingName}）已创建，version=${res.data.version}`
    buildingCreateForm.buildingId = ''
    buildingCreateForm.buildingName = ''
    buildingCreateForm.academicBuildingCode = ''
    await loadBuildings()
  } catch (error) {
    buildingCreateError.value = errorText(error)
  } finally {
    buildingCreateSubmitting.value = false
  }
}

async function submitPatchBuilding() {
  buildingPatchError.value = ''
  buildingPatchSuccess.value = ''
  if (!buildingPatchForm.buildingId) {
    buildingPatchError.value = '请选择待操作楼栋'
    return
  }
  if (!Number.isInteger(buildingPatchForm.version) || buildingPatchForm.version < 1) {
    buildingPatchError.value = '乐观锁 version 必须为大于等于 1 的整数'
    return
  }
  buildingPatchSubmitting.value = true
  try {
    const res = await patchBuildingStatus(buildingPatchForm.buildingId, {
      enabled: buildingPatchForm.enabled,
      version: buildingPatchForm.version,
      reason: buildingPatchForm.reason || undefined,
    })
    buildingVersionCache.value[res.data.buildingId] = res.data.version
    buildingPatchForm.version = res.data.version
    buildingPatchSuccess.value = `楼栋 ${res.data.buildingId} 已${res.data.enabled ? '启用' : '停用'}，当前 version=${res.data.version}`
    await Promise.all([loadBuildings(), loadRooms()])
  } catch (error) {
    buildingPatchError.value = errorText(error)
    if (error instanceof ApiError && error.code === 40901) {
      const conflictVer = extractConflictVersion(error.message)
      if (conflictVer !== null) {
        buildingPatchForm.version = conflictVer
        buildingVersionCache.value[buildingPatchForm.buildingId] = conflictVer
      }
    }
  } finally {
    buildingPatchSubmitting.value = false
  }
}

function openCreateRoomDialog() {
  roomCreateError.value = ''
  roomCreateForm.buildingId = teachingBuildings.value[0]?.buildingId ?? 'B2'
  roomCreateForm.floor = 1
  roomCreateForm.roomNo = ''
  roomCreateForm.academicVenueName = ''
  roomCreateForm.venueCategory = '公用多媒体'
  roomCreateVisible.value = true
}

function syncSuggestedVenueName() {
  const b = roomCreateForm.buildingId.trim().toUpperCase()
  const r = roomCreateForm.roomNo.trim().toUpperCase()
  if (!b || !r) return
  const bMatch = /^B(\d{1,2})$/.exec(b)
  const prefix = bMatch ? `博${Number(bMatch[1])}` : b
  roomCreateForm.academicVenueName = `${prefix}-${r}`
}

async function submitCreateRoom() {
  roomCreateError.value = ''
  const roomId = derivedNewRoomId.value
  if (!roomId || !roomCreateForm.academicVenueName.trim() || !roomCreateForm.venueCategory.trim()) {
    roomCreateError.value = '请完整填写楼栋、教室号、教务场地名与场地类别'
    return
  }
  roomCreateSubmitting.value = true
  try {
    await createClassroom({
      roomId,
      buildingId: roomCreateForm.buildingId,
      floor: Number(roomCreateForm.floor),
      roomNo: roomCreateForm.roomNo.trim().toUpperCase(),
      academicVenueName: roomCreateForm.academicVenueName.trim(),
      venueCategory: roomCreateForm.venueCategory.trim(),
    })
    roomCreateVisible.value = false
    await loadRooms()
  } catch (error) {
    roomCreateError.value = errorText(error)
  } finally {
    roomCreateSubmitting.value = false
  }
}

function openPublishLayoutDialog() {
  layoutPublishError.value = ''
  const current = layoutDetail.value
  layoutPublishForm.baseLayoutVersion = current?.layoutVersion ?? null
  layoutPublishForm.gridRows = current?.gridRows ?? 6
  layoutPublishForm.gridCols = current?.gridCols ?? 10
  layoutPublishForm.aisleColsRaw = current ? '' : '3,8'
  layoutPublishForm.changeSummary = ''
  layoutPublishVisible.value = true
}

async function submitPublishLayout() {
  if (!selectedRoomId.value) return
  layoutPublishError.value = ''
  if (previewPublishSeats.value.error) {
    layoutPublishError.value = previewPublishSeats.value.error
    return
  }
  if (previewPublishSeats.value.seats.length === 0) {
    layoutPublishError.value = '请生成至少 1 个座位点位'
    return
  }
  if (!layoutPublishForm.changeSummary.trim()) {
    layoutPublishError.value = '请填写本次布局变更摘要'
    return
  }
  layoutPublishSubmitting.value = true
  try {
    const res = await publishRoomLayout(selectedRoomId.value, {
      baseLayoutVersion: layoutPublishForm.baseLayoutVersion,
      gridRows: Number(layoutPublishForm.gridRows),
      gridCols: Number(layoutPublishForm.gridCols),
      changeSummary: layoutPublishForm.changeSummary.trim(),
      seats: previewPublishSeats.value.seats,
    })
    layoutPublishVisible.value = false
    const historyRes = await listRoomLayouts(selectedRoomId.value)
    layoutHistory.value = historyRes.data.items
    selectedLayoutVersion.value = res.data.layoutVersion
    await loadLayoutByVersion(selectedRoomId.value, res.data.layoutVersion)
  } catch (error) {
    layoutPublishError.value = errorText(error)
  } finally {
    layoutPublishSubmitting.value = false
  }
}

let listController: AbortController | null = null
let detailController: AbortController | null = null
let layoutController: AbortController | null = null

const teachingBuildings = computed(() =>
  buildings.value.filter((item) => item.buildingType === 'TEACHING'),
)

const matching = computed(() => filterRoomsByKeyword(rooms.value, filters.keyword))
const availableRooms = computed(() => matching.value.filter(r => r.eligibility === 'AVAILABLE' && !r.temporarilyClosed))
const filteredRooms = computed(() => scope.value === 'school' ? academicRooms.value :
  scope.value === 'available' ? availableRooms.value : matching.value)
const pageRows = computed(() => filteredRooms.value.slice((page.value - 1) * pageSize.value, page.value * pageSize.value))

function selectScope(value: RoomFilter) {
  scope.value = value
  page.value = 1
}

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
    const params = { date: filters.date, slot: filters.slot, building: filters.building || undefined }
    const selected = pairFor(params.slot)
    const [result, comparison] = await Promise.all([
      readCatalog(index => listRooms({ ...params, page: index, pageSize: 100 }, controller.signal)),
      video.size && selected ? readSchool(video,params.date,selected,controller.signal).catch(()=>null) : undefined
    ])
    if (controller.signal.aborted) return
    selectedPeriod.value = {date:params.date,slot:params.slot}
    school.value = comparison ?? undefined
    schoolWarning.value = comparison===null ? '教务名单暂时不可用' : ''
    rooms.value = fixedRoster(result.items,video)
    if(scope.value==='school' && !lookup.value.size)scope.value='all'
    unavailableScopes.value = result.unavailableScopes
    snapshotVersion.value = result.snapshotVersion
    listTraceId.value = result.traceId
    page.value = Math.min(page.value, Math.max(1, Math.ceil(filteredRooms.value.length / pageSize.value)))
  } catch (error) {
    if (controller.signal.aborted || isAbortError(error)) return
    rooms.value = []
    school.value = undefined
    unavailableScopes.value = []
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
  selectScope('all')
  loadRooms()
}

function onPageChange(nextPage: number) {
  page.value = nextPage
}

function onPageSizeChange(nextSize: number) {
  pageSize.value = nextSize
  page.value = 1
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
  if (!roomId || (video.size && !video.has(roomId))) return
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
  patchForm.version = roomVersionCache.value[roomId] ?? 1
  patchForm.closeReason = ''
  patchSuccessMessage.value = ''
  patchErrorMessage.value = ''
  patchConflictVersion.value = null

  try {
    const [eligResult, historyResult] = await Promise.all([
      getRoomEligibility(roomId, selectedPeriod.value.date, selectedPeriod.value.slot, controller.signal),
      listRoomLayouts(roomId, controller.signal),
    ])
    eligibilityDetail.value = eligResult.data
    patchForm.action = eligResult.data.reason === 'CLOSED'
      ? 'RESTORE_CLOSE'
      : eligResult.data.reason === 'DISABLED'
        ? 'ENABLE_ROOM'
        : 'TEMP_CLOSE'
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
  const target = normalizeRoomIdInput(filters.keyword)
  if (matching.value.length === 1) openRoomDetail(matching.value[0]!.roomId)
  else if (target && (!video.size || video.has(target))) openRoomDetail(target)
}

function onLayoutVersionChange(nextVersion: number) {
  if (!selectedRoomId.value) return
  loadLayoutByVersion(selectedRoomId.value, nextVersion)
}

function buildPatchPayload(): PatchRoomStatusRequest {
  const version = Number(patchForm.version)
  if (patchForm.action === 'TEMP_CLOSE') {
    return {
      version,
      temporarilyClosed: true,
      closeReason: patchForm.closeReason.trim() || undefined,
    }
  }
  if (patchForm.action === 'RESTORE_CLOSE') {
    return { version, temporarilyClosed: false }
  }
  if (patchForm.action === 'DISABLE_ROOM') {
    return { version, enabled: false }
  }
  return { version, enabled: true }
}

function syncConflictVersion() {
  if (patchConflictVersion.value === null) return
  patchForm.version = patchConflictVersion.value
  if (selectedRoomId.value) {
    roomVersionCache.value = {
      ...roomVersionCache.value,
      [selectedRoomId.value]: patchConflictVersion.value,
    }
  }
  patchConflictVersion.value = null
  patchErrorMessage.value = ''
}

async function onSubmitPatchStatus() {
  const roomId = selectedRoomId.value
  if (!roomId) return
  const payload = buildPatchPayload()
  const validationError = validatePatchRoomForm(payload)
  if (validationError) {
    patchErrorMessage.value = validationError
    patchSuccessMessage.value = ''
    patchConflictVersion.value = null
    return
  }

  patchSubmitting.value = true
  patchSuccessMessage.value = ''
  patchErrorMessage.value = ''
  patchConflictVersion.value = null
  try {
    const patchRes = await patchRoomStatus(roomId, payload)
    roomVersionCache.value = {
      ...roomVersionCache.value,
      [roomId]: patchRes.data.version,
    }
    patchForm.version = patchRes.data.version
    // T-037: 禁止乐观标为可用；提交 IF-A-09 后立即重调 IF-A-02 与 IF-A-01 以服务端完整重判结果为准
    const [latestElig] = await Promise.all([
      getRoomEligibility(roomId, filters.date, filters.slot),
      loadRooms(),
    ])
    eligibilityDetail.value = latestElig.data
    detailTraceId.value = latestElig.envelope.traceId
    patchSuccessMessage.value = `变更已保存，当前${eligibilityLabel(latestElig.data.eligibility)}（${eligibilityReasonLabel(latestElig.data.reason)}）`
  } catch (error) {
    patchErrorMessage.value = errorText(error)
    if (error instanceof ApiError && error.code === 40901) {
      patchConflictVersion.value = extractConflictVersion(error.message)
    }
  } finally {
    patchSubmitting.value = false
  }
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
        <h1 class="page-title">{{ video.size ? '十路教室' : '教室管理' }}</h1>
        <p class="page-subtitle">
          <template v-if="video.size">这里只管理已接视频的 {{ video.size }} 间教室。其他教室请查看教务采集。</template>
          <template v-else>按教学楼与节次查看开放情况，点进教室可查看座位布局或临时关闭教室。</template>
        </p>
      </div>
      <div class="header-stats" role="group" aria-label="教室范围">
        <template v-if="!video.size">
          <el-button size="small" @click="openBuildingDrawer">楼栋管理</el-button>
          <el-button size="small" type="primary" @click="openCreateRoomDialog">新增教室</el-button>
        </template>
        <button class="stat-chip" :aria-pressed="scope==='all'" @click="selectScope('all')">{{video.size ? '已绑视频' : '全部教室'}} <strong>{{ matching.length }}</strong></button>
        <button class="stat-chip" :aria-pressed="scope==='available'" @click="selectScope('available')">{{video.size?'演示开放':'本节可自习'}} <strong>{{ availableRooms.length }}</strong></button>
        <button v-if="video.size" class="stat-chip" :disabled="!lookup.size" :aria-pressed="scope==='school'" @click="selectScope('school')">教务空闲 <strong>{{ lookup.size ? academicRooms.length : '—' }}</strong></button>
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

          style="width: 148px"
        />
      </div>
      <div class="filter-field">
        <label for="a-slot">节次</label>
        <el-select id="a-slot" v-model="filters.slot"  style="width: 160px">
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
        <label for="a-keyword">教室搜索</label>
        <el-input
          id="a-keyword"
          v-model="filters.keyword"
          placeholder="输入教室号（如 B2-B204）"
          clearable

          style="width: 210px"
          @input="page = 1"
        />
      </div>
      <div class="filter-actions">
        <el-button type="primary"  @click="onSearch">查询教室</el-button>
        <el-button  @click="onDirectLookup" :disabled="!filters.keyword.trim() || (!!video.size && matching.length!==1 && !video.has(normalizeRoomIdInput(filters.keyword)))">
          打开详情
        </el-button>
        <el-button  @click="onReset">重置</el-button>
      </div>
    </form>

    <div v-if="video.size" class="school-readout">
      <span v-if="lookup.size">第 {{school?.pair}} 节 · 教务空闲名单采集于 {{shortTime(school?.captured)}}，演示开放按本地公告。</span>
      <span v-else>{{schoolWarning || '所选日期和节次暂无教务记录'}}，演示开放按本地公告。</span>
      <router-link to="/admin/resource/collection">查看全部空闲教室 →</router-link>
    </div>
    <el-alert
      v-if="!video.size && unavailableScopes.length > 0"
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
      <el-table :data="pageRows"  style="width: 100%">
        <el-table-column prop="roomId" label="教室编号" min-width="123">
          <template #default="{ row }">
            <strong>{{ row.roomId }}</strong>
            <small class="clip-id" v-if="video.has(row.roomId)">视频 {{ video.get(row.roomId) }}</small>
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
        <el-table-column v-if="video.size" label="视频布局" width="107">
          <template #default="{ row }">{{layouts[row.roomId]?.capacity ?? '—'}} 座</template>
        </el-table-column>
        <el-table-column v-else prop="venueCategory" label="场地类别" min-width="110" />
        <el-table-column v-if="video.size" label="教务空闲名单" min-width="126">
          <template #default="{ row }">
            <span class="school-tag" :class="{listed:lookup.get(row.roomId)?.listed}">{{listedText(lookup.get(row.roomId))}}</span>
          </template>
        </el-table-column>
        <el-table-column :label="video.size?'演示开放':'自习资格'" width="118">
          <template #default="{ row }">
            <span v-if="video.size" class="chip" :class="{gray:row.eligibility!=='AVAILABLE'||row.temporarilyClosed}">
              <i class="dot"/>{{ row.eligibility==='AVAILABLE' && !row.temporarilyClosed ? '已开放' : '未开放' }}
            </span>
            <el-tag v-else :type="eligibilityTagType(row.eligibility)" size="small" effect="light">
              <span class="status-dot" aria-hidden="true" />
              {{ eligibilityLabel(row.eligibility) }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column v-if="!video.size || pageRows.some(row=>row.temporarilyClosed||row.eligibility!=='AVAILABLE')" label="状态原因" min-width="140">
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
        <el-table-column v-if="!video.size" label="公告 / 规则版本" min-width="146">
          <template #default="{ row }">
            <div class="ver-cell">
              <span>公告：{{ row.noticeVersion || '—' }}</span>
              <span class="muted">规则：{{ row.ruleVersion }}</span>
            </div>
          </template>
        </el-table-column>
        <el-table-column v-if="!video.size" label="有效时段（Asia/Shanghai）" min-width="146">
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
              查看详情
            </el-button>
          </template>
        </el-table-column>
      </el-table>

      <div v-if="filteredRooms.length>10" class="pagination-row">
        <el-pagination
          :current-page="page"
          :page-size="pageSize"
          :page-sizes="[10, 20, 50]"
          :total="filteredRooms.length"
          layout="total, sizes, prev, pager, next"
          background
          small
          @current-change="onPageChange"
          @size-change="onPageSizeChange"
        />
      </div>
    </AsyncPanel>

    <details class="muted small">
      <summary>查看楼栋与查询记录</summary>
      <p v-for="b in buildings" :key="b.buildingId">{{ b.buildingName }}　{{ buildingTypeLabel(b.buildingType) }}</p>
      <p>快照 {{snapshotVersion}} · 请求号 {{listTraceId}}</p>
    </details>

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
          <h2 class="section-title">教室开放情况</h2>
          <el-descriptions :column="2" border size="small">
            <el-descriptions-item label="教室编号">
              <strong>{{ eligibilityDetail.roomId }}</strong>
            </el-descriptions-item>
            <el-descriptions-item label="日期 / 节次">
              {{ eligibilityDetail.date }} · {{ eligibilityDetail.slot }}（{{ eligibilityDetail.periodPair }}）
            </el-descriptions-item>
            <el-descriptions-item v-if="video.size" label="教务空闲名单">{{listedText(lookup.get(selectedRoomId))}}</el-descriptions-item>
            <el-descriptions-item :label="video.size?'演示开放':'自习资格'">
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

        <div v-if="eligibilityDetail" class="drawer-section">
          <h2 class="section-title">变更开放状态</h2>
          <el-alert
            type="warning"
            :closable="false"
            show-icon
            title="恢复开放后，系统将重新核对公告和开放时段。"
            class="posid-alert"
          />

          <form class="patch-form" @submit.prevent="onSubmitPatchStatus">
            <div class="patch-row">
              <div class="filter-field">
                <label for="a-patch-action">变更动作</label>
                <el-select
                  id="a-patch-action"
                  v-model="patchForm.action"
                  size="small"
                  style="width: 170px"
                >
                  <el-option label="临时关闭教室" value="TEMP_CLOSE" />
                  <el-option label="解除临时关闭" value="RESTORE_CLOSE" />
                  <el-option label="停用教室" value="DISABLE_ROOM" />
                  <el-option label="启用教室" value="ENABLE_ROOM" />
                </el-select>
              </div>
              <div class="filter-field">
                <label for="a-patch-version">乐观锁 version</label>
                <el-input-number
                  id="a-patch-version"
                  v-model="patchForm.version"
                  :min="1"
                  :step="1"
                  :precision="0"
                  size="small"
                  style="width: 120px"
                />
              </div>
              <div v-if="patchForm.action === 'TEMP_CLOSE'" class="filter-field patch-reason-field">
                <label for="a-patch-reason">关闭原因（可选）</label>
                <el-input
                  id="a-patch-reason"
                  v-model="patchForm.closeReason"
                  placeholder="如：临时检修 / 考场占用"
                  maxlength="255"
                  clearable
                  size="small"
                  style="width: 210px"
                />
              </div>
            </div>
            <div class="patch-hint muted">
              若版本不一致，可同步最新版本后重试。
            </div>
            <div class="patch-actions">
              <el-button
                type="primary"
                size="small"
                :loading="patchSubmitting"
                native-type="submit"
              >
                保存变更
              </el-button>
              <el-button
                v-if="patchConflictVersion !== null"
                type="warning"
                plain
                size="small"
                @click="syncConflictVersion"
              >
                同步当前版本 v{{ patchConflictVersion }}
              </el-button>
            </div>
          </form>

          <el-alert
            v-if="patchSuccessMessage"
            type="success"
            :closable="false"
            show-icon
            :title="patchSuccessMessage"
            class="patch-feedback"
          />
          <el-alert
            v-if="patchErrorMessage"
            type="error"
            :closable="false"
            show-icon
            :title="patchErrorMessage"
            class="patch-feedback"
          />
        </div>

        <div class="drawer-section">
          <div class="section-header">
            <h2 class="section-title">座位布局与历史版本</h2>
            <div class="layout-header-actions">
              <el-button
                v-if="!video.size"
                size="small"
                type="primary"
                plain
                @click="openPublishLayoutDialog"
              >
                发布新版布局
              </el-button>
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
          </div>

          <el-alert
            type="info"
            :closable="false"
            show-icon
            title="点位仅供管理员核对布局。"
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
                  <rect
                    x="8"
                    y="8"
                    width="624"
                    height="344"
                    rx="10"
                    class="svg-canvas"
                  />
                  <rect
                    x="190"
                    y="20"
                    width="260"
                    height="24"
                    rx="6"
                    class="svg-podium"
                  />
                  <text
                    x="320"
                    y="36"
                    text-anchor="middle"
                    font-size="12"
                    font-weight="600"
                    class="svg-podium-text"
                  >
                    讲台方向（俯视基准坐标 · 无编号）
                  </text>
                  <g v-for="seat in seatPoints" :key="seat.posId">
                    <rect
                      :x="seat.px - 14"
                      :y="seat.py - 11"
                      width="28"
                      height="22"
                      rx="5"
                      class="svg-seat"
                      stroke-width="1.5"
                    />
                    <text
                      :x="seat.px"
                      :y="seat.py + 4"
                      text-anchor="middle"
                      font-size="9"
                      font-weight="600"
                      class="svg-seat-text"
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

    <!-- 楼栋管理抽屉（IF-A-12 / A-API-13 / IF-A-08） -->
    <el-drawer
      v-model="buildingDrawerVisible"
      title="楼栋管理（建档与启停）"
      size="min(620px, 96vw)"
      destroy-on-close
    >
      <div class="drawer-section">
        <h2 class="section-title">当前楼栋清单（{{ buildings.length }}）</h2>
        <el-table :data="buildings" border size="small" max-height="220">
          <el-table-column prop="buildingId" label="编号" width="110" />
          <el-table-column prop="buildingName" label="名称" min-width="140" />
          <el-table-column label="类型" width="90">
            <template #default="{ row }">{{ buildingTypeLabel(row.buildingType) }}</template>
          </el-table-column>
          <el-table-column label="操作" width="84">
            <template #default="{ row }">
              <el-button link type="primary" size="small" @click="onSelectBuildingForPatch(row.buildingId)">
                启停
              </el-button>
            </template>
          </el-table-column>
        </el-table>
      </div>

      <div class="drawer-section">
        <h2 class="section-title">新增楼栋（A-API-13）</h2>
        <el-alert v-if="buildingCreateError" type="error" :closable="false" show-icon :title="buildingCreateError" class="patch-feedback" />
        <el-alert v-if="buildingCreateSuccess" type="success" :closable="false" show-icon :title="buildingCreateSuccess" class="patch-feedback" />
        <el-form label-width="112px" class="mgmt-form" @submit.prevent="submitCreateBuilding">
          <el-form-item label="楼栋编号" required>
            <el-input v-model="buildingCreateForm.buildingId" placeholder="如 B6 或 DORM-NEW" maxlength="16" />
          </el-form-item>
          <el-form-item label="楼栋名称" required>
            <el-input v-model="buildingCreateForm.buildingName" placeholder="如 博学楼6号楼" maxlength="64" />
          </el-form-item>
          <el-form-item label="楼栋类型" required>
            <el-select v-model="buildingCreateForm.buildingType" style="width: 180px">
              <el-option value="TEACHING" label="教学楼（TEACHING）" />
              <el-option value="DORM" label="宿舍（DORM）" />
              <el-option value="CANTEEN" label="食堂（CANTEEN）" />
            </el-select>
          </el-form-item>
          <el-form-item label="教务楼号">
            <el-input v-model="buildingCreateForm.academicBuildingCode" placeholder="教学楼可选，如 博6" maxlength="32" />
          </el-form-item>
          <el-form-item label="校区">
            <el-input v-model="buildingCreateForm.campus" placeholder="默认 南湖校区" maxlength="32" />
          </el-form-item>
          <el-form-item>
            <el-button type="primary" :loading="buildingCreateSubmitting" native-type="submit">创建楼栋</el-button>
          </el-form-item>
        </el-form>
      </div>

      <div class="drawer-section">
        <h2 class="section-title">楼栋启停（IF-A-08）</h2>
        <el-alert v-if="buildingPatchError" type="error" :closable="false" show-icon :title="buildingPatchError" class="patch-feedback" />
        <el-alert v-if="buildingPatchSuccess" type="success" :closable="false" show-icon :title="buildingPatchSuccess" class="patch-feedback" />
        <el-form label-width="112px" class="mgmt-form" @submit.prevent="submitPatchBuilding">
          <el-form-item label="目标楼栋" required>
            <el-select v-model="buildingPatchForm.buildingId" style="width: 240px" @change="onSelectBuildingForPatch">
              <el-option v-for="b in buildings" :key="b.buildingId" :label="`${b.buildingName}（${b.buildingId}）`" :value="b.buildingId" />
            </el-select>
          </el-form-item>
          <el-form-item label="目标状态" required>
            <el-radio-group v-model="buildingPatchForm.enabled">
              <el-radio :value="true">启用</el-radio>
              <el-radio :value="false">停用</el-radio>
            </el-radio-group>
          </el-form-item>
          <el-form-item label="乐观锁版本" required>
            <el-input-number v-model="buildingPatchForm.version" :min="1" :step="1" />
          </el-form-item>
          <el-form-item label="原因说明">
            <el-input v-model="buildingPatchForm.reason" placeholder="可选，≤255 字符" maxlength="255" />
          </el-form-item>
          <el-form-item>
            <el-button type="primary" :loading="buildingPatchSubmitting" native-type="submit">提交启停变更</el-button>
          </el-form-item>
        </el-form>
      </div>
    </el-drawer>

    <!-- 新增教室弹窗（A-API-14） -->
    <el-dialog v-model="roomCreateVisible" title="新增教室（A-API-14）" width="520px" destroy-on-close>
      <el-alert v-if="roomCreateError" type="error" :closable="false" show-icon :title="roomCreateError" class="posid-alert" />
      <el-form label-width="112px" @submit.prevent="submitCreateRoom">
        <el-form-item label="所属楼栋" required>
          <el-select v-model="roomCreateForm.buildingId" style="width: 220px" @change="syncSuggestedVenueName">
            <el-option v-for="b in teachingBuildings" :key="b.buildingId" :label="`${b.buildingName}（${b.buildingId}）`" :value="b.buildingId" />
          </el-select>
        </el-form-item>
        <el-form-item label="楼层" required>
          <el-input-number v-model="roomCreateForm.floor" :min="1" :max="50" />
        </el-form-item>
        <el-form-item label="教室号" required>
          <el-input v-model="roomCreateForm.roomNo" placeholder="如 C999" maxlength="32" @input="syncSuggestedVenueName" />
        </el-form-item>
        <el-form-item label="系统教室编号">
          <code>{{ derivedNewRoomId || '—' }}</code>
        </el-form-item>
        <el-form-item label="教务场地名" required>
          <el-input v-model="roomCreateForm.academicVenueName" placeholder="如 博2-C999" maxlength="64" />
        </el-form-item>
        <el-form-item label="场地类别" required>
          <el-input v-model="roomCreateForm.venueCategory" maxlength="32" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="roomCreateVisible = false">取消</el-button>
        <el-button type="primary" :loading="roomCreateSubmitting" @click="submitCreateRoom">创建教室</el-button>
      </template>
    </el-dialog>

    <!-- 发布新版布局弹窗（A-API-16） -->
    <el-dialog v-model="layoutPublishVisible" :title="`发布新版布局 · ${selectedRoomId}`" width="600px" destroy-on-close>
      <el-alert v-if="layoutPublishError || previewPublishSeats.error" type="error" :closable="false" show-icon :title="layoutPublishError || previewPublishSeats.error" class="posid-alert" />
      <el-form label-width="120px" @submit.prevent="submitPublishLayout">
        <el-form-item label="基线版本">
          <code>{{ layoutPublishForm.baseLayoutVersion === null ? 'null（首版 v1）' : `v${layoutPublishForm.baseLayoutVersion}` }}</code>
        </el-form-item>
        <el-form-item label="逻辑排数/列数" required>
          <div class="patch-row">
            <el-input-number v-model="layoutPublishForm.gridRows" :min="1" :max="60" />
            <el-input-number v-model="layoutPublishForm.gridCols" :min="1" :max="60" />
          </div>
        </el-form-item>
        <el-form-item label="过道列号（可选）">
          <el-input v-model="layoutPublishForm.aisleColsRaw" placeholder="逗号分隔，如 3,8（从 1 开始）" />
        </el-form-item>
        <el-form-item label="变更摘要" required>
          <el-input v-model="layoutPublishForm.changeSummary" placeholder="如 实测校准过道与座位数" maxlength="255" />
        </el-form-item>
        <el-form-item label="预计总座位数">
          <strong>{{ previewPublishSeats.seats.length }}</strong> 座
          <span
            v-if="
              layoutDetail &&
              layoutDetail.seats.length > 0 &&
              previewPublishSeats.seats.length > 0 &&
              previewPublishSeats.seats.every((s) => s.prevPosId === null)
            "
            class="muted"
            style="margin-left: 8px; font-size: 12px"
          >
            网格或过道已变化，prevPosId 已自动置 null 避免错配
          </span>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="layoutPublishVisible = false">取消</el-button>
        <el-button type="primary" :loading="layoutPublishSubmitting" :disabled="!!previewPublishSeats.error || previewPublishSeats.seats.length === 0" @click="submitPublishLayout">
          发布新版布局
        </el-button>
      </template>
    </el-dialog>
  </section>
</template>

<style scoped>
.school-readout{display:flex;align-items:center;justify-content:space-between;gap:10px;flex-wrap:wrap;font-size:13px;color:var(--c-muted);margin:-4px 2px 15px}
.school-readout a{color:var(--c-primary);font-weight:600;text-decoration:none}
.school-readout a:hover{text-decoration:underline}
.school-tag{font-size:13px;color:var(--c-muted)}
.school-tag.listed{color:var(--c-free);font-weight:600}
.header-stats .stat-chip:disabled{opacity:.62;cursor:default}
.rooms-page :deep(.el-table .cell){overflow-wrap:anywhere}

.rooms-page {
  --a-surface-subtle: color-mix(in srgb, var(--c-bg) 70%, var(--c-surface));
  --a-surface-chip: color-mix(in srgb, var(--c-bg) 88%, var(--c-border));
  --a-primary-tint: color-mix(in srgb, var(--c-primary) 14%, var(--c-surface));
  --a-free-tint: color-mix(in srgb, var(--c-free) 12%, var(--c-surface));
  --a-free-border: color-mix(in srgb, var(--c-free) 35%, var(--c-surface));
}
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
  background: var(--a-surface-chip);
  color: var(--c-text);
  border: 1px solid var(--c-border);
}
.stat-chip-ok {
  background: var(--a-free-tint);
  border-color: var(--a-free-border);
  color: var(--c-free);
}
.filter-bar {
  display: flex;
  flex-wrap: wrap;
  gap: 12px;
  align-items: flex-end;
  padding: 12px 14px;
  margin-bottom: 12px;
  background: var(--a-surface-subtle);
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
  background: var(--a-surface-chip);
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
.patch-form {
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: 12px;
  background: var(--a-surface-subtle);
  border: 1px solid var(--c-border);
  border-radius: 6px;
}
.patch-row {
  display: flex;
  flex-wrap: wrap;
  gap: 12px;
  align-items: flex-end;
}
.patch-hint {
  font-size: 12px;
}
.patch-actions {
  display: flex;
  gap: 8px;
  align-items: center;
}
.patch-feedback {
  margin-top: 8px;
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
.svg-canvas {
  fill: var(--a-surface-subtle);
  stroke: var(--c-border);
}
.svg-podium {
  fill: var(--a-primary-tint);
  stroke: var(--c-primary);
}
.svg-podium-text {
  fill: var(--c-primary);
}
.svg-seat {
  fill: var(--a-free-tint);
  stroke: var(--c-free);
}
.svg-seat-text {
  fill: var(--c-free);
}

.rooms-page{padding:0;box-shadow:none;background:transparent;border:none}
.rooms-page .filter-bar{background:var(--c-surface);border-radius:14px;padding:20px 22px;margin:5px 0 22px;gap:15px}
.rooms-page .filter-field{gap:7px;font-size:13px}.rooms-page :deep(.el-table){border-radius:12px;border:1px solid var(--line)}
.rooms-page :deep(.el-table .cell){padding:5px 13px}.rooms-page :deep(.el-table th.el-table__cell){background:var(--a-surface-chip)}
.rooms-page :deep(.el-table tr td:first-child){color:var(--teal)}
.header-stats .stat-chip{font-size:14px;border-radius:10px;padding:8px 14px;background:var(--c-surface)}
.header-stats{flex-wrap:wrap}
.header-stats .stat-chip{cursor:pointer;display:inline-flex;align-items:center;gap:7px;font-weight:500;white-space:nowrap}
.header-stats .stat-chip:hover{border-color:var(--teal)}
.header-stats .stat-chip[aria-pressed=true]{background:var(--c-primary);color:var(--c-surface);border-color:var(--c-primary)}
.header-stats strong{font-variant-numeric:tabular-nums}
.clip-id{display:block;line-height:1.3;font-size:12px;color:var(--c-muted)}
.layout-header-actions{display:flex;gap:8px;align-items:center;flex-wrap:wrap}
.mgmt-form{margin-top:8px}
.rooms-page details{overflow-wrap:anywhere;margin-top:20px}
summary{cursor:pointer} @media(max-width:760px){.rooms-page .filter-bar{padding:14px;gap:10px}.header-stats{margin-bottom:8px}.rooms-header{gap:0}.rooms-page .filter-actions{flex-wrap:wrap}}
</style>
