<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import { ApiError } from '@/api/client'
import AsyncPanel from '@/components/AsyncPanel.vue'
import { todayInCampus } from '../api'
import {
  getOpeningRules,
  listAuditLogs,
  listCalendars,
  putOpeningRules,
  resolveNoticeHandover,
  upsertCalendarDate,
  type AuditLogItem,
  type CalendarItem,
  type OpeningRuleData,
  type ResolveNoticeHandoverResult,
} from '../governanceApi'
import {
  DAY_TYPE_OPTIONS,
  dayTypeLabel,
  HANDOVER_RESOLVE_STATUS_OPTIONS,
  validateCalendarForm,
  validateOpeningRuleForm,
  validateResolveHandoverForm,
} from '../governanceRules'
import { isoWeekdayFromDate } from '../noticeRules'
import { formatCampusTime } from '../rules'

const activeTab = ref<'rules' | 'calendars' | 'audit' | 'handover'>('rules')

// 开放规则 Tab（IF-A-11a/b）
const ruleQueryVersion = ref('')
const currentRule = ref<OpeningRuleData | null>(null)
const ruleLoading = ref(false)
const ruleError = ref('')
const ruleSubmitting = ref(false)
const ruleSuccess = ref('')
const ruleFormError = ref('')
const ruleForm = reactive({
  baseVersion: '',
  reviewTimeoutMinutes: 60,
  prefetchHourLocal: 7,
  slotMappingText: '{}',
  validityPolicyText: '{}',
  disablePolicyText: '{}',
  changeReason: '',
})

// 校历 Tab（A-API-20/21）
const calendarFilters = reactive({
  from: '',
  to: '',
  termCode: '',
})
const calendars = ref<CalendarItem[]>([])
const calendarLoading = ref(false)
const calendarError = ref('')
const calendarDialogVisible = ref(false)
const calendarSubmitting = ref(false)
const calendarFormError = ref('')
const calendarForm = reactive({
  calendarDate: todayInCampus(),
  termCode: '2026-2027-1',
  academicWeek: 16,
  weekday: isoWeekdayFromDate(todayInCampus()),
  dayType: 'TEACHING_DAY',
  collectionEnabled: true,
  remark: '',
})

// 审计日志 Tab（A-API-22）
const auditFilters = reactive({
  noticeId: '',
  taskId: '',
  targetId: '',
  traceId: '',
})
const auditLogs = ref<AuditLogItem[]>([])
const auditTotal = ref(0)
const auditPage = ref(1)
const auditPageSize = ref(20)
const auditLoading = ref(false)
const auditError = ref('')

// 移交工单处置 Tab（A-API-24）
const handoverForm = reactive({
  ticketNo: '',
  version: 1,
  status: 'CLOSED_NO_CHANGE' as 'CORRECTED' | 'CLOSED_NO_CHANGE',
  correctedNoticeVersion: '',
  conclusion: '',
})
const handoverSubmitting = ref(false)
const handoverError = ref('')
const handoverReceipt = ref<ResolveNoticeHandoverResult | null>(null)
const handoverAuditLogs = ref<AuditLogItem[]>([])
const handoverAuditLoading = ref(false)

let rulesController: AbortController | null = null
let calendarController: AbortController | null = null
let auditController: AbortController | null = null
let handoverController: AbortController | null = null

const handoverCount = computed(() => handoverAuditLogs.value.length)

function errorText(error: unknown): string {
  if (error instanceof ApiError) {
    return error.code ? `${error.message}（错误码 ${error.code}）` : error.message
  }
  return error instanceof Error ? error.message : '请求失败'
}

function isAbortError(error: unknown): boolean {
  return error instanceof DOMException && error.name === 'AbortError'
}

function prettyJson(value: unknown): string {
  if (value === null || value === undefined) return 'null'
  try {
    return JSON.stringify(value, null, 2)
  } catch {
    return String(value)
  }
}

