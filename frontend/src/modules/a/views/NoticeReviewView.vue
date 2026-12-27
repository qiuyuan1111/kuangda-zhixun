<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { ApiError } from '@/api/client'
import AsyncPanel from '@/components/AsyncPanel.vue'
import {
  getRoomLayout,
  listBuildings,
  listRooms,
  todayInCampus,
  type BuildingItem,
  type RoomEligibilityItem,
} from '../api'
import { readCatalog } from '../catalog'
import {
  buildAcademicNoticeXlsx,
  deriveAcademicBuildingCode,
  deriveAcademicVenueName,
  type AcademicNoticeRowInput,
} from '../xlsxBuilder'
import {
  downloadNoticeOriginal,
  getNoticeDetail,
  listNotices,
  patchNoticeRow,
  uploadNoticeSource,
  verifyNotice,
  type NoticeDetailResult,
  type NoticeListItem,
  type NoticeRowItem,
} from '../noticeApi'
import {
  buildScopePeriods,
  canConfirmNotice,
  fileRoleLabel,
  formatDiffSummary,
  isoWeekdayFromDate,
  NOTICE_STATUS_OPTIONS,
  noticeStatusLabel,
  noticeStatusTagType,
  nowOffsetIsoInCampus,
  parseNoticeFilenameMetadata,
  PERIOD_PAIR_OPTIONS,
  rowStatusLabel,
  rowStatusTagType,
  sourceTypeLabel,
  validatePatchNoticeRowForm,
  validateUploadNoticeForm,
} from '../noticeRules'
import { formatCampusTime } from '../rules'

const filters = reactive({
  status: '',
  date: '',
  buildingId: '',
  roundId: '',
})

const buildings = ref<BuildingItem[]>([])
const notices = ref<NoticeListItem[]>([])
const total = ref(0)
const page = ref(1)
const pageSize = ref(20)
const loading = ref(false)
const errorMessage = ref('')
const listTraceId = ref('')

// 详情抽屉状态
const drawerVisible = ref(false)
const selectedNoticeId = ref('')
const detail = ref<NoticeDetailResult | null>(null)
const detailLoading = ref(false)
const detailError = ref('')
const detailTraceId = ref('')
const rowFilter = ref<'all' | 'error' | 'diff'>('all')
const verifyRemark = ref('')
const verifySubmitting = ref(false)
const verifySuccess = ref('')
const verifyError = ref('')
const downloadingRole = ref('')
const downloadError = ref('')

// 公众号原图预览与手动转标准教务清单状态
const wechatPreviewUrl = ref('')
const wechatPreviewLoading = ref(false)
const wechatPreviewError = ref('')
const roomCatalog = ref<RoomEligibilityItem[]>([])
const roomCatalogLoading = ref(false)
const roomCatalogError = ref('')
const roomSearchKeyword = ref('')
const selectedRoomIds = ref<string[]>([])
const convertSubmitting = ref(false)
const convertError = ref('')

// 上传弹窗状态
const uploadVisible = ref(false)
const uploadSubmitting = ref(false)
const uploadError = ref('')
const uploadAutoFillHint = ref('')
const uploadForm = reactive({
  sourceType: 'ACADEMIC_EXCEL' as 'ACADEMIC_EXCEL' | 'WECHAT_IMAGE',
  date: todayInCampus(),
  term: '2026-2027-1',
  campus: '南湖校区',
  week: 16,
  weekday: isoWeekdayFromDate(todayInCampus()),
  buildingId: 'B2',
  venueCategory: '公用多媒体',
  periodPair: '3-4',
  roundId: '',
  expectedRowCount: '',
})
const uploadFile = ref<File | null>(null)
const uploadAnnotatedFile = ref<File | null>(null)

// 明细行修正弹窗状态
const rowDialogVisible = ref(false)
const editingRow = ref<NoticeRowItem | null>(null)
const rowSubmitting = ref(false)
const rowError = ref('')
const rowForm = reactive({
  draftVenueName: '',
  matchedRoomId: '',
  academicSeatCount: '',
  correctionReason: '',
})

let listController: AbortController | null = null
let detailController: AbortController | null = null

const teachingBuildings = computed(() =>
  buildings.value.filter((item) => item.buildingType === 'TEACHING'),
)

const pendingCount = computed(
  () => notices.value.filter((item) => item.status === 'PENDING_REVIEW').length,
)
const errorNoticeCount = computed(
  () => notices.value.filter((item) => item.unresolvedErrorCount > 0).length,
)
const diffNoticeCount = computed(
  () => notices.value.filter((item) => item.capacityDiffCount > 0).length,
)
const publishedCount = computed(
  () => notices.value.filter((item) => item.status === 'PUBLISHED').length,
)

const filteredRows = computed(() => {
  const rows = detail.value?.rows ?? []
  if (rowFilter.value === 'error') return rows.filter((row) => row.rowStatus === 'ERROR')
  if (rowFilter.value === 'diff') return rows.filter((row) => row.hasCapacityDiff)
  return rows
})

const confirmGuard = computed(() => {
  if (!detail.value) return { allowed: false, reason: '公告详情未加载' }
  return canConfirmNotice(detail.value)
})

const hasWechatImageFile = computed(() => {
  const files = detail.value?.files ?? []
  return files.some(
    (file) =>
      file.fileRole === 'WECHAT_ORIGINAL_IMAGE' ||
      (file.contentType && file.contentType.toLowerCase().startsWith('image/')),
  )
})

const isWechatPending = computed(
  () =>
    detail.value?.notice.sourceType === 'WECHAT_IMAGE' &&
    detail.value?.notice.status === 'PENDING_REVIEW',
)

const filteredRoomCatalog = computed(() => {
  const kw = roomSearchKeyword.value.trim().toLowerCase()
  if (!kw) return roomCatalog.value
  return roomCatalog.value.filter(
    (item) =>
      item.roomNo.toLowerCase().includes(kw) || item.roomId.toLowerCase().includes(kw),
  )
})

const groupedFilteredRooms = computed(() => {
  const groups = new Map<number, RoomEligibilityItem[]>()
  for (const room of filteredRoomCatalog.value) {
    const bucket = groups.get(room.floor) ?? []
    bucket.push(room)
    groups.set(room.floor, bucket)
  }
  return Array.from(groups.entries())
    .sort((a, b) => a[0] - b[0])
    .map(([floor, rooms]) => ({ floor, rooms }))
})

