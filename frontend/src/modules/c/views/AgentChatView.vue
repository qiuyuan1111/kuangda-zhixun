<script setup lang="ts">
import { onBeforeUnmount, ref } from 'vue'
import {
  streamAgentChat,
  transcribeAudio,
  type AgentChatEvent,
  type NearbyData,
} from '../api'
import {
  applyTranscription,
  downsampleTo16k,
  encodePcmWav,
  MAX_RECORDING_MS,
  mixToMono,
  validateRecordingDuration,
} from '../audio'
import {
  describeChatError,
  nearbySeatNowText,
  nearbySeatRangeText,
  seatProbabilityText,
} from '../rules'

interface ChatMessage {
  id: number
  role: 'user' | 'assistant'
  text: string
  clarify?: string
  tide?: NearbyData
  fallback?: string
  rejected?: string
  error?: string
}

const input = ref('')
const messages = ref<ChatMessage[]>([])
const streaming = ref(false)
const recording = ref(false)
const transcribing = ref(false)
const voiceError = ref('')
const voiceHint = ref('')
let anonymousSessionId = ''
let nextMessageId = 1
let chatController: AbortController | null = null
let recorder: MediaRecorder | null = null
let mediaStream: MediaStream | null = null
let audioChunks: Blob[] = []
let recordTimer: number | undefined
let unmounted = false

function handleAgentEvent(event: AgentChatEvent, assistant: ChatMessage) {
  switch (event.event) {
    case 'session':
      anonymousSessionId = event.data.anonymousSessionId
      break
    case 'delta':
      assistant.text += event.data.text
      break
    case 'clarify':
      assistant.clarify = event.data.question
      break
    case 'tide':
      assistant.tide = event.data
      break
    case 'fallback':
      assistant.fallback = event.data.message
      break
    case 'rejected':
      assistant.rejected = event.data.message
      break
    case 'done':
      break
  }
}

async function send() {
  const original = input.value.trim()
  if (!original || streaming.value || recording.value || transcribing.value) return
  messages.value.push({ id: nextMessageId++, role: 'user', text: original })
  const assistant: ChatMessage = { id: nextMessageId++, role: 'assistant', text: '' }
  messages.value.push(assistant)
  input.value = ''
  voiceError.value = ''
  voiceHint.value = ''
  streaming.value = true
  chatController?.abort()
  const controller = new AbortController()
  chatController = controller
  try {
    await streamAgentChat(original, anonymousSessionId, (event) => {
      if (!controller.signal.aborted) handleAgentEvent(event, assistant)
    }, controller.signal)
  } catch (error) {
    if (!controller.signal.aborted && !unmounted) assistant.error = describeChatError(error)
  } finally {
    if (chatController === controller) {
      streaming.value = false
      chatController = null
    }
  }
}

function stopMediaTracks() {
  mediaStream?.getTracks().forEach((track) => track.stop())
  mediaStream = null
}

function stopRecording() {
  if (recordTimer !== undefined) window.clearTimeout(recordTimer)
  recordTimer = undefined
  recording.value = false
  if (recorder && recorder.state !== 'inactive') recorder.stop()
  else stopMediaTracks()
}

async function convertRecording(blob: Blob): Promise<Blob> {
  const context = new AudioContext()
  try {
    const decoded = await context.decodeAudioData(await blob.arrayBuffer())
    const invalid = validateRecordingDuration(decoded.duration * 1000)
    if (invalid) throw new Error(invalid)
    const channels = Array.from({ length: decoded.numberOfChannels }, (_, index) =>
      decoded.getChannelData(index),
    )
    const mono = downsampleTo16k(mixToMono(channels), decoded.sampleRate)
    return encodePcmWav(mono)
  } finally {
    await context.close().catch(() => undefined)
  }
}

async function finishRecording() {
  const current = recorder
  stopMediaTracks()
  if (recordTimer !== undefined) window.clearTimeout(recordTimer)
  recordTimer = undefined
  recording.value = false
  if (unmounted || !current) {
    recorder = null
    audioChunks = []
    return
  }
  transcribing.value = true
  try {
    const source = new Blob(audioChunks, { type: current.mimeType || 'audio/webm' })
    const wav = await convertRecording(source)
    const result = await transcribeAudio(wav)
    if (!unmounted) {
      input.value = applyTranscription(input.value, result.text)
      voiceHint.value = result.text.trim() ? '转写完成，请确认后手动发送。' : '未识别到文字，请重试或直接输入。'
    }
  } catch (error) {
    if (!unmounted) voiceError.value = describeChatError(error)
  } finally {
    transcribing.value = false
    recorder = null
    audioChunks = []
  }
}