function syncRuleForm(rule: OpeningRuleData) {
  ruleForm.baseVersion = rule.ruleVersion
  ruleForm.reviewTimeoutMinutes = rule.reviewTimeoutMinutes
  ruleForm.prefetchHourLocal = rule.prefetchHourLocal
  ruleForm.slotMappingText = prettyJson(rule.slotMapping)
  ruleForm.validityPolicyText = prettyJson(rule.validityPolicy)
  ruleForm.disablePolicyText = prettyJson(rule.disablePolicy)
  ruleForm.changeReason = ''
}

async function loadOpeningRule(version?: string) {
  rulesController?.abort()
  const controller = new AbortController()
  rulesController = controller
  ruleLoading.value = true
  ruleError.value = ''
  ruleSuccess.value = ''
  ruleFormError.value = ''
  try {
    const res = await getOpeningRules(version ?? ruleQueryVersion.value, controller.signal)
    if (controller.signal.aborted) return
    currentRule.value = res.data
    syncRuleForm(res.data)
  } catch (error) {
    if (controller.signal.aborted || isAbortError(error)) return
    ruleError.value = errorText(error)
  } finally {
    if (rulesController === controller) ruleLoading.value = false
  }
}

async function submitOpeningRule() {
  ruleFormError.value = ''
  ruleSuccess.value = ''
  const checked = validateOpeningRuleForm(ruleForm)
  if (checked.error || !checked.slotMapping || !checked.validityPolicy || !checked.disablePolicy) {
    ruleFormError.value = checked.error ?? '规则表单校验失败'
    return
  }
  ruleSubmitting.value = true
  try {
    const res = await putOpeningRules({
      baseVersion: ruleForm.baseVersion,
      reviewTimeoutMinutes: Number(ruleForm.reviewTimeoutMinutes),
      prefetchHourLocal: Number(ruleForm.prefetchHourLocal),
      slotMapping: checked.slotMapping,
      validityPolicy: checked.validityPolicy,
      disablePolicy: checked.disablePolicy,
      changeReason: ruleForm.changeReason,
    })
    currentRule.value = res.data
    ruleQueryVersion.value = ''
    syncRuleForm(res.data)
    ruleSuccess.value = `新版开放规则已发布：${res.data.ruleVersion}（seq=${res.data.versionSeq}）`
  } catch (error) {
    ruleFormError.value = errorText(error)
  } finally {
    ruleSubmitting.value = false
  }
}

async function loadCalendars() {
  calendarController?.abort()
  const controller = new AbortController()
  calendarController = controller
  calendarLoading.value = true
  calendarError.value = ''
  try {
    const res = await listCalendars(
      {
        from: calendarFilters.from || undefined,
        to: calendarFilters.to || undefined,
        termCode: calendarFilters.termCode || undefined,
      },
      controller.signal,
    )
    if (controller.signal.aborted) return
    calendars.value = res.data.items
  } catch (error) {
    if (controller.signal.aborted || isAbortError(error)) return
    calendars.value = []
    calendarError.value = errorText(error)
  } finally {
    if (calendarController === controller) calendarLoading.value = false
  }
}

function openCalendarDialog(item?: CalendarItem) {
  calendarFormError.value = ''
  if (item) {
    calendarForm.calendarDate = item.calendarDate
    calendarForm.termCode = item.termCode
    calendarForm.academicWeek = item.academicWeek
    calendarForm.weekday = item.weekday
    calendarForm.dayType = item.dayType
    calendarForm.collectionEnabled = item.collectionEnabled
    calendarForm.remark = ''
  } else {
    const today = todayInCampus()
    calendarForm.calendarDate = today
    calendarForm.weekday = isoWeekdayFromDate(today)
    calendarForm.remark = ''
  }
  calendarDialogVisible.value = true
}

function onCalendarDateChange(value: string) {
  calendarForm.calendarDate = value
  if (/^\d{4}-\d{2}-\d{2}$/.test(value)) {
    calendarForm.weekday = isoWeekdayFromDate(value)
  }
}