const uploadScopeMismatchHint = computed(() => {
  if (!uploadFile.value) return ''
  const parsed = parseNoticeFilenameMetadata(uploadFile.value.name, teachingBuildings.value)
  const fileParts: string[] = []
  const formParts: string[] = []
  if (parsed.date && parsed.date !== uploadForm.date) {
    fileParts.push(parsed.date)
    formParts.push(uploadForm.date)
  }
  if (parsed.buildingId && parsed.buildingId !== uploadForm.buildingId) {
    fileParts.push(parsed.buildingId)
    formParts.push(uploadForm.buildingId)
  }
  if (parsed.periodPair && parsed.periodPair !== uploadForm.periodPair) {
    fileParts.push(parsed.periodPair)
    formParts.push(uploadForm.periodPair)
  }
  if (fileParts.length === 0) return ''
  return `所选文件名对应 ${fileParts.join(' / ')}，与当前表单（${formParts.join(' / ')}）不一致，请确认后再提交`
})

function errorText(error: unknown): string {
  if (error instanceof ApiError) {
    return error.code ? `${error.message}（错误码 ${error.code}）` : error.message
  }
  return error instanceof Error ? error.message : '请求失败'
}

function isAbortError(error: unknown): boolean {
  return error instanceof DOMException && error.name === 'AbortError'
}