async function startRecording() {
  if (recording.value || transcribing.value || streaming.value) return
  voiceError.value = ''
  voiceHint.value = ''
  try {
    if (!navigator.mediaDevices?.getUserMedia || typeof MediaRecorder === 'undefined') {
      throw new Error('当前浏览器不支持录音，请使用文字输入')
    }
    const stream = await navigator.mediaDevices.getUserMedia({ audio: true })
    if (unmounted) {
      stream.getTracks().forEach((track) => track.stop())
      return
    }
    mediaStream = stream
    const instance = new MediaRecorder(stream)
    recorder = instance
    audioChunks = []
    instance.ondataavailable = (event) => {
      if (event.data.size > 0) audioChunks.push(event.data)
    }
    instance.onstop = () => void finishRecording()
    instance.start()
    recording.value = true
    recordTimer = window.setTimeout(() => {
      voiceHint.value = '已到达 10 秒上限，录音自动停止。'
      stopRecording()
    }, MAX_RECORDING_MS)
  } catch (error) {
    stopMediaTracks()
    recorder = null
    recording.value = false
    voiceError.value = describeChatError(error)
  }
}

function onRecordingButton() {
  if (recording.value) stopRecording()
  else void startRecording()
}

function buildingNameFor(tide: NearbyData, buildingId: string): string {
  return tide.targetBuildings.find((item) => item.buildingId === buildingId)?.buildingName ?? buildingId
}

onBeforeUnmount(() => {
  unmounted = true
  chatController?.abort()
  if (recordTimer !== undefined) window.clearTimeout(recordTimer)
  if (recorder && recorder.state !== 'inactive') recorder.stop()
  stopMediaTracks()
})
</script>

<template>
  <section class="chat-page">
    <header class="chat-header">
      <div>
        <p class="eyebrow">C 模块 · IF-C-02 / IF-C-03</p>
        <h1>智能寻座对话</h1>
        <p>直接输入宿舍和教学楼简称，例如“从梅一出发去博二”；语音转写后请确认再发送。</p>
      </div>
      <RouterLink class="search-link" to="/search">普通寻座首页</RouterLink>
    </header>

    <div class="conversation" aria-live="polite">
      <div v-if="!messages.length" class="empty-chat">
        <strong>试试这样问</strong>
        <p>“从梅一出发，去博二，附近有空教室吗？”</p>
        <p>支持博一～博五（博学楼1～5号楼）、梅一/梅二/梅苑（按梅苑学生公寓）等说法。</p>
      </div>
      <article v-for="message in messages" :key="message.id" class="message" :class="message.role">
        <div class="message-role">{{ message.role === 'user' ? '我' : '寻座助手' }}</div>
        <p v-if="message.text" class="message-text">{{ message.text }}</p>
        <p v-if="message.clarify" class="clarify">{{ message.clarify }}</p>
        <p v-if="message.fallback" class="fallback">
          {{ message.fallback }} <RouterLink to="/search">前往普通筛选</RouterLink>
        </p>
        <p v-if="message.rejected" class="rejected">{{ message.rejected }}</p>
        <p v-if="message.error" class="error-text" role="alert">{{ message.error }}</p>

        <section v-if="message.tide" class="tide-result">
          <h2>可推荐教学楼与教室</h2>
          <div class="building-table-wrap">
            <table>
              <thead><tr><th>教学楼</th><th>步行</th><th>骑行</th><th>路径来源</th></tr></thead>
              <tbody>
                <tr v-for="building in message.tide.targetBuildings" :key="building.buildingId">
                  <td>{{ building.buildingName }}</td>
                  <td>{{ building.walkMinutes }} 分钟</td>
                  <td>{{ building.rideMinutes }} 分钟</td>
                  <td>{{ building.pathSource === 'FALLBACK' ? '估算（FALLBACK）' : building.pathSource }}</td>
                </tr>
              </tbody>
            </table>
          </div>
          <div class="room-list">
            <article v-for="item in message.tide.items" :key="item.roomId" class="room-result">
              <h3>{{ buildingNameFor(message.tide, item.building) }} · {{ item.roomNo }}</h3>
              <dl>
                <div><dt>当前可推荐空座</dt><dd>{{ nearbySeatNowText(item) }}</dd></div>
                <div><dt>到达时空座区间</dt><dd>{{ nearbySeatRangeText(item) }}</dd></div>
                <div><dt>到座概率</dt><dd>{{ seatProbabilityText(item.seatProbability) }}</dd></div>
                <div><dt>预测范围</dt><dd>{{ item.horizon }}</dd></div>
                <div><dt>估计依据</dt><dd>{{ item.basis }}</dd></div>
              </dl>
              <p v-if="item.degradeReason" class="degrade">降级原因：{{ item.degradeReason }}</p>
            </article>
          </div>
          <p v-if="message.tide.degradeReason.length" class="degrade">
            结果提示：{{ message.tide.degradeReason.join('、') }}
          </p>
        </section>
      </article>
    </div>

    <form class="composer" @submit.prevent="send">
      <textarea
        v-model="input"
        rows="3"
        maxlength="500"
        aria-label="寻座问题"
        placeholder="输入寻座问题，Enter 发送，Shift+Enter 换行"
        :disabled="streaming || transcribing"
        @keydown.enter.exact.prevent="send"
      />
      <div class="composer-actions">
        <button type="button" class="record-button" :class="{ active: recording }"
          :disabled="streaming || transcribing" @click="onRecordingButton">
          {{ recording ? '停止录音' : transcribing ? '正在转写…' : '语音输入（最长10秒）' }}
        </button>
        <button type="submit" class="send-button"
          :disabled="streaming || recording || transcribing || !input.trim()">
          {{ streaming ? '正在回复…' : '发送' }}
        </button>
      </div>
      <p v-if="voiceHint" class="voice-hint">{{ voiceHint }}</p>
      <p v-if="voiceError" class="error-text" role="alert">{{ voiceError }}</p>
    </form>
  </section>