async function submitCalendar() {
  calendarFormError.value = ''
  const err = validateCalendarForm(calendarForm)
  if (err) {
    calendarFormError.value = err
    return
  }
  calendarSubmitting.value = true
  try {
    await upsertCalendarDate(calendarForm.calendarDate, {
      termCode: calendarForm.termCode,
      academicWeek: Number(calendarForm.academicWeek),
      weekday: Number(calendarForm.weekday),
      dayType: calendarForm.dayType,
      collectionEnabled: calendarForm.collectionEnabled,
      remark: calendarForm.remark || undefined,
    })
    calendarDialogVisible.value = false
    await loadCalendars()
  } catch (error) {
    calendarFormError.value = errorText(error)
  } finally {
    calendarSubmitting.value = false
  }
}

async function loadAuditLogs() {
  auditController?.abort()
  const controller = new AbortController()
  auditController = controller
  auditLoading.value = true
  auditError.value = ''
  try {
    const res = await listAuditLogs(
      {
        noticeId: auditFilters.noticeId || undefined,
        taskId: auditFilters.taskId || undefined,
        targetId: auditFilters.targetId || undefined,
        traceId: auditFilters.traceId || undefined,
        page: auditPage.value,
        pageSize: auditPageSize.value,
      },
      controller.signal,
    )
    if (controller.signal.aborted) return
    auditLogs.value = res.data.items
    auditTotal.value = res.data.total
  } catch (error) {
    if (controller.signal.aborted || isAbortError(error)) return
    auditLogs.value = []
    auditTotal.value = 0
    auditError.value = errorText(error)
  } finally {
    if (auditController === controller) auditLoading.value = false
  }
}

function onAuditSearch() {
  auditPage.value = 1
  void loadAuditLogs()
}

function onAuditReset() {
  auditFilters.noticeId = ''
  auditFilters.taskId = ''
  auditFilters.targetId = ''
  auditFilters.traceId = ''
  auditPage.value = 1
  void loadAuditLogs()
}

async function loadHandoverAuditLogs() {
  handoverController?.abort()
  const controller = new AbortController()
  handoverController = controller
  handoverAuditLoading.value = true
  try {
    const res = await listAuditLogs({ page: 1, pageSize: 50 }, controller.signal)
    if (controller.signal.aborted) return
    handoverAuditLogs.value = res.data.items.filter((item) => item.eventCategory === 'HANDOVER')
  } catch {
    if (!controller.signal.aborted) handoverAuditLogs.value = []
  } finally {
    if (handoverController === controller) handoverAuditLoading.value = false
  }
}

async function submitResolveHandover() {
  handoverError.value = ''
  handoverReceipt.value = null
  const err = validateResolveHandoverForm(handoverForm)
  if (err) {
    handoverError.value = err
    return
  }
  handoverSubmitting.value = true
  try {
    const res = await resolveNoticeHandover(handoverForm.ticketNo, {
      version: Number(handoverForm.version),
      status: handoverForm.status,
      correctedNoticeVersion:
        handoverForm.status === 'CORRECTED' ? handoverForm.correctedNoticeVersion : null,
      conclusion: handoverForm.conclusion,
    })
    handoverReceipt.value = res.data
    await Promise.all([loadHandoverAuditLogs(), loadAuditLogs()])
  } catch (error) {
    handoverError.value = errorText(error)
  } finally {
    handoverSubmitting.value = false
  }
}

onMounted(() => {
  void loadOpeningRule()
  void loadCalendars()
  void loadAuditLogs()
  void loadHandoverAuditLogs()
})

onBeforeUnmount(() => {
  rulesController?.abort()
  calendarController?.abort()
  auditController?.abort()
  handoverController?.abort()
})
</script>