function formatBytes(bytes: number): string {
  if (!Number.isFinite(bytes) || bytes < 1024) return `${bytes} B`
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`
  return `${(bytes / (1024 * 1024)).toFixed(2)} MB`
}

async function loadBuildings() {
  try {
    const result = await listBuildings(true)
    buildings.value = result.data.items
  } catch {
    // 楼栋下拉加载失败不阻塞公告清单查询
  }
}

async function loadNotices() {
  listController?.abort()
  const controller = new AbortController()
  listController = controller
  loading.value = true
  errorMessage.value = ''
  try {
    const result = await listNotices(
      {
        status: filters.status || undefined,
        date: filters.date || undefined,
        buildingId: filters.buildingId || undefined,
        roundId: filters.roundId.trim() || undefined,
        page: page.value,
        pageSize: pageSize.value,
      },
      controller.signal,
    )
    if (controller.signal.aborted) return
    notices.value = result.data.items
    total.value = result.data.total
    listTraceId.value = result.envelope.traceId
  } catch (error) {
    if (controller.signal.aborted || isAbortError(error)) return
    notices.value = []
    total.value = 0
    errorMessage.value = errorText(error)
  } finally {
    if (listController === controller) {
      loading.value = false
    }
  }
}

function onSearch() {
  page.value = 1
  void loadNotices()
}

function onReset() {
  filters.status = ''
  filters.date = ''
  filters.buildingId = ''
  filters.roundId = ''
  page.value = 1
  void loadNotices()
}

function onPageChange(nextPage: number) {
  page.value = nextPage
  void loadNotices()
}

function onPageSizeChange(nextSize: number) {
  pageSize.value = nextSize
  page.value = 1
  void loadNotices()
}

function firstSlotFromPeriodPair(periodPair: string): string {
  const first = Number(periodPair.split('-')[0])
  return Number.isInteger(first) && first >= 1 && first <= 12 ? `S${first}` : 'S1'
}

function revokeWechatPreviewUrl() {
  if (wechatPreviewUrl.value) {
    URL.revokeObjectURL(wechatPreviewUrl.value)
    wechatPreviewUrl.value = ''
  }
}

function resetWechatWorkbench() {
  revokeWechatPreviewUrl()
  wechatPreviewLoading.value = false
  wechatPreviewError.value = ''
  roomCatalog.value = []
  roomCatalogLoading.value = false
  roomCatalogError.value = ''
  roomSearchKeyword.value = ''
  selectedRoomIds.value = []
  convertError.value = ''
}

async function loadWechatPreview(noticeDetail: NoticeDetailResult, signal: AbortSignal) {
  const imgFile = noticeDetail.files.find(
    (file) =>
      file.fileRole === 'WECHAT_ORIGINAL_IMAGE' ||
      (file.contentType && file.contentType.toLowerCase().startsWith('image/')),
  )
  if (!imgFile) return
  wechatPreviewLoading.value = true
  wechatPreviewError.value = ''
  try {
    const downloaded = await downloadNoticeOriginal(
      noticeDetail.notice.noticeId,
      imgFile.fileRole,
      signal,
    )
    const objectUrl = URL.createObjectURL(downloaded.blob)
    if (signal.aborted) {
      URL.revokeObjectURL(objectUrl)
      return
    }
    revokeWechatPreviewUrl()
    wechatPreviewUrl.value = objectUrl
  } catch (error) {
    if (signal.aborted || isAbortError(error)) return
    wechatPreviewError.value = errorText(error)
  } finally {
    if (!signal.aborted) {
      wechatPreviewLoading.value = false
    }
  }
}

async function loadRoomCatalogForNotice(noticeDetail: NoticeDetailResult, signal: AbortSignal) {
  roomCatalogLoading.value = true
  roomCatalogError.value = ''
  try {
    const slot = firstSlotFromPeriodPair(noticeDetail.notice.periodPair)
    const catalog = await readCatalog((pageNo) =>
      listRooms(
        {
          date: noticeDetail.notice.date,
          slot,
          building: noticeDetail.notice.buildingId,
          page: pageNo,
          pageSize: 100,
        },
        signal,
      ),
    )
    if (signal.aborted) return
    const filtered = catalog.items
      .filter((item) => item.venueCategory === noticeDetail.notice.venueCategory)
      .sort((a, b) => a.floor - b.floor || a.roomNo.localeCompare(b.roomNo, 'zh-CN'))
    roomCatalog.value = filtered
  } catch (error) {
    if (signal.aborted || isAbortError(error)) return
    roomCatalog.value = []
    roomCatalogError.value = errorText(error)
  } finally {
    if (!signal.aborted) {
      roomCatalogLoading.value = false
    }
  }
}

function selectAllFilteredRooms() {
  const merged = new Set(selectedRoomIds.value)
  for (const room of filteredRoomCatalog.value) {
    merged.add(room.roomId)
  }
  selectedRoomIds.value = Array.from(merged)
}

function clearSelectedRooms() {
  selectedRoomIds.value = []
}

function retryLoadRoomCatalog() {
  if (!detail.value) return
  const signal = detailController?.signal ?? new AbortController().signal
  void loadRoomCatalogForNotice(detail.value, signal)
}

async function fetchLayoutCapacities(roomIds: string[]): Promise<Map<string, number>> {
  const result = new Map<string, number>()
  const concurrency = 8
  for (let i = 0; i < roomIds.length; i += concurrency) {
    const batch = roomIds.slice(i, i + concurrency)
    await Promise.all(
      batch.map(async (roomId) => {
        try {
          const layout = await getRoomLayout(roomId)
          result.set(roomId, Number.isFinite(layout.data.capacity) ? layout.data.capacity : 0)
        } catch (cause) {
          // 仅教室尚无已发布布局（40401）时回退 0 座，其他错误向上抛出避免静默生成 0 座清单
          if (cause instanceof ApiError && cause.code === 40401) {
            result.set(roomId, 0)
            return
          }
          throw cause
        }
      }),
    )
  }
  return result
}

async function submitWechatAsExcel() {
  if (!detail.value || selectedRoomIds.value.length === 0) return
  const snapshotDetail = detail.value
  const selectedSet = new Set(selectedRoomIds.value)
  const chosenRooms = roomCatalog.value.filter((item) => selectedSet.has(item.roomId))
  if (chosenRooms.length === 0) {
    convertError.value = '请先勾选至少一间空闲教室'
    return
  }

  convertSubmitting.value = true
  convertError.value = ''
  try {
    const capacities = await fetchLayoutCapacities(chosenRooms.map((item) => item.roomId))
    const buildingCode = deriveAcademicBuildingCode(snapshotDetail.notice.buildingId)
    const rows: AcademicNoticeRowInput[] = chosenRooms.map((room) => {
      const venueName = deriveAcademicVenueName(room.buildingId, room.roomNo)
      return {
        venueCode: venueName,
        venueName,
        campus: snapshotDetail.scope.campus,
        venueCategory: room.venueCategory,
        seatCount: capacities.get(room.roomId) ?? 0,
        buildingCode,
        floor: room.floor,
      }
    })
    const xlsxBytes = buildAcademicNoticeXlsx(rows)
    const filename = `${snapshotDetail.notice.date}_${buildingCode}_${snapshotDetail.notice.periodPair}_${snapshotDetail.notice.venueCategory}.xlsx`
    const fileBuffer = xlsxBytes.slice().buffer
    const xlsxFile = new File([fileBuffer], filename, {
      type: 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet',
    })

    const uploaded = await uploadNoticeSource({
      file: xlsxFile,
      sourceType: 'ACADEMIC_EXCEL',
      date: snapshotDetail.notice.date,
      capturedAt: nowOffsetIsoInCampus(),
      scope: snapshotDetail.scope,
      roundId: snapshotDetail.notice.roundId ?? undefined,
      expectedRowCount: rows.length,
    })

    await loadNotices()
    await openNoticeDetail(uploaded.data.noticeId)
    verifySuccess.value = `已根据公众号原图生成标准教务清单（${rows.length} 间），核对无误后点击「确认发布（CONFIRM）」即可生效；原公众号图片单可留作归档或整份驳回。`
  } catch (error) {
    convertError.value = errorText(error)
  } finally {
    convertSubmitting.value = false
  }
}

async function openNoticeDetail(noticeId: string) {
  detailController?.abort()
  const controller = new AbortController()
  detailController = controller

  resetWechatWorkbench()
  selectedNoticeId.value = noticeId
  drawerVisible.value = true
  detailLoading.value = true
  detailError.value = ''
  downloadError.value = ''
  verifySuccess.value = ''
  verifyError.value = ''
  verifyRemark.value = ''
  rowFilter.value = 'all'
  try {
    const result = await getNoticeDetail(noticeId, controller.signal)
    if (controller.signal.aborted) return
    detail.value = result.data
    detailTraceId.value = result.envelope.traceId
    const tasks: Array<Promise<void>> = [loadWechatPreview(result.data, controller.signal)]
    if (
      result.data.notice.sourceType === 'WECHAT_IMAGE' &&
      result.data.notice.status === 'PENDING_REVIEW'
    ) {
      tasks.push(loadRoomCatalogForNotice(result.data, controller.signal))
    }
    void Promise.all(tasks)
  } catch (error) {
    if (controller.signal.aborted || isAbortError(error)) return
    detail.value = null
    detailError.value = errorText(error)
  } finally {
    if (detailController === controller) {
      detailLoading.value = false
    }
  }
}

function openUploadDialog() {
  uploadError.value = ''
  uploadAutoFillHint.value = ''
  uploadFile.value = null
  uploadAnnotatedFile.value = null
  uploadForm.date = todayInCampus()
  uploadForm.weekday = isoWeekdayFromDate(uploadForm.date)
  uploadForm.expectedRowCount = ''
  uploadForm.roundId = ''
  if (teachingBuildings.value.length > 0 && !uploadForm.buildingId) {
    uploadForm.buildingId = teachingBuildings.value[0]!.buildingId
  }
  uploadVisible.value = true
}

function onUploadDateChange(value: string) {
  uploadForm.date = value
  if (/^\d{4}-\d{2}-\d{2}$/.test(value)) {
    uploadForm.weekday = isoWeekdayFromDate(value)
  }
}

function onPrimaryFileChange(event: Event) {
  const input = event.target as HTMLInputElement
  const file = input.files?.[0] ?? null
  uploadFile.value = file
  uploadAutoFillHint.value = ''
  if (!file) return

  const parsed = parseNoticeFilenameMetadata(file.name, teachingBuildings.value)
  const filledLabels: string[] = []
  if (parsed.sourceType) {
    uploadForm.sourceType = parsed.sourceType
  }
  if (parsed.date) {
    onUploadDateChange(parsed.date)
    filledLabels.push(`日期 ${parsed.date}`)
  }
  if (parsed.buildingId) {
    uploadForm.buildingId = parsed.buildingId
    filledLabels.push(`楼栋 ${parsed.buildingId}`)
  }
  if (parsed.periodPair) {
    uploadForm.periodPair = parsed.periodPair
    filledLabels.push(`节次 ${parsed.periodPair}`)
  }
  if (parsed.venueCategory) {
    uploadForm.venueCategory = parsed.venueCategory
    filledLabels.push(parsed.venueCategory)
  }
  if (filledLabels.length > 0) {
    uploadAutoFillHint.value = `已按文件名自动识别：${filledLabels.join(' · ')}`
  }
}

watch(
  () => uploadForm.sourceType,
  (next) => {
    if (next !== 'ACADEMIC_EXCEL') {
      uploadAnnotatedFile.value = null
    }
  },
)

function onAnnotatedFileChange(event: Event) {
  const input = event.target as HTMLInputElement
  uploadAnnotatedFile.value = input.files?.[0] ?? null
}

async function submitUpload() {
  const validationError = validateUploadNoticeForm({
    file: uploadFile.value,
    sourceType: uploadForm.sourceType,
    date: uploadForm.date,
    term: uploadForm.term,
    campus: uploadForm.campus,
    week: Number(uploadForm.week),
    weekday: Number(uploadForm.weekday),
    buildingId: uploadForm.buildingId,
    venueCategory: uploadForm.venueCategory,
    periodPair: uploadForm.periodPair,
  })
  if (validationError || !uploadFile.value) {
    uploadError.value = validationError ?? '请选择待上传文件'
    return
  }

  let expectedRowCount: number | undefined
  if (uploadForm.expectedRowCount.trim() !== '') {
    if (!/^\d+$/.test(uploadForm.expectedRowCount.trim())) {
      uploadError.value = '预期条数必须为非负整数'
      return
    }
    expectedRowCount = Number(uploadForm.expectedRowCount.trim())
  }

  uploadSubmitting.value = true
  uploadError.value = ''
  try {
    const result = await uploadNoticeSource({
      file: uploadFile.value,
      annotatedFile:
        uploadForm.sourceType === 'ACADEMIC_EXCEL' ? uploadAnnotatedFile.value : null,
      sourceType: uploadForm.sourceType,
      date: uploadForm.date,
      capturedAt: nowOffsetIsoInCampus(),
      scope: {
        term: uploadForm.term.trim(),
        campus: uploadForm.campus.trim(),
        week: Number(uploadForm.week),
        weekday: Number(uploadForm.weekday),
        buildingId: uploadForm.buildingId.trim(),
        venueCategory: uploadForm.venueCategory.trim(),
        periods: buildScopePeriods(uploadForm.periodPair),
      },
      roundId: uploadForm.roundId.trim() || undefined,
      expectedRowCount,
    })
    uploadVisible.value = false
    await loadNotices()
    await openNoticeDetail(result.data.noticeId)
  } catch (error) {
    uploadError.value = errorText(error)
  } finally {
    uploadSubmitting.value = false
  }
}

async function onDownloadFile(fileRole: string) {
  if (!detail.value) return
  downloadingRole.value = fileRole
  downloadError.value = ''
  try {
    const downloaded = await downloadNoticeOriginal(detail.value.notice.noticeId, fileRole)
    const objectUrl = URL.createObjectURL(downloaded.blob)
    const anchor = document.createElement('a')
    anchor.href = objectUrl
    anchor.download = downloaded.filename
    document.body.appendChild(anchor)
    anchor.click()
    anchor.remove()
    URL.revokeObjectURL(objectUrl)
  } catch (error) {
    downloadError.value = errorText(error)
  } finally {
    downloadingRole.value = ''
  }
}

function openRowEditor(row: NoticeRowItem) {
  editingRow.value = row
  rowForm.draftVenueName = row.draftVenueName ?? row.rawVenueName ?? ''
  rowForm.matchedRoomId = row.matchedRoomId ?? ''
  rowForm.academicSeatCount =
    row.academicSeatCount !== null && row.academicSeatCount !== undefined
      ? String(row.academicSeatCount)
      : ''
  rowForm.correctionReason = ''
  rowError.value = ''
  rowDialogVisible.value = true
}

async function submitRowCorrection() {
  if (!detail.value || !editingRow.value) return
  const validationError = validatePatchNoticeRowForm(rowForm)
  if (validationError) {
    rowError.value = validationError
    return
  }

  rowSubmitting.value = true
  rowError.value = ''
  try {
    await patchNoticeRow(detail.value.notice.noticeId, editingRow.value.rowId, {
      reviewVersion: detail.value.notice.reviewVersion,
      correctionReason: rowForm.correctionReason,
      draftVenueName: rowForm.draftVenueName.trim() || undefined,
      matchedRoomId: rowForm.matchedRoomId.trim() || undefined,
      academicSeatCount:
        rowForm.academicSeatCount.trim() !== ''
          ? Number(rowForm.academicSeatCount.trim())
          : undefined,
    })
    rowDialogVisible.value = false
    verifySuccess.value = '明细行已修正并完成重验，可继续核验确认或修正下一行。'
    verifyError.value = ''
    const [freshDetail] = await Promise.all([
      getNoticeDetail(detail.value.notice.noticeId),
      loadNotices(),
    ])
    detail.value = freshDetail.data
    detailTraceId.value = freshDetail.envelope.traceId
  } catch (error) {
    rowError.value = errorText(error)
  } finally {
    rowSubmitting.value = false
  }
}

async function submitVerify(action: 'CONFIRM' | 'REJECT') {
  if (!detail.value) return
  if (action === 'CONFIRM' && !confirmGuard.value.allowed) {
    verifyError.value = confirmGuard.value.reason
    return
  }

  verifySubmitting.value = true
  verifyError.value = ''
  verifySuccess.value = ''
  try {
    const result = await verifyNotice(detail.value.notice.noticeId, {
      action,
      reviewVersion: detail.value.notice.reviewVersion,
      comparedNoticeVersion:
        action === 'CONFIRM' ? detail.value.notice.comparedNoticeVersion : undefined,
      remark: verifyRemark.value.trim() || undefined,
    })
    verifySuccess.value =
      action === 'CONFIRM'
        ? `公告已确认发布（版本 ${result.data.noticeVersion ?? '—'}），生效时间 ${formatCampusTime(result.data.effectiveAt)}。`
        : '公告已整份驳回，现行已发布公告继续生效。'
    const [freshDetail] = await Promise.all([
      getNoticeDetail(detail.value.notice.noticeId),
      loadNotices(),
    ])
    detail.value = freshDetail.data
    detailTraceId.value = freshDetail.envelope.traceId
  } catch (error) {
    verifyError.value = errorText(error)
  } finally {
    verifySubmitting.value = false
  }
}

watch(drawerVisible, (visible) => {
  if (!visible) {
    detailController?.abort()
    resetWechatWorkbench()
  }
})

onMounted(() => {
  void loadBuildings()
  void loadNotices()
})

onBeforeUnmount(() => {
  listController?.abort()
  detailController?.abort()
  revokeWechatPreviewUrl()
})
</script>

<template>
  <section class="page-card notices-page">
    <div class="notices-header">
      <div>
        <h1 class="page-title">公告核验</h1>
        <p class="page-subtitle">
          上传教务导出原件或公众号备用图，核对差异与异常明细行后确认发布或整份驳回。
        </p>
      </div>
      <div class="header-actions">
        <div class="header-stats">
          <span class="stat-chip stat-warning">
            本页待审核 <strong>{{ pendingCount }}</strong>
          </span>
          <span class="stat-chip stat-danger">
            本页含异常 <strong>{{ errorNoticeCount }}</strong>
          </span>
          <span class="stat-chip">
            本页容量差 <strong>{{ diffNoticeCount }}</strong>
          </span>
          <span class="stat-chip stat-success">
            本页已发布 <strong>{{ publishedCount }}</strong>
          </span>
        </div>
        <div class="action-buttons">
          <el-button @click="loadNotices">刷新</el-button>
          <el-button type="primary" @click="openUploadDialog">上传公告原件</el-button>
        </div>
      </div>
    </div>

    <form class="filter-bar" @submit.prevent="onSearch">
      <label class="filter-field">
        <span class="filter-label">状态</span>
        <el-select v-model="filters.status" placeholder="全部状态" clearable style="width: 132px">
          <el-option
            v-for="item in NOTICE_STATUS_OPTIONS"
            :key="item.value"
            :label="item.label"
            :value="item.value"
          />
        </el-select>
      </label>

      <label class="filter-field">
        <span class="filter-label">目标日期</span>
        <el-date-picker
          v-model="filters.date"
          type="date"
          value-format="YYYY-MM-DD"
          placeholder="全部日期"
          clearable
          style="width: 148px"
        />
      </label>

      <label class="filter-field">
        <span class="filter-label">教学楼</span>
        <el-select v-model="filters.buildingId" placeholder="全部楼栋" clearable style="width: 140px">
          <el-option
            v-for="item in teachingBuildings"
            :key="item.buildingId"
            :label="`${item.buildingName}（${item.buildingId}）`"
            :value="item.buildingId"
          />
        </el-select>
      </label>

      <label class="filter-field filter-grow">
        <span class="filter-label">轮次号</span>
        <el-input
          v-model="filters.roundId"
          placeholder="按 roundId 筛选（可选）"
          clearable
        />
      </label>

      <div class="filter-actions">
        <el-button type="primary" native-type="submit" :loading="loading">查询</el-button>
        <el-button @click="onReset">重置</el-button>
      </div>
    </form>

    <AsyncPanel
      :loading="loading"
      :error="errorMessage"
      :empty="!loading && !errorMessage && notices.length === 0"
      empty-text="暂无符合条件的公告记录，可点击右上角「上传公告原件」导入。"
      @retry="loadNotices"
    >
      <el-table :data="notices" stripe border style="width: 100%">
        <el-table-column prop="date" label="日期" width="116" />
        <el-table-column prop="buildingId" label="楼栋" width="82" />
        <el-table-column prop="periodPair" label="节次" width="82" />
        <el-table-column label="来源" width="124">
          <template #default="{ row }">{{ sourceTypeLabel(row.sourceType) }}</template>
        </el-table-column>
        <el-table-column label="状态" width="100">
          <template #default="{ row }">
            <el-tag :type="noticeStatusTagType(row.status)" size="small">
              {{ noticeStatusLabel(row.status) }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="变更摘要" min-width="150">
          <template #default="{ row }">
            {{ formatDiffSummary(row.diffSummary, row.isZeroEmptyList) }}
          </template>
        </el-table-column>
        <el-table-column label="异常行" width="86" align="center">
          <template #default="{ row }">
            <span :class="row.unresolvedErrorCount > 0 ? 'count-danger' : 'muted'">
              {{ row.unresolvedErrorCount }}
            </span>
          </template>
        </el-table-column>
        <el-table-column label="容量差" width="86" align="center">
          <template #default="{ row }">
            <span :class="row.capacityDiffCount > 0 ? 'count-warning' : 'muted'">
              {{ row.capacityDiffCount }}
            </span>
          </template>
        </el-table-column>
        <el-table-column label="采集时间" width="170">
          <template #default="{ row }">{{ formatCampusTime(row.capturedAt) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="112" fixed="right">
          <template #default="{ row }">
            <el-button link type="primary" @click="openNoticeDetail(row.noticeId)">
              核验详情
            </el-button>
          </template>
        </el-table-column>
      </el-table>

      <div class="pagination-bar">
        <span class="muted">共 {{ total }} 条</span>
        <el-pagination
          background
          layout="sizes, prev, pager, next"
          :current-page="page"
          :page-size="pageSize"
          :page-sizes="[10, 20, 50, 100]"
          :total="total"
          @current-change="onPageChange"
          @size-change="onPageSizeChange"
        />
      </div>
    </AsyncPanel>

    <details v-if="listTraceId" class="trace-details muted">
      <summary>调试信息</summary>
      <span>traceId：{{ listTraceId }}</span>
    </details>

    <!-- 上传公告弹窗（IF-A-07a） -->
    <el-dialog v-model="uploadVisible" title="上传公告原件" width="600px" destroy-on-close>
      <el-alert
        v-if="uploadError"
        type="error"
        :closable="false"
        show-icon
        :title="uploadError"
        class="section-alert"
      />
      <el-form label-width="112px" @submit.prevent="submitUpload">
        <el-form-item label="来源类型" required>
          <el-radio-group v-model="uploadForm.sourceType">
            <el-radio value="ACADEMIC_EXCEL">教务导出 Excel</el-radio>
            <el-radio value="WECHAT_IMAGE">公众号备用原图</el-radio>
          </el-radio-group>
        </el-form-item>
        <el-alert
          v-if="uploadForm.sourceType === 'WECHAT_IMAGE'"
          type="info"
          :closable="false"
          show-icon
          title="上传后可在核验详情中对照原图勾选空闲教室，一键生成标准清单发布"
          class="section-alert"
        />
        <el-form-item label="目标日期" required>
          <el-date-picker
            :model-value="uploadForm.date"
            type="date"
            value-format="YYYY-MM-DD"
            style="width: 200px"
            @update:model-value="onUploadDateChange"
          />
        </el-form-item>
        <el-form-item label="楼栋与节次" required>
          <div class="inline-fields">
            <el-select v-model="uploadForm.buildingId" style="width: 170px">
              <el-option
                v-for="item in teachingBuildings"
                :key="item.buildingId"
                :label="`${item.buildingName}（${item.buildingId}）`"
                :value="item.buildingId"
              />
            </el-select>
            <el-select v-model="uploadForm.periodPair" style="width: 200px">
              <el-option
                v-for="item in PERIOD_PAIR_OPTIONS"
                :key="item.value"
                :label="item.label"
                :value="item.value"
              />
            </el-select>
          </div>
        </el-form-item>
        <el-form-item label="学期/周/星期" required>
          <div class="inline-fields">
            <el-input v-model="uploadForm.term" placeholder="2026-2027-1" style="width: 140px" />
            <el-input-number v-model="uploadForm.week" :min="1" :max="255" />
            <el-input-number v-model="uploadForm.weekday" :min="1" :max="7" />
          </div>
        </el-form-item>
        <el-form-item label="校区/场地类" required>
          <div class="inline-fields">
            <el-input v-model="uploadForm.campus" style="width: 140px" />
            <el-input v-model="uploadForm.venueCategory" style="width: 170px" />
          </div>
        </el-form-item>
        <el-form-item label="原件文件" required>
          <input
            type="file"
            :accept="uploadForm.sourceType === 'ACADEMIC_EXCEL' ? '.xlsx' : 'image/*'"
            @change="onPrimaryFileChange"
          />
          <span v-if="uploadFile" class="file-name muted">{{ uploadFile.name }}</span>
        </el-form-item>
        <el-alert
          v-if="uploadAutoFillHint"
          type="info"
          :closable="false"
          show-icon
          :title="uploadAutoFillHint"
          class="section-alert"
        />
        <el-alert
          v-if="uploadScopeMismatchHint"
          type="warning"
          :closable="false"
          show-icon
          :title="uploadScopeMismatchHint"
          class="section-alert"
        />
        <details class="advanced-options">
          <summary>高级选项（可选：轮次号、预期行数、查询信息副本）</summary>
          <div class="advanced-options-body">
            <el-form-item label="轮次/预期行数">
              <div class="inline-fields">
                <el-input
                  v-model="uploadForm.roundId"
                  placeholder="可选 roundId"
                  style="width: 180px"
                />
                <el-input
                  v-model="uploadForm.expectedRowCount"
                  placeholder="可选 expectedRowCount"
                  style="width: 180px"
                />
              </div>
            </el-form-item>
            <el-form-item
              v-if="uploadForm.sourceType === 'ACADEMIC_EXCEL'"
              label="查询信息副本"
            >
              <input type="file" accept=".xlsx" @change="onAnnotatedFileChange" />
              <span v-if="uploadAnnotatedFile" class="file-name muted">
                {{ uploadAnnotatedFile.name }}
              </span>
              <div class="field-hint muted">
                手工补传一般留空，仅自动采集归档带“查询信息”表副本时使用。
              </div>
            </el-form-item>
          </div>
        </details>
      </el-form>
      <template #footer>
        <el-button @click="uploadVisible = false">取消</el-button>
        <el-button type="primary" :loading="uploadSubmitting" @click="submitUpload">
          上传并进入待审
        </el-button>
      </template>
    </el-dialog>

    <!-- 公告核验详情抽屉（IF-A-10b/c/d & IF-A-07b） -->
    <el-drawer
      v-model="drawerVisible"
      :title="`公告核验详情 · ${selectedNoticeId}`"
      :size="isWechatPending ? 'min(1180px, 98vw)' : 'min(960px, 96vw)'"
      destroy-on-close
    >
      <AsyncPanel
        :loading="detailLoading"
        :error="detailError"
        :empty="!detailLoading && !detailError && !detail"
        empty-text="未获取到公告详情"
        @retry="() => openNoticeDetail(selectedNoticeId)"
      >
        <template v-if="detail">
          <el-alert
            v-if="verifySuccess"
            type="success"
            :closable="false"
            show-icon
            :title="verifySuccess"
            class="section-alert"
          />
          <el-alert
            v-if="verifyError"
            type="error"
            :closable="false"
            show-icon
            :title="verifyError"
            class="section-alert"
          />

          <el-descriptions :column="2" border size="small" class="drawer-section">
            <el-descriptions-item label="状态">
              <el-tag :type="noticeStatusTagType(detail.notice.status)" size="small">
                {{ noticeStatusLabel(detail.notice.status) }}
              </el-tag>
            </el-descriptions-item>
            <el-descriptions-item label="草稿/发布版本">
              reviewVersion={{ detail.notice.reviewVersion }}
              <span v-if="detail.notice.noticeVersion">
                / {{ detail.notice.noticeVersion }}
              </span>
            </el-descriptions-item>
            <el-descriptions-item label="范围">
              {{ detail.scope.campus }} · {{ detail.notice.buildingId }} ·
              {{ detail.notice.date }} · {{ detail.notice.periodPair }} 节
            </el-descriptions-item>
            <el-descriptions-item label="来源 / 预期条数">
              {{ sourceTypeLabel(detail.notice.sourceType) }} /
              {{ detail.expectedRowCount ?? '未提供' }}
            </el-descriptions-item>
            <el-descriptions-item label="对比版本">
              {{ detail.notice.comparedNoticeVersion ?? '无现行版本（null）' }}
            </el-descriptions-item>
            <el-descriptions-item label="变更摘要">
              {{ formatDiffSummary(detail.notice.diffSummary, detail.notice.isZeroEmptyList) }}
            </el-descriptions-item>
            <el-descriptions-item label="异常 / 容量差">
              <span :class="detail.notice.unresolvedErrorCount > 0 ? 'count-danger' : 'muted'">
                异常 {{ detail.notice.unresolvedErrorCount }}
              </span>
              /
              <span :class="detail.notice.capacityDiffCount > 0 ? 'count-warning' : 'muted'">
                容量差 {{ detail.notice.capacityDiffCount }}
              </span>
            </el-descriptions-item>
            <el-descriptions-item label="审核截止时间">
              {{ formatCampusTime(detail.notice.reviewDueAt) }}
            </el-descriptions-item>
          </el-descriptions>

          <div class="drawer-section">
            <h2 class="section-title">归档原件（IF-A-10c）</h2>
            <el-alert
              v-if="downloadError"
              type="error"
              show-icon
              :title="`下载失败：${downloadError}`"
              class="section-alert"
              @close="downloadError = ''"
            />
            <div v-if="detail.files.length === 0" class="muted">暂无归档文件元数据</div>
            <div v-else class="file-list">
              <div v-for="file in detail.files" :key="file.fileId" class="file-card">
                <div class="file-info">
                  <strong>{{ fileRoleLabel(file.fileRole) }}</strong>
                  <span class="muted">{{ file.originalFilename }}（{{ formatBytes(file.fileSizeBytes) }}）</span>
                </div>
                <el-button
                  size="small"
                  :loading="downloadingRole === file.fileRole"
                  @click="onDownloadFile(file.fileRole)"
                >
                  下载
                </el-button>
              </div>
            </div>
          </div>

          <div v-if="isWechatPending" class="drawer-section wechat-workbench">
            <div class="wechat-pane">
              <h2 class="section-title">公众号原图预览（点击放大）</h2>
              <div v-if="wechatPreviewLoading" class="preview-placeholder muted">原图加载中...</div>
              <el-alert
                v-else-if="wechatPreviewError"
                type="error"
                :closable="false"
                show-icon
                :title="`原图预览加载失败：${wechatPreviewError}`"
              />
              <el-image
                v-else-if="wechatPreviewUrl"
                :src="wechatPreviewUrl"
                :preview-src-list="[wechatPreviewUrl]"
                preview-teleported
                fit="contain"
                class="wechat-preview-img"
              />
              <div v-else class="preview-placeholder muted">暂未找到可预览的归档图片</div>
            </div>

            <div class="wechat-pane">
              <div class="section-header">
                <h2 class="section-title">
                  对照原图勾选 {{ detail.notice.buildingId }} 空闲教室（已选 {{ selectedRoomIds.length }} 间）
                </h2>
              </div>
              <el-alert
                v-if="convertError"
                type="error"
                :closable="false"
                show-icon
                :title="convertError"
                class="section-alert"
              />
              <div class="room-picker-toolbar">
                <el-input
                  v-model="roomSearchKeyword"
                  placeholder="搜索教室号（如 B204 / 302）"
                  clearable
                  size="small"
                />
                <el-button size="small" @click="selectAllFilteredRooms">全选筛选</el-button>
                <el-button size="small" @click="clearSelectedRooms">清空</el-button>
              </div>
              <AsyncPanel
                :loading="roomCatalogLoading"
                :error="roomCatalogError"
                :empty="!roomCatalogLoading && !roomCatalogError && groupedFilteredRooms.length === 0"
                empty-text="当前楼栋与场地类别下无匹配教室"
                @retry="retryLoadRoomCatalog"
              >
                <el-checkbox-group v-model="selectedRoomIds" class="room-floor-list">
                  <div v-for="group in groupedFilteredRooms" :key="group.floor" class="room-floor-group">
                    <div class="room-floor-label">{{ group.floor }} 层（{{ group.rooms.length }}）</div>
                    <div class="room-checkbox-grid">
                      <el-checkbox
                        v-for="room in group.rooms"
                        :key="room.roomId"
                        :value="room.roomId"
                        class="room-checkbox-item"
                      >
                        {{ room.roomNo }}
                      </el-checkbox>
                    </div>
                  </div>
                </el-checkbox-group>
              </AsyncPanel>
              <div class="wechat-convert-footer">
                <el-button
                  type="primary"
                  :loading="convertSubmitting"
                  :disabled="selectedRoomIds.length === 0"
                  @click="submitWechatAsExcel"
                >
                  生成教务清单并提交待审（已选 {{ selectedRoomIds.length }} 间）
                </el-button>
                <span class="muted small-text">
                  提交后将生成标准 .xlsx 并跳转至新待审单，一键确认即可发布。
                </span>
              </div>
            </div>
          </div>

          <div v-else-if="hasWechatImageFile" class="drawer-section">
            <h2 class="section-title">公众号原图预览（点击放大）</h2>
            <div v-if="wechatPreviewLoading" class="preview-placeholder muted">原图加载中...</div>
            <el-alert
              v-else-if="wechatPreviewError"
              type="error"
              :closable="false"
              show-icon
              :title="`原图预览加载失败：${wechatPreviewError}`"
            />
            <el-image
              v-else-if="wechatPreviewUrl"
              :src="wechatPreviewUrl"
              :preview-src-list="[wechatPreviewUrl]"
              preview-teleported
              fit="contain"
              class="wechat-preview-img"
            />
          </div>

          <div class="drawer-section">
            <div class="section-header">
              <h2 class="section-title">明细行校验（{{ filteredRows.length }}/{{ detail.rows.length }}）</h2>
              <el-radio-group v-model="rowFilter" size="small">
                <el-radio-button value="all">全部</el-radio-button>
                <el-radio-button value="error">仅异常行</el-radio-button>
                <el-radio-button value="diff">仅容量差</el-radio-button>
              </el-radio-group>
            </div>

            <el-table :data="filteredRows" border size="small" max-height="360">
              <el-table-column prop="rowNo" label="#" width="50" />
              <el-table-column label="原始场地名" min-width="116">
                <template #default="{ row }">{{ row.rawVenueName ?? '—' }}</template>
              </el-table-column>
              <el-table-column label="修正/匹配教室" min-width="126">
                <template #default="{ row }">
                  <div>{{ row.matchedRoomId ?? '未匹配' }}</div>
                  <div v-if="row.draftVenueName && row.draftVenueName !== row.rawVenueName" class="muted small-text">
                    草稿：{{ row.draftVenueName }}
                  </div>
                </template>
              </el-table-column>
              <el-table-column label="教务/布局座位数" width="136">
                <template #default="{ row }">
                  <span>{{ row.academicSeatCount ?? row.rawSeatCountText ?? '—' }}</span>
                  <span class="muted"> / {{ row.layoutCapacitySnapshot ?? '—' }}</span>
                  <el-tag v-if="row.hasCapacityDiff" type="warning" size="small" class="inline-tag">
                    有差异
                  </el-tag>
                </template>
              </el-table-column>
              <el-table-column label="状态" width="84">
                <template #default="{ row }">
                  <el-tag :type="rowStatusTagType(row.rowStatus)" size="small">
                    {{ rowStatusLabel(row.rowStatus) }}
                  </el-tag>
                </template>
              </el-table-column>
              <el-table-column label="异常说明" min-width="140">
                <template #default="{ row }">
                  <span v-if="row.errorReason" class="count-danger">
                    {{ row.errorField ? `${row.errorField}: ` : '' }}{{ row.errorReason }}
                  </span>
                  <span v-else class="muted">—</span>
                </template>
              </el-table-column>
              <el-table-column
                v-if="detail.notice.status === 'PENDING_REVIEW'"
                label="操作"
                width="74"
                fixed="right"
              >
                <template #default="{ row }">
                  <el-button link type="primary" size="small" @click="openRowEditor(row)">
                    修正
                  </el-button>
                </template>
              </el-table-column>
            </el-table>
          </div>

          <div v-if="detail.notice.status === 'PENDING_REVIEW'" class="verify-footer">
            <el-alert
              v-if="!confirmGuard.allowed"
              type="warning"
              :closable="false"
              show-icon
              :title="confirmGuard.reason"
              class="section-alert"
            />
            <el-input
              v-model="verifyRemark"
              placeholder="审核备注（驳回建议填写原因，可选，≤512 字符）"
              maxlength="512"
              show-word-limit
              class="verify-remark"
            />
            <div class="verify-actions">
              <el-button
                type="danger"
                plain
                :loading="verifySubmitting"
                @click="submitVerify('REJECT')"
              >
                整份驳回（REJECT）
              </el-button>
              <el-button
                type="primary"
                :loading="verifySubmitting"
                :disabled="!confirmGuard.allowed"
                @click="submitVerify('CONFIRM')"
              >
                确认发布（CONFIRM）
              </el-button>
            </div>
          </div>

          <details v-if="detailTraceId" class="trace-details muted">
            <summary>调试信息</summary>
            <span>traceId：{{ detailTraceId }}</span>
          </details>
        </template>
      </AsyncPanel>
    </el-drawer>

    <!-- 明细行修正弹窗（IF-A-10d） -->
    <el-dialog v-model="rowDialogVisible" title="修正待审明细行" width="520px" destroy-on-close>
      <el-alert
        v-if="rowError"
        type="error"
        :closable="false"
        show-icon
        :title="rowError"
        class="section-alert"
      />
      <el-descriptions v-if="editingRow" :column="2" border size="small" class="drawer-section">
        <el-descriptions-item label="行号">{{ editingRow.rowNo }}</el-descriptions-item>
        <el-descriptions-item label="原场地名（只读）">
          {{ editingRow.rawVenueName ?? '—' }}
        </el-descriptions-item>
        <el-descriptions-item label="原座位数文本（只读）">
          {{ editingRow.rawSeatCountText ?? '—' }}
        </el-descriptions-item>
        <el-descriptions-item label="原状态">
          {{ rowStatusLabel(editingRow.rowStatus) }}
        </el-descriptions-item>
      </el-descriptions>
      <el-form label-width="112px" @submit.prevent="submitRowCorrection">
        <el-form-item label="修正场地名">
          <el-input v-model="rowForm.draftVenueName" placeholder="如 博2-B204" maxlength="128" />
        </el-form-item>
        <el-form-item label="匹配教室编号">
          <el-input v-model="rowForm.matchedRoomId" placeholder="如 B2-B204（可选）" maxlength="64" />
        </el-form-item>
        <el-form-item label="核定座位数">
          <el-input v-model="rowForm.academicSeatCount" placeholder="非负整数（可选）" />
        </el-form-item>
        <el-form-item label="修正原因" required>
          <el-input
            v-model="rowForm.correctionReason"
            type="textarea"
            :rows="2"
            maxlength="255"
            show-word-limit
            placeholder="请说明修正依据（必填）"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="rowDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="rowSubmitting" @click="submitRowCorrection">
          保存修正并重验
        </el-button>
      </template>
    </el-dialog>
  </section>
</template>

<style scoped>
.notices-page {
  --a-warn-tint: color-mix(in srgb, var(--c-reserved) 12%, var(--c-surface));
  --a-warn-border: color-mix(in srgb, var(--c-reserved) 35%, var(--c-surface));
  --a-danger-tint: color-mix(in srgb, var(--c-occupied) 12%, var(--c-surface));
  --a-danger-border: color-mix(in srgb, var(--c-occupied) 35%, var(--c-surface));
  --a-free-tint: color-mix(in srgb, var(--c-free) 12%, var(--c-surface));
  --a-free-border: color-mix(in srgb, var(--c-free) 35%, var(--c-surface));
  --a-surface-subtle: color-mix(in srgb, var(--c-bg) 72%, var(--c-surface));
}

.notices-header {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  gap: 16px;
  flex-wrap: wrap;
}

.header-actions {
  display: flex;
  flex-direction: column;
  align-items: flex-end;
  gap: 10px;
}

.header-stats {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

.stat-chip {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 5px 12px;
  border-radius: 10px;
  background: var(--a-surface-subtle);
  border: 1px solid var(--c-border);
  font-size: 13px;
  color: var(--c-text);
  font-variant-numeric: tabular-nums;
}

.stat-warning {
  background: var(--a-warn-tint);
  border-color: var(--a-warn-border);
  color: var(--c-reserved);
}

.stat-danger {
  background: var(--a-danger-tint);
  border-color: var(--a-danger-border);
  color: var(--c-occupied);
}

.stat-success {
  background: var(--a-free-tint);
  border-color: var(--a-free-border);
  color: var(--c-free);
}

.action-buttons {
  display: flex;
  gap: 8px;
}

.filter-bar {
  display: flex;
  flex-wrap: wrap;
  align-items: flex-end;
  gap: 14px;
  padding: 16px 18px;
  margin: 4px 0 18px;
  border-radius: 12px;
  background: var(--a-surface-subtle);
  border: 1px solid var(--c-border);
}

.filter-field {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.filter-grow {
  flex: 1;
  min-width: 180px;
}

.filter-label {
  font-size: 12px;
  color: var(--c-muted);
}

.filter-actions {
  display: flex;
  gap: 8px;
}

.pagination-bar {
  display: flex;
  justify-content: space-between;
  align-items: center;
  flex-wrap: wrap;
  gap: 12px;
  margin-top: 16px;
}

.count-danger {
  color: var(--c-occupied);
  font-weight: 600;
}

.count-warning {
  color: var(--c-reserved);
  font-weight: 600;
}

.drawer-section {
  margin-bottom: 18px;
}

.section-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
  flex-wrap: wrap;
  gap: 10px;
  margin-bottom: 10px;
}

.section-title {
  font-size: 15px;
  font-weight: 600;
  color: var(--c-text);
  margin: 0 0 10px;
}

.section-header .section-title {
  margin-bottom: 0;
}

.section-alert {
  margin-bottom: 14px;
}

.file-list {
  display: grid;
  gap: 8px;
}

.file-card {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 12px;
  padding: 10px 14px;
  border-radius: 10px;
  border: 1px solid var(--c-border);
  background: var(--a-surface-subtle);
}

.file-info {
  display: flex;
  flex-direction: column;
  gap: 2px;
  overflow-wrap: anywhere;
}

.inline-fields {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  align-items: center;
}

.inline-tag {
  margin-left: 6px;
}

.small-text {
  font-size: 12px;
}

.file-name {
  margin-left: 10px;
  font-size: 12px;
}

.advanced-options {
  margin-top: 8px;
  padding: 10px 14px;
  border-radius: 10px;
  border: 1px solid var(--c-border);
  background: var(--a-surface-subtle);
}

.advanced-options summary {
  cursor: pointer;
  font-size: 13px;
  color: var(--c-muted);
}

.advanced-options-body {
  margin-top: 12px;
}

.field-hint {
  width: 100%;
  margin-top: 4px;
  font-size: 12px;
  line-height: 1.5;
}

.wechat-workbench {
  display: grid;
  grid-template-columns: minmax(0, 1.1fr) minmax(0, 1fr);
  gap: 16px;
  align-items: start;
}

.wechat-pane {
  padding: 14px;
  border-radius: 12px;
  border: 1px solid var(--c-border);
  background: var(--a-surface-subtle);
  min-width: 0;
}

.wechat-preview-img {
  width: 100%;
  max-height: 520px;
  overflow-y: auto;
  display: block;
  border-radius: 8px;
  border: 1px solid var(--c-border);
  background: var(--c-surface);
}

.preview-placeholder {
  padding: 36px 16px;
  text-align: center;
  border-radius: 8px;
  border: 1px dashed var(--c-border);
  background: var(--c-surface);
}

.room-picker-toolbar {
  display: flex;
  gap: 8px;
  align-items: center;
  margin-bottom: 10px;
}

.room-floor-list {
  display: grid;
  gap: 10px;
  max-height: 360px;
  overflow-y: auto;
  padding-right: 4px;
}

.room-floor-group {
  padding: 10px;
  border-radius: 8px;
  border: 1px solid var(--c-border);
  background: var(--c-surface);
}

.room-floor-label {
  font-size: 12px;
  font-weight: 600;
  color: var(--c-muted);
  margin-bottom: 6px;
}

.room-checkbox-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(84px, 1fr));
  gap: 4px 8px;
}

.room-checkbox-item {
  margin-right: 0;
}

.wechat-convert-footer {
  display: flex;
  flex-direction: column;
  gap: 6px;
  margin-top: 12px;
  align-items: flex-start;
}

@media (max-width: 900px) {
  .wechat-workbench {
    grid-template-columns: 1fr;
  }
}

.verify-footer {
  padding: 16px;
  border-radius: 12px;
  border: 1px solid var(--c-border);
  background: var(--a-surface-subtle);
  margin-top: 8px;
}

.verify-remark {
  margin-bottom: 12px;
}

.verify-actions {
  display: flex;
  justify-content: flex-end;
  gap: 10px;
  flex-wrap: wrap;
}

.trace-details {
  margin-top: 14px;
  font-size: 12px;
  overflow-wrap: anywhere;
}

.trace-details summary {
  cursor: pointer;
}

@media (max-width: 760px) {
  .header-actions {
    align-items: flex-start;
  }

  .filter-bar {
    padding: 12px;
  }
}
</style>