</template>

<style scoped>
.chat-page { max-width: 1080px; margin: 0 auto; padding: 24px 16px 40px; color: #17233c; }
.chat-header { display: flex; justify-content: space-between; gap: 20px; align-items: flex-start; }
.chat-header h1 { margin: 4px 0 8px; font-size: 30px; }
.chat-header p { margin: 0; color: #65728a; }
.eyebrow { font-size: 12px; letter-spacing: .08em; }
.search-link { color: #315bd6; text-decoration: none; white-space: nowrap; padding-top: 12px; }
.conversation { display: grid; gap: 14px; min-height: 260px; margin-top: 22px; }
.empty-chat { padding: 36px 20px; border: 1px dashed #c8d3e5; border-radius: 16px; text-align: center; color: #65728a; }
.message { padding: 16px 18px; border-radius: 16px; background: #f2f5fa; }
.message.user { margin-left: 12%; background: #e7efff; }
.message.assistant { margin-right: 6%; border: 1px solid #e2e8f2; background: white; }
.message-role { margin-bottom: 8px; color: #65728a; font-size: 12px; font-weight: 700; }
.message-text { margin: 0; white-space: pre-wrap; line-height: 1.75; }
.clarify { margin: 10px 0 0; padding: 10px 12px; border-radius: 8px; background: #fff7df; }
.fallback { margin: 0; }
.fallback a { color: #315bd6; margin-left: 8px; }
.rejected, .error-text { color: #b42318; }
.tide-result { margin-top: 16px; }
.tide-result h2 { font-size: 18px; }
.building-table-wrap { overflow-x: auto; }
table { width: 100%; border-collapse: collapse; font-size: 14px; }
th, td { padding: 9px 10px; border-bottom: 1px solid #e5eaf2; text-align: left; }
th { color: #65728a; }
.room-list { display: grid; grid-template-columns: repeat(auto-fit, minmax(260px, 1fr)); gap: 12px; margin-top: 14px; }
.room-result { padding: 14px; border: 1px solid #e1e7f0; border-radius: 12px; }
.room-result h3 { margin: 0 0 10px; font-size: 16px; }
dl { margin: 0; }
dl div { display: flex; justify-content: space-between; gap: 12px; padding: 4px 0; }
dt { color: #65728a; }
dd { margin: 0; text-align: right; }
.degrade { color: #9a5b00; font-size: 13px; }
.composer { margin-top: 20px; padding: 14px; border: 1px solid #dfe6f3; border-radius: 16px; background: white; }
textarea { width: 100%; box-sizing: border-box; resize: vertical; border: 0; outline: 0; font: inherit; line-height: 1.6; }
.composer-actions { display: flex; justify-content: space-between; gap: 12px; margin-top: 10px; }
button { padding: 9px 16px; border: 0; border-radius: 9px; cursor: pointer; }
button:disabled { cursor: not-allowed; opacity: .55; }
.record-button { background: #edf1f7; color: #34425c; }
.record-button.active { background: #ffe7e5; color: #b42318; }
.send-button { background: #315bd6; color: white; }
.voice-hint { color: #526078; font-size: 13px; }
@media (max-width: 680px) {
  .chat-header { display: block; }
  .search-link { display: inline-block; }
    .message.user { margin-left: 4%; }
  .message.assistant { margin-right: 0; }
}
</style>
