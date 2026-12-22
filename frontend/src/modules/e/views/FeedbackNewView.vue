<script setup lang="ts">
import { ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ApiError } from '@/api/client'
import {
  fetchDemoFeedbackContext,
  PROBLEM_TYPE_OPTIONS,
  submitFeedback,
  todayInCampus,
  type FeedbackSubmitResult,
  type ProblemType,
} from '../api'
import { isContextExpired, ticketStatusLabel, validateFeedbackForm } from '../rules'

const route = useRoute()
const router = useRouter()

const roomId = ref('B2-B204')
const date = ref(typeof route.query.date === 'string' ? route.query.date : todayInCampus())
const slot = ref(typeof route.query.slot === 'string' ? route.query.slot : 'S1')
const ctx = ref(typeof route.query.ctx === 'string' ? route.query.ctx : '')
const expiresAt = ref<string | null>(null)
const ctxSource = ref<'query' | 'demo' | ''>(ctx.value ? 'query' : '')
const type = ref<ProblemType>('DAMAGED')
const description = ref('')
const contextLoading = ref(false)
const submitting = ref(false)
const errorMessage = ref('')
const success = ref<FeedbackSubmitResult | null>(null)

function errorText(error: unknown): string {
  if (error instanceof ApiError) {
    return `${error.message}${error.traceId ? `（traceId: ${error.traceId}）` : ''}`
  }
  return error instanceof Error ? error.message : '操作失败'
}

function formatTime(value: string | null): string {
  if (!value) return ''
  const time = Date.parse(value)
  return Number.isFinite(time) ? new Date(time).toLocaleString('zh-CN', { hour12: false }) : value
}

async function acquireContext() {
  errorMessage.value = ''
  success.value = null
  contextLoading.value = true
  try {
    const issued = await fetchDemoFeedbackContext(roomId.value, date.value, slot.value)
    ctx.value = issued.ctx
    expiresAt.value = issued.expiresAt
    ctxSource.value = 'demo'
  } catch (error) {
    ctx.value = ''
    expiresAt.value = null
    ctxSource.value = ''
    errorMessage.value = errorText(error)
  } finally {
    contextLoading.value = false
  }
}

async function submit() {
  if (submitting.value) return
  errorMessage.value = ''
  success.value = null
  const invalid = validateFeedbackForm({
    ctx: ctx.value,
    type: type.value,
    description: description.value,
  })
  if (invalid) {
    errorMessage.value = invalid
    return
  }
  if (isContextExpired(expiresAt.value)) {
    errorMessage.value = '反馈上下文已过期，请重新获取后再提交'
    return
  }
  submitting.value = true
  try {
    const result = await submitFeedback({
      ctx: ctx.value,
      type: type.value,
      description: description.value.trim(),
    })
    success.value = result.data
    description.value = ''
  } catch (error) {
    errorMessage.value = errorText(error)
  } finally {
    submitting.value = false
  }
}
</script>

<template>
  <div class="feedback-page">
    <div class="page-card">
      <h1 class="page-title">提交座位反馈</h1>
      <p class="page-subtitle">对座位损坏、公共设施或显示异常进行反馈，提交后将生成治理工单。</p>

      <section class="context-box" aria-label="反馈上下文">
        <div class="context-head">
          <strong>座位反馈上下文</strong>
          <el-tag v-if="ctx" type="success" size="small">已获取（{{ ctxSource === 'query' ? '来自座位图' : '演示获取' }}）</el-tag>
          <el-tag v-else type="info" size="small">未获取</el-tag>
        </div>
        <p v-if="ctx" class="context-desc">
          已绑定 {{ roomId }} 的座位反馈上下文
          <span v-if="expiresAt">，有效期至 {{ formatTime(expiresAt) }}</span>
          。签名上下文仅保存在当前页面内存中，不会写入本地存储。
        </p>
        <p v-else class="context-desc muted">
          请先在座位分布页选择空闲座位后进入本页；验收演示也可以直接获取 B2-B204 的演示上下文。
        </p>
        <div v-if="!ctx" class="context-form">
          <el-input v-model="roomId" size="small" style="width: 120px" placeholder="教室" />
          <el-date-picker
            v-model="date"
            type="date"
            size="small"
            value-format="YYYY-MM-DD"
            placeholder="日期"
            style="width: 140px"
          />
          <el-select v-model="slot" size="small" style="width: 88px">
            <el-option v-for="n in 12" :key="n" :label="`S${n}`" :value="`S${n}`" />
          </el-select>
          <el-button type="primary" size="small" :loading="contextLoading" @click="acquireContext">
            获取演示上下文
          </el-button>
        </div>
        <el-button v-else size="small" :loading="contextLoading" @click="acquireContext">
          重新获取上下文
        </el-button>
      </section>

      <el-alert
        v-if="errorMessage"
        type="error"
        :title="errorMessage"
        :closable="false"
        show-icon
        class="feedback-alert"
      />

      <el-alert
        v-if="success"
        type="success"
        :closable="false"
        show-icon
        class="feedback-alert"
        :title="`反馈已提交，工单号 ${success.ticketNo}`"
      >
        <div class="success-detail">
          当前状态：{{ ticketStatusLabel(success.status) }} · 提交时间：{{ formatTime(success.createdAt) }}
          <div class="success-actions">
            <el-button type="primary" size="small" @click="router.push('/feedback/mine')">查看我的反馈</el-button>
            <el-button size="small" @click="success = null">继续提交</el-button>
          </div>
        </div>
      </el-alert>

      <el-form label-position="top" class="feedback-form" @submit.prevent="submit">
        <el-form-item label="问题类型" required>
          <el-select v-model="type" style="width: 100%">
            <el-option
              v-for="item in PROBLEM_TYPE_OPTIONS"
              :key="item.value"
              :label="item.label"
              :value="item.value"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="问题描述" required>
          <el-input
            v-model="description"
            type="textarea"
            :rows="5"
            maxlength="500"
            show-word-limit
            placeholder="请描述现场看到的问题，例如：座位面板松动、桌面损坏等"
          />
        </el-form-item>
        <el-form-item>
          <el-button type="primary" native-type="submit" :loading="submitting" :disabled="!ctx">
            提交反馈
          </el-button>
          <el-button @click="router.push('/feedback/mine')">我的反馈</el-button>
        </el-form-item>
      </el-form>
    </div>
  </div>
</template>

<style scoped>
.context-box {
  border: 1px dashed var(--c-border);
  border-radius: var(--radius);
  padding: 14px;
  margin-bottom: 16px;
  background: #fbfcfe;
}
.context-head {
  display: flex;
  gap: 10px;
  align-items: center;
  margin-bottom: 6px;
}
.context-desc {
  margin: 0 0 10px;
  font-size: 13px;
}
.context-form {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  align-items: center;
}
.feedback-alert {
  margin-bottom: 16px;
}
.success-detail {
  margin-top: 6px;
  font-size: 13px;
}
.success-actions {
  margin-top: 10px;
  display: flex;
  gap: 8px;
}
.feedback-form {
  max-width: 640px;
}
</style>
