<script setup lang="ts">
import { ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import Glyph from '@/studio/Glyph.vue'
import { slotText } from '@/studio/context'
import { ApiError } from '@/api/client'
import {
  PROBLEM_TYPE_OPTIONS,
  submitFeedback,
  todayInCampus,
  type FeedbackSubmitResult,
  type ProblemType,
} from '../api'
import { isContextExpired, validateFeedbackForm } from '../rules'

const route = useRoute()
const router = useRouter()

const roomId = ref(typeof route.query.roomId === 'string' ? route.query.roomId : '')
const date = ref(typeof route.query.date === 'string' ? route.query.date : todayInCampus())
const slot = ref(typeof route.query.slot === 'string' ? route.query.slot : 'S1')
const ctx = ref(typeof route.query.ctx === 'string' ? route.query.ctx : '')
const expiresAt = ref(typeof route.query.expiresAt === 'string' ? route.query.expiresAt : '')
const type = ref<ProblemType>('DAMAGED')
const description = ref('')
const submitting = ref(false)
const errorMessage = ref('')
const success = ref<FeedbackSubmitResult | null>(null)

function errorText(error: unknown): string {
  if (error instanceof ApiError) {
    return `${error.message}${error.traceId ? `（traceId: ${error.traceId}）` : ''}`
  }
  return error instanceof Error ? error.message : '操作失败'
}

function returnToSeat() {
  if (!roomId.value) { void router.replace('/search'); return }
  void router.replace({path:'/rooms/'+encodeURIComponent(roomId.value),query:{date:date.value,slot:slot.value}})
}

async function submit() {
  if (submitting.value || success.value) return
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
    errorMessage.value = '选座信息已过期，请返回重新选座。'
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
    void router.replace({path:'/feedback/new'})
    description.value = ''
  } catch (error) {
    errorMessage.value = errorText(error)
  } finally {
    submitting.value = false
  }
}
</script>
<template>
  <section class="formbox">
    <button v-if="!success && ctx" class="back" @click="returnToSeat"><Glyph name="Back"/>返回座位图</button>
    <div v-if="success" class="panel done blank">
      <Glyph name="CircleCheck" :size="54"/><h1>反馈已提交</h1>
      <p>工单 {{success.ticketNo}} 已转交管理员核查。</p>
      <RouterLink class="btn primary" to="/feedback/mine">查看我的反馈</RouterLink>
      <RouterLink to="/search">返回寻座首页</RouterLink>
    </div>
    <div v-else-if="!ctx" class="panel blank"><Glyph name="Aim" :size="32"/>请先从座位图上选择要反馈的位置。<RouterLink class="btn primary" to="/search">查找教室</RouterLink></div>
    <form v-else @submit.prevent="submit" class="panel padded stack">
      <h1>反馈座位问题</h1>
      <div class="place row"><Glyph name="Location"/><b>{{roomId}}</b><span>{{date}} · {{slotText(slot)}}</span></div>
      <h3>问题类型</h3>
      <div class="types">
        <button v-for="(t,i) in PROBLEM_TYPE_OPTIONS" :key="t.value" type="button" :class="{selected:type===t.value}" :aria-pressed="type===t.value" @click="type=t.value">
          <Glyph :name="i===0?'Warning':i===1?'Setting':'View'" :size="23"/>{{t.label}}
        </button>
      </div>
      <label for="memo"><strong>现场情况</strong></label>
      <textarea id="memo" rows="5" maxlength="500" v-model="description" placeholder="例如，椅背松动，无法正常使用。" required></textarea>
      <div class="muted small count">{{description.length}} / 500</div>
      <p v-if="errorMessage" role="alert" class="alert">{{errorMessage}}</p>
      <button class="btn primary" :disabled="submitting || !description.trim()">{{submitting?'提交中…':'提交反馈'}}</button>
    </form>
  </section>
</template>
<style scoped>
.formbox{max-width:715px;margin:auto}.formbox form{padding:clamp(16px,3.8vw,38px);gap:18px}.place{background:#edf6f1;color:var(--teal);padding:15px;border-radius:10px;margin-bottom:9px}.place span{color:var(--muted)}
.types{display:grid;grid-template-columns:repeat(3,1fr);gap:10px;margin-bottom:8px}.types button{border:1px solid var(--line);border-radius:11px;background:white;padding:20px 5px;display:grid;justify-items:center;gap:11px}.types button.selected{background:#eff9f5;color:var(--teal);border-color:var(--teal);font-weight:600}
textarea{resize:vertical}.count{text-align:right;margin-top:-14px}.done{padding-block:72px}.done h1,.done>.el-icon{color:var(--teal)}.done .btn{margin:8px auto}
@media(max-width:550px){.types button{font-size:12px;padding:12px 6px}}
</style>