<template>
  <section class="page-card gov-page">
    <div class="gov-header">
      <div>
        <h1 class="page-title">规则与审计</h1>
        <p class="page-subtitle">
          维护开放规则版本、校历教学周映射、只追加审计日志追溯及公告错误移交工单处置。
        </p>
      </div>
      <div class="gov-stats">
        <span class="stat-chip">当前规则 <strong>{{ currentRule?.ruleVersion ?? '—' }}</strong></span>
        <span class="stat-chip">审计总条数 <strong>{{ auditTotal }}</strong></span>
        <span class="stat-chip">近期移交 <strong>{{ handoverCount }}</strong></span>
      </div>
    </div>

    <el-tabs v-model="activeTab" class="gov-tabs">
      <!-- Tab 1: 开放规则 -->
      <el-tab-pane label="开放规则（IF-A-11a/b）" name="rules">
        <div class="toolbar-row">
          <el-input
            v-model="ruleQueryVersion"
            placeholder="留空读取当前生效版，或输入如 RULE-2026-V1.0"
            clearable
            style="width: 300px"
          />
          <el-button :loading="ruleLoading" @click="loadOpeningRule()">读取规则</el-button>
          <el-button
            plain
            @click="
              () => {
                ruleQueryVersion = ''
                loadOpeningRule('')
              }
            "
          >
            回到现行版
          </el-button>
        </div>

        <AsyncPanel
          :loading="ruleLoading"
          :error="ruleError"
          :empty="!ruleLoading && !ruleError && !currentRule"
          empty-text="暂未查询到开放规则"
          @retry="loadOpeningRule()"
        >
          <template v-if="currentRule">
            <el-descriptions :column="3" border size="small" class="section-gap">
              <el-descriptions-item label="规则版本">
                <code>{{ currentRule.ruleVersion }}</code>
              </el-descriptions-item>
              <el-descriptions-item label="是否当前生效">
                <el-tag :type="currentRule.isCurrent ? 'success' : 'info'" size="small">
                  {{ currentRule.isCurrent ? '现行生效' : '历史版本' }}
                </el-tag>
              </el-descriptions-item>
              <el-descriptions-item label="生效时间">
                {{ formatCampusTime(currentRule.effectiveAt) }}
              </el-descriptions-item>
            </el-descriptions>

            <el-alert
              v-if="ruleSuccess"
              type="success"
              :closable="false"
              show-icon
              :title="ruleSuccess"
              class="section-gap"
            />
            <el-alert
              v-if="ruleFormError"
              type="error"
              :closable="false"
              show-icon
              :title="ruleFormError"
              class="section-gap"
            />

            <el-form label-width="140px" class="rule-form" @submit.prevent="submitOpeningRule">
              <el-form-item label="基线版本" required>
                <el-input v-model="ruleForm.baseVersion" readonly style="width: 240px" />
              </el-form-item>
              <el-form-item label="超时与预取" required>
                <div class="inline-row">
                  <label class="inline-label">
                    待审超时（分钟）
                    <el-input-number v-model="ruleForm.reviewTimeoutMinutes" :min="5" :max="1440" />
                  </label>
                  <label class="inline-label">
                    预取小时（0-23）
                    <el-input-number v-model="ruleForm.prefetchHourLocal" :min="0" :max="23" />
                  </label>
                </div>
              </el-form-item>
              <el-form-item label="时段映射 JSON" required>
                <el-input v-model="ruleForm.slotMappingText" type="textarea" :rows="6" />
              </el-form-item>
              <el-form-item label="有效期策略 JSON" required>
                <el-input v-model="ruleForm.validityPolicyText" type="textarea" :rows="4" />
              </el-form-item>
              <el-form-item label="停用优先级 JSON" required>
                <el-input v-model="ruleForm.disablePolicyText" type="textarea" :rows="4" />
              </el-form-item>
              <el-form-item label="变更原因" required>
                <el-input
                  v-model="ruleForm.changeReason"
                  placeholder="说明本次规则升版原因（必填，≤512 字符）"
                  maxlength="512"
                  show-word-limit
                />
              </el-form-item>
              <el-form-item>
                <el-button type="primary" :loading="ruleSubmitting" native-type="submit">
                  发布新版开放规则
                </el-button>
              </el-form-item>
            </el-form>
          </template>
        </AsyncPanel>
      </el-tab-pane>

      <!-- Tab 2: 校历维护 -->
      <el-tab-pane label="校历维护（A-API-20/21）" name="calendars">
        <div class="toolbar-row">
          <el-date-picker
            v-model="calendarFilters.from"
            type="date"
            value-format="YYYY-MM-DD"
            placeholder="起始日期"
            style="width: 150px"
          />
          <el-date-picker
            v-model="calendarFilters.to"
            type="date"
            value-format="YYYY-MM-DD"
            placeholder="结束日期"
            style="width: 150px"
          />
          <el-input
            v-model="calendarFilters.termCode"
            placeholder="学期码，如 2026-2027-1"
            clearable
            style="width: 180px"
          />
          <el-button @click="loadCalendars">查询</el-button>
          <el-button type="primary" @click="openCalendarDialog()">新增/更新单日校历</el-button>
        </div>

        <AsyncPanel
          :loading="calendarLoading"
          :error="calendarError"
          :empty="!calendarLoading && !calendarError && calendars.length === 0"
          empty-text="当前筛选范围内暂无校历记录"
          @retry="loadCalendars"
        >
          <el-table :data="calendars" border size="small">
            <el-table-column prop="calendarDate" label="日期" width="130" />
            <el-table-column prop="termCode" label="学期编码" width="140" />
            <el-table-column prop="academicWeek" label="教学周" width="88" align="center" />
            <el-table-column prop="weekday" label="星期" width="76" align="center" />
            <el-table-column label="日类型" width="120">
              <template #default="{ row }">{{ dayTypeLabel(row.dayType) }}</template>
            </el-table-column>
            <el-table-column label="采集开关" width="100" align="center">
              <template #default="{ row }">
                <el-tag :type="row.collectionEnabled ? 'success' : 'info'" size="small">
                  {{ row.collectionEnabled ? '启用' : '暂停' }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column label="操作" width="90">
              <template #default="{ row }">
                <el-button link type="primary" size="small" @click="openCalendarDialog(row)">
                  编辑
                </el-button>
              </template>
            </el-table-column>
          </el-table>
        </AsyncPanel>
      </el-tab-pane>

      <!-- Tab 3: 审计日志 -->
      <el-tab-pane label="审计日志（A-API-22）" name="audit">
        <div class="toolbar-row">
          <el-input v-model="auditFilters.noticeId" placeholder="noticeId" clearable style="width: 170px" />
          <el-input v-model="auditFilters.taskId" placeholder="taskId" clearable style="width: 170px" />
          <el-input v-model="auditFilters.targetId" placeholder="targetId" clearable style="width: 150px" />
          <el-input v-model="auditFilters.traceId" placeholder="traceId" clearable style="width: 170px" />
          <el-button type="primary" @click="onAuditSearch">查询</el-button>
          <el-button @click="onAuditReset">重置</el-button>
        </div>

        <AsyncPanel
          :loading="auditLoading"
          :error="auditError"
          :empty="!auditLoading && !auditError && auditLogs.length === 0"
          empty-text="暂无符合条件的审计日志"
          @retry="loadAuditLogs"
        >
          <el-table :data="auditLogs" border size="small">
            <el-table-column type="expand">
              <template #default="{ row }">
                <div class="snapshot-grid">
                  <div>
                    <strong>beforeSnapshot</strong>
                    <pre class="snapshot-pre">{{ prettyJson(row.beforeSnapshot) }}</pre>
                  </div>
                  <div>
                    <strong>afterSnapshot</strong>
                    <pre class="snapshot-pre">{{ prettyJson(row.afterSnapshot) }}</pre>
                  </div>
                </div>
              </template>
            </el-table-column>
            <el-table-column label="时间" width="166">
              <template #default="{ row }">{{ formatCampusTime(row.createdAt) }}</template>
            </el-table-column>
            <el-table-column prop="eventCategory" label="类别" width="100" />
            <el-table-column prop="actionType" label="动作" min-width="160" />
            <el-table-column label="对象" min-width="150">
              <template #default="{ row }">{{ row.targetType }} / {{ row.targetId }}</template>
            </el-table-column>
            <el-table-column label="操作者" min-width="140">
              <template #default="{ row }">{{ row.operatorId }}（{{ row.operatorRole }}）</template>
            </el-table-column>
            <el-table-column prop="resultCode" label="结果" width="76" align="center" />
          </el-table>

          <div class="pagination-row">
            <span class="muted">共 {{ auditTotal }} 条</span>
            <el-pagination
              background
              layout="sizes, prev, pager, next"
              :current-page="auditPage"
              :page-size="auditPageSize"
              :page-sizes="[10, 20, 50, 100]"
              :total="auditTotal"
              @current-change="
                (next: number) => {
                  auditPage = next
                  loadAuditLogs()
                }
              "
              @size-change="
                (nextSize: number) => {
                  auditPageSize = nextSize
                  auditPage = 1
                  loadAuditLogs()
                }
              "
            />
          </div>
        </AsyncPanel>
      </el-tab-pane>

      <!-- Tab 4: 移交工单处置 -->
      <el-tab-pane label="移交工单处置（A-API-24）" name="handover">
        <el-alert
          type="info"
          :closable="false"
          show-icon
          title="移交线索由模块 E（SERVICE_E）通过 A-API-23 登记；此处供资源管理员（RESOURCE_ADMIN）签收核查并登记处置回执。"
          class="section-gap"
        />
        <el-alert
          v-if="handoverError"
          type="error"
          :closable="false"
          show-icon
          :title="handoverError"
          class="section-gap"
        />
        <el-alert
          v-if="handoverReceipt"
          type="success"
          :closable="false"
          show-icon
          :title="`工单 ${handoverReceipt.ticketNo} 已处置为 ${handoverReceipt.status}（handoverId=${handoverReceipt.handoverId}）`"
          class="section-gap"
        />

        <el-form label-width="140px" class="rule-form section-gap" @submit.prevent="submitResolveHandover">
          <el-form-item label="工单编号 ticketNo" required>
            <el-input v-model="handoverForm.ticketNo" placeholder="如 TK-20261224-001" style="width: 260px" />
          </el-form-item>
          <el-form-item label="乐观锁版本" required>
            <el-input-number v-model="handoverForm.version" :min="1" :step="1" />
          </el-form-item>
          <el-form-item label="处置状态" required>
            <el-select v-model="handoverForm.status" style="width: 280px">
              <el-option
                v-for="opt in HANDOVER_RESOLVE_STATUS_OPTIONS"
                :key="opt.value"
                :label="opt.label"
                :value="opt.value"
              />
            </el-select>
          </el-form-item>
          <el-form-item
            label="更正公告版本"
            :required="handoverForm.status === 'CORRECTED'"
          >
            <el-input
              v-model="handoverForm.correctedNoticeVersion"
              :disabled="handoverForm.status === 'CLOSED_NO_CHANGE'"
              placeholder="CORRECTED 时必填已发布新公告版本号"
              maxlength="36"
              style="width: 300px"
            />
          </el-form-item>
          <el-form-item label="核查结论" required>
            <el-input
              v-model="handoverForm.conclusion"
              type="textarea"
              :rows="3"
              maxlength="1024"
              show-word-limit
              placeholder="填写核查结论与依据"
            />
          </el-form-item>
          <el-form-item>
            <el-button type="primary" :loading="handoverSubmitting" native-type="submit">
              提交工单处置
            </el-button>
          </el-form-item>
        </el-form>

        <h2 class="section-subtitle">近期移交审计记录（eventCategory=HANDOVER）</h2>
        <el-table v-loading="handoverAuditLoading" :data="handoverAuditLogs" border size="small">
          <el-table-column label="时间" width="166">
            <template #default="{ row }">{{ formatCampusTime(row.createdAt) }}</template>
          </el-table-column>
          <el-table-column prop="actionType" label="动作" min-width="180" />
          <el-table-column prop="targetId" label="工单号" width="160" />
          <el-table-column prop="operatorId" label="操作者" width="140" />
        </el-table>
      </el-tab-pane>
    </el-tabs>

    <el-dialog v-model="calendarDialogVisible" title="维护单日校历映射" width="520px" destroy-on-close>
      <el-alert
        v-if="calendarFormError"
        type="error"
        :closable="false"
        show-icon
        :title="calendarFormError"
        class="section-gap"
      />
      <el-form label-width="112px" @submit.prevent="submitCalendar">
        <el-form-item label="校历日期" required>
          <el-date-picker
            :model-value="calendarForm.calendarDate"
            type="date"
            value-format="YYYY-MM-DD"
            :clearable="false"
            @update:model-value="onCalendarDateChange"
          />
        </el-form-item>
        <el-form-item label="学期编码" required>
          <el-input v-model="calendarForm.termCode" maxlength="32" />
        </el-form-item>
        <el-form-item label="教学周/星期" required>
          <div class="inline-row">
            <el-input-number v-model="calendarForm.academicWeek" :min="1" :max="53" />
            <el-input-number v-model="calendarForm.weekday" :min="1" :max="7" />
          </div>
        </el-form-item>
        <el-form-item label="日类型" required>
          <el-select v-model="calendarForm.dayType" style="width: 180px">
            <el-option
              v-for="opt in DAY_TYPE_OPTIONS"
              :key="opt.value"
              :label="opt.label"
              :value="opt.value"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="启用自动采集">
          <el-switch v-model="calendarForm.collectionEnabled" />
        </el-form-item>
        <el-form-item label="备注">
          <el-input v-model="calendarForm.remark" maxlength="128" placeholder="可选" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="calendarDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="calendarSubmitting" @click="submitCalendar">
          保存校历
        </el-button>
      </template>
    </el-dialog>
  </section>
</template>

<style scoped>
.gov-page {
  --a-surface-subtle: color-mix(in srgb, var(--c-bg) 70%, var(--c-surface));
  --a-surface-chip: color-mix(in srgb, var(--c-bg) 88%, var(--c-border));
}

.gov-header {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  gap: 16px;
  flex-wrap: wrap;
  margin-bottom: 14px;
}

.gov-stats {
  display: flex;
  gap: 8px;
  flex-wrap: wrap;
}

.stat-chip {
  font-size: 13px;
  padding: 6px 12px;
  border-radius: 999px;
  background: var(--a-surface-chip);
  color: var(--c-text);
  border: 1px solid var(--c-border);
}

.toolbar-row {
  display: flex;
  flex-wrap: wrap;
  gap: 10px;
  align-items: center;
  margin-bottom: 14px;
}

.section-gap {
  margin-bottom: 14px;
}

.section-subtitle {
  font-size: 15px;
  margin: 12px 0 8px;
  color: var(--c-text);
}

.rule-form {
  padding: 16px;
  border-radius: 12px;
  border: 1px solid var(--c-border);
  background: var(--a-surface-subtle);
}

.inline-row {
  display: flex;
  flex-wrap: wrap;
  gap: 14px;
  align-items: center;
}

.inline-label {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  font-size: 13px;
  color: var(--c-muted);
}

.snapshot-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px;
  padding: 10px 14px;
  background: var(--a-surface-subtle);
}

.snapshot-pre {
  margin: 6px 0 0;
  padding: 8px;
  border-radius: 6px;
  border: 1px solid var(--c-border);
  background: var(--c-surface);
  font-size: 12px;
  overflow-x: auto;
  max-height: 220px;
}

.pagination-row {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-top: 14px;
  flex-wrap: wrap;
  gap: 10px;
}

@media (max-width: 800px) {
  .snapshot-grid {
    grid-template-columns: 1fr;
  }
}
</style>
