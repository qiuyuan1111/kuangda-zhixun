<script setup lang="ts">
import { computed, onBeforeUnmount, reactive, ref } from 'vue'
import dayjs from 'dayjs'
import utc from 'dayjs/plugin/utc'
import { ApiError } from '@/api/client'
import { createReport, downloadReport, getReport, type ReportView } from '../api'

dayjs.extend(utc)

const form = reactive({ from: '', to: '', roomId: '', prompt: '' })
const fromDate = ref<Date | null>(null)
const toDate = ref<Date | null>(null)

function toUtcIso(value: Date | null): string {
  return value ? dayjs(value).utc().format('YYYY-MM-DDTHH:mm:ss[Z]') : ''
}

function onFromChange(value: Date | null) {
  fromDate.value = value
  form.from = toUtcIso(value)
}

function onToChange(value: Date | null) {
  toDate.value = value
  form.to = toUtcIso(value)
}

const invalidRange = computed(() =>
  Boolean(fromDate.value && toDate.value && fromDate.value.getTime() > toDate.value.getTime()),
)
const report = ref<ReportView | null>(null)
const loading = ref(false)
const downloading = ref(false)
const errorMessage = ref('')
const message = ref('')
let timer: number | undefined

function stopPolling() {
  if (timer !== undefined) {
    window.clearInterval(timer)
    timer = undefined
  }
}

function errorText(error: unknown): string {
  if (error instanceof ApiError) {
    return `${error.message}${error.traceId ? `（traceId: ${error.traceId}）` : ''}`
  }
  return error instanceof Error ? error.message : '操作失败'
}

function statusTag(status: string): 'info' | 'warning' | 'success' | 'danger' {
  if (status === 'SUCCESS') return 'success'
  if (status === 'FAILED') return 'danger'
  if (status === 'PENDING') return 'warning'
  return 'info'
}

async function refreshReport(reportId: string) {
  try {
    const result = await getReport(reportId)
    report.value = result.data
    if (result.data.status === 'SUCCESS' || result.data.status === 'FAILED') stopPolling()
  } catch (error) {
    stopPolling()
    errorMessage.value = errorText(error)
  }
}

function startPolling(reportId: string) {
  stopPolling()
  timer = window.setInterval(() => {
    void refreshReport(reportId)
  }, 1500)
}

async function submit() {
  if (loading.value) return
  errorMessage.value = ''
  message.value = ''
  if (!form.from && !form.to && !form.roomId.trim() && !form.prompt.trim()) {
    errorMessage.value = '请至少填写时间范围、教室或自然语言描述之一'
    return
  }
  if (invalidRange.value) {
    errorMessage.value = '起始时间不能晚于结束时间'
    return
  }
  if (form.prompt.trim() && !form.from && !form.to && !form.roomId.trim()) {
    errorMessage.value = '自然语言范围需包含日期（如 2026-12-27）或教室（如 教室 B2-B204）'
    return
  }
  loading.value = true
  stopPolling()
  try {
    const result = await createReport({
      from: form.from || undefined,
      to: form.to || undefined,
      roomId: form.roomId.trim() || undefined,
      prompt: form.prompt.trim() || undefined,
    })
    report.value = result.data
    message.value = result.data.status === 'PENDING' ? '报告任务已提交，正在生成…' : '报告已生成'
    if (result.data.status === 'PENDING' || result.data.status === 'RUNNING') startPolling(result.data.reportId)
  } catch (error) {
    errorMessage.value = errorText(error)
  } finally {
    loading.value = false
  }
}

async function download() {
  const url = report.value?.downloadUrl
  if (!url || downloading.value) return
  downloading.value = true
  errorMessage.value = ''
  try {
    const blob = await downloadReport(url)
    const href = URL.createObjectURL(blob)
    const link = document.createElement('a')
    link.href = href
    link.download = `${report.value?.reportId ?? 'report'}.docx`
    document.body.appendChild(link)
    link.click()
    link.remove()
    URL.revokeObjectURL(href)
  } catch (error) {
    errorMessage.value = errorText(error)
  } finally {
    downloading.value = false
  }
}

onBeforeUnmount(stopPolling)
</script>

<template>
  <div class="reports">
    <div class="split topline">
      <div>
        <h1>运营报告</h1>
        <p class="muted">按时间范围、教室或自然语言生成运营报告，成功后下载 DOCX 文件。</p>
      </div>
    </div>
    <div class="panel padded stack">
      <div class="filters">
        <label>起始时间
          <el-date-picker
            :model-value="fromDate"
            type="datetime"
            :teleported="false"
            placeholder="选择起始日期时间"
            value-format="YYYY-MM-DDTHH:mm:ss"
            format="YYYY-MM-DD HH:mm:ss"
            clearable
            @update:model-value="onFromChange"
          />
        </label>
        <label>结束时间
          <el-date-picker
            :model-value="toDate"
            type="datetime"
            :teleported="false"
            placeholder="选择结束日期时间"
            value-format="YYYY-MM-DDTHH:mm:ss"
            format="YYYY-MM-DD HH:mm:ss"
            clearable
            @update:model-value="onToChange"
          />
        </label>
        <label>教室标识<input v-model="form.roomId" placeholder="如 B2-B204" maxlength="64" /></label>
      </div>
      <label>自然语言范围<input v-model="form.prompt" placeholder="如 2026-12-27 教室 B2-B204" maxlength="500" /></label>
      <p v-if="invalidRange" role="alert" class="alert">起始时间不能晚于结束时间</p>
      <div class="row">
        <button class="btn primary" :disabled="loading" @click="submit">{{ loading ? '提交中…' : '生成报告' }}</button>
      </div>
      <p v-if="errorMessage" role="alert" class="alert">{{ errorMessage }}</p>
      <p v-if="message" class="muted">{{ message }}</p>
    </div>
    <div v-if="report" class="panel padded stack">
      <div class="split">
        <div>
          <h3>报告任务 {{ report.reportId }}</h3>
          <p class="muted">创建时间：{{ report.createdAt }}</p>
        </div>
        <el-tag :type="statusTag(report.status)">{{ report.status }}</el-tag>
      </div>
      <div class="row">
        <button class="btn primary" :disabled="!report.downloadUrl || downloading" @click="download">
          {{ downloading ? '下载中…' : '下载 DOCX 报告' }}
        </button>
        <span v-if="!report.downloadUrl && report.status === 'SUCCESS'" class="muted">下载链接暂未返回</span>
      </div>
    </div>
  </div>
</template>

<style scoped>
.reports{display:grid;gap:18px}.filters{display:grid;grid-template-columns:repeat(auto-fit,minmax(180px,1fr));gap:12px}
label{display:grid;gap:6px;font-size:13px;color:var(--muted)}input{height:36px;border:1px solid var(--line);border-radius:8px;padding:0 10px}
.el-date-picker{width:100%}
.row{display:flex;align-items:center;gap:12px}.alert{color:#b42318}
</style>
