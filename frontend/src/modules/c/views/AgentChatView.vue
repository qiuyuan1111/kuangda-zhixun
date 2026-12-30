<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, ref, watch } from 'vue'
import {
  streamAgentChat,
  transcribeAudio,
  type AgentCandidatesData,
  type AgentChatEvent,
  type AgentFallbackKeep,
  type NearbyData,
} from '../api'
import { buildingName, clock } from '@/studio/context'
import { ApiError } from '@/api/client'
import StudentAvatar from '@/modules/c/components/StudentAvatar.vue'
import BrandMark from '@/modules/c/components/BrandMark.vue'
import StudentAccountDialog from '@/modules/c/components/StudentAccountDialog.vue'
import { useStudentStore } from '../stores/student'
import {
  clearChatHistory,
  loadChatHistory,
  saveChatHistory,
  type ChatHistorySnapshot,
} from '../chatHistory'
import {
  fetchRemoteChatHistory,
} from '../studentChatApi'
import { createRemoteHistoryQueue } from '../remoteHistoryQueue'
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
  describeUnavailableScope,
  fallbackKeepSummary,
  fallbackSearchPath,
  freeSeatText,
  isRecommendable,
  periodLabel,
  nearbySeatNowText,
  nearbySeatRangeText,
  notRecommendableReason,
  seatProbabilityText,
} from '../rules'

interface ChatMessage {
  id: number
  role: 'user' | 'assistant'
  text: string
  clarify?: string
  candidates?: AgentCandidatesData
  tide?: NearbyData
  fallback?: string
  keep?: AgentFallbackKeep
  rejected?: string
  error?: string
}

const input = ref('')
const messages = ref<ChatMessage[]>([])
const studentStore = useStudentStore()
const currentStudent = computed(() => studentStore.currentStudent)
const streaming = ref(false)
const authDialogOpen = ref(false)
const recording = ref(false)
const transcribing = ref(false)
const voiceError = ref('')
const voiceHint = ref('')
const conversationEl = ref<HTMLElement | null>(null)
let anonymousSessionId = ''
let activeOwner = ''
let activeToken = ''
let nextMessageId = 1
let historyLoadSeq = 0
let chatController: AbortController | null = null
let recorder: MediaRecorder | null = null
let mediaStream: MediaStream | null = null
let audioChunks: Blob[] = []
let recordTimer: number | undefined
let unmounted = false

function ownerKeyFor(studentId: string | undefined | null): string {
  return studentId ? `student:${studentId}` : 'guest'
}

function currentOwnerKey(): string {
  return ownerKeyFor(studentStore.currentStudent?.id)
}

function filterMessages(raw: unknown[]): ChatMessage[] {
  return raw.filter((item): item is ChatMessage => {
    if (typeof item !== 'object' || item === null) return false
    const row = item as Partial<ChatMessage>
    if (row.role !== 'user' && row.role !== 'assistant') return false
    if (typeof row.id !== 'number') return false
    if (row.role === 'assistant') {
      return Boolean(
        row.text || row.clarify || row.candidates || row.tide || row.fallback ||
        row.rejected || row.error,
      )
    }
    return typeof row.text === 'string' && row.text.length > 0
  })
}

function applySnapshot(owner: string, snapshot: ChatHistorySnapshot<ChatMessage> | null) {
  activeOwner = owner
  activeToken = owner.startsWith('student:') && owner === currentOwnerKey() ? studentStore.token : ''
  const valid = filterMessages(snapshot?.messages ?? [])
  messages.value = valid
  anonymousSessionId = snapshot?.anonymousSessionId ?? ''
  nextMessageId = valid.reduce((max, item) => Math.max(max, item.id), 0) + 1
}

function applyChatHistory(owner: string) {
  applySnapshot(owner, loadChatHistory<ChatMessage>(owner))
}

const remoteHistoryQueue = createRemoteHistoryQueue<ChatMessage>({
  currentToken: () => studentStore.token,
  onUnauthorized: () => studentStore.expireSession(),
})

function persistChat(owner: string = activeOwner, immediate = false) {
  if (!owner) return
  saveChatHistory(owner, messages.value, anonymousSessionId)
  if (owner === activeOwner && owner.startsWith('student:') && activeToken) {
    remoteHistoryQueue.save(owner, activeToken, messages.value, anonymousSessionId, immediate)
  }
}

async function syncRemoteHistory(owner: string, token: string) {
  const seq = ++historyLoadSeq
  try {
    const remote = await fetchRemoteChatHistory<ChatMessage>(token)
    if (seq !== historyLoadSeq || activeOwner !== owner || activeToken !== token) return
    const valid = filterMessages(remote.messages)
    if (valid.length) {
      applySnapshot(owner, {
        messages: valid,
        anonymousSessionId: remote.anonymousSessionId,
      })
      saveChatHistory(owner, messages.value, anonymousSessionId)
      return
    }
    if (messages.value.length) {
      // 服务端暂无记录（例如刚注册或此前保存失败），把当前对话补存到服务端
      persistChat(owner, true)
    }
  } catch (error) {
    if (error instanceof ApiError && error.status === 401 && token === studentStore.token) {
      studentStore.expireSession()
    }
    // 网络异常时继续使用本地缓存，不打断当前对话
  }
}

function resetGuestState() {
  activeOwner = 'guest'
  activeToken = ''
  messages.value = []
  anonymousSessionId = ''
  nextMessageId = 1
}

if (studentStore.currentStudent) applyChatHistory(currentOwnerKey())
else resetGuestState()

watch(
  () => studentStore.currentStudent?.id ?? '',
  (newId) => {
    const nextOwner = ownerKeyFor(newId)
    if (nextOwner === activeOwner) return
    const previousOwner = activeOwner
    if (previousOwner !== 'guest') persistChat(previousOwner)
    historyLoadSeq++
    if (!newId) {
      // 未登录不允许使用对话：清空内存中的学生会话，不读取游客历史
      resetGuestState()
      return
    }
    const token = studentStore.token
    const cached = loadChatHistory<ChatMessage>(nextOwner)
    applySnapshot(nextOwner, cached)
    void syncRemoteHistory(nextOwner, token)
  },
)

watch(
  messages,
  () => {
    if (activeOwner) persistChat(activeOwner)
  },
  { deep: true },
)

function clearConversation() {
  chatController?.abort()
  streaming.value = false
  const owner = activeOwner
  const token = activeToken
  historyLoadSeq++
  messages.value = []
  anonymousSessionId = ''
  nextMessageId = 1
  clearChatHistory(owner)
  remoteHistoryQueue.clear(owner, token)
}

function handleAgentEvent(event: AgentChatEvent, assistant: ChatMessage) {
  switch (event.event) {
    case 'session':
      anonymousSessionId = event.data.anonymousSessionId
      persistChat(activeOwner)
      break
    case 'delta':
      assistant.text += event.data.text
      break
    case 'clarify':
      assistant.clarify = event.data.question
      break
    case 'candidates':
      assistant.candidates = event.data
      break
    case 'tide':
      assistant.tide = event.data
      break
    case 'fallback':
      assistant.fallback = event.data.message
      assistant.keep = event.data.keep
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
  if (!currentStudent.value || !studentStore.token) {
    authDialogOpen.value = true
    return
  }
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
    }, controller.signal, studentStore.token)
  } catch (error) {
    if (error instanceof ApiError && error.status === 401 && studentStore.token) {
      studentStore.expireSession()
    }
    if (!controller.signal.aborted && !unmounted) assistant.error = describeChatError(error)
  } finally {
    if (chatController === controller) {
      streaming.value = false
      chatController = null
    }
    persistChat(activeOwner, true)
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

function hasTravelRoute(tide: NearbyData): boolean {
  return tide.targetBuildings.some((item) => item.walkMinutes > 0 || item.rideMinutes > 0)
}

watch(
  messages,
  async () => {
    await nextTick()
    if (conversationEl.value) {
      conversationEl.value.scrollTop = conversationEl.value.scrollHeight
    }
  },
  { deep: true },
)

onBeforeUnmount(() => {
  unmounted = true
  persistChat(activeOwner, true)
  chatController?.abort()
  if (recordTimer !== undefined) window.clearTimeout(recordTimer)
  if (recorder && recorder.state !== 'inactive') recorder.stop()
  stopMediaTracks()
})
</script>

<template>
  <section class="chat-page">
    <svg class="ink-landscape" viewBox="0 0 760 660" preserveAspectRatio="xMaxYMax slice" aria-hidden="true">
      <defs>
        <linearGradient id="chat-wash-far" x1="0" y1="0" x2="1" y2="1">
          <stop offset="0" stop-color="#b9d2c5" stop-opacity="0.7" />
          <stop offset="1" stop-color="#7ea99f" stop-opacity="0.3" />
        </linearGradient>
        <linearGradient id="chat-wash-mid" x1="0" y1="0" x2="0.8" y2="1">
          <stop offset="0" stop-color="#98beb2" stop-opacity="0.72" />
          <stop offset="1" stop-color="#4e8b83" stop-opacity="0.42" />
        </linearGradient>
        <linearGradient id="chat-wash-near" x1="0" y1="0" x2="1" y2="1">
          <stop offset="0" stop-color="#6fa298" stop-opacity="0.62" />
          <stop offset="1" stop-color="#2f6f69" stop-opacity="0.4" />
        </linearGradient>
        <filter id="chat-wash-blur" x="-20%" y="-20%" width="140%" height="140%">
          <feGaussianBlur stdDeviation="12" />
        </filter>
        <filter id="chat-wash-soft" x="-20%" y="-20%" width="140%" height="140%">
          <feGaussianBlur stdDeviation="4" />
        </filter>
        <filter id="chat-paper-grain">
          <feTurbulence type="fractalNoise" baseFrequency="0.82" numOctaves="3" stitchTiles="stitch" />
          <feColorMatrix type="saturate" values="0" />
        </filter>
      </defs>
      <g filter="url(#chat-wash-blur)">
        <path d="M180 570 C 260 480 305 390 390 350 C 450 322 486 405 552 350 C 610 302 650 225 760 240 L 760 680 L 120 680 Z" fill="url(#chat-wash-far)" />
        <path d="M305 650 C 370 535 418 455 492 432 C 552 414 580 464 628 430 C 676 397 708 330 760 340 L 760 690 L 220 690 Z" fill="url(#chat-wash-mid)" />
        <path d="M418 690 C 502 610 555 566 624 560 C 682 555 712 592 770 545 L 770 710 L 360 710 Z" fill="url(#chat-wash-near)" />
      </g>
      <g filter="url(#chat-wash-soft)" opacity="0.5">
        <path d="M470 360 C 510 330 542 354 560 320 C 585 275 628 288 644 248 C 665 275 688 273 710 300 C 675 302 657 332 628 346 C 590 365 564 336 534 364 C 510 386 488 378 470 360 Z" fill="#5d958c" />
        <path d="M600 490 C 632 465 650 484 675 460 C 704 434 732 447 760 420 L 760 545 C 716 550 690 526 664 541 C 638 556 614 521 600 490 Z" fill="#4b8780" opacity="0.65" />
      </g>
      <ellipse cx="690" cy="395" rx="125" ry="72" fill="#f9f6eb" opacity="0.3" filter="url(#chat-wash-blur)" />
      <rect width="760" height="660" filter="url(#chat-paper-grain)" opacity="0.08" style="mix-blend-mode:multiply" />
    </svg>

    <header class="chat-header">
      <div class="header-copy">
        <h1>智能寻座对话</h1>
      </div>
      <div class="header-actions">
        <button type="button" class="clear-chat" @click="clearConversation">清空对话</button>
        <RouterLink class="search-link" to="/search">普通寻座首页</RouterLink>
      </div>
    </header>

    <div v-if="!currentStudent" class="chat-login-gate">
      <BrandMark :size="64" />
      <h2>登录后使用智能寻座对话</h2>
      <p>请先注册或登录学生账号；登录后可以使用对话，并与回答的智能寻座助手交流。</p>
      <button type="button" class="login-gate-button" @click="authDialogOpen = true">注册 / 登录</button>
    </div>

    <template v-else>
    <div ref="conversationEl" class="conversation" aria-live="polite">
      <article class="message assistant welcome-message">
        <div class="avatar assistant-avatar" aria-hidden="true">
          <BrandMark class="assistant-mark" :size="36" />
        </div>
        <div class="message-bubble">
          <p class="message-text">
            您好，我是校园智能寻座助手。您可以直接问我教室空座、就近推荐和到达时空闲座位，比如“明天10:30去博二有空座吗”，或者“明天第3-4节博二还有空闲座位吗”。也可以使用下方语音按键说话。
          </p>
        </div>
      </article>

      <article
        v-for="message in messages"
        :key="message.id"
        class="message"
        :class="message.role"
      >
        <template v-if="message.role === 'user'">
          <div class="message-bubble">
            <span class="sr-only">我：</span>
            <p class="message-text">{{ message.text }}</p>
          </div>
          <StudentAvatar
            v-if="currentStudent"
            class="user-avatar student-user-avatar"
            :avatar="currentStudent.avatar"
            :name="currentStudent.name"
            :size="32"
          />
        </template>

        <template v-else>
          <div class="avatar assistant-avatar" aria-hidden="true">
            <BrandMark class="assistant-mark" :size="36" />
          </div>
          <div class="message-bubble">
            <span class="sr-only">寻座助手：</span>
            <p v-if="message.text" class="message-text">{{ message.text }}</p>
            <p
              v-else-if="!message.clarify && !message.candidates && !message.fallback && !message.rejected && !message.error && !message.tide"
              class="message-text thinking"
            >
              正在思考…
            </p>
            <p v-if="message.clarify" class="clarify">{{ message.clarify }}</p>
            <p v-if="message.fallback" class="fallback">
              {{ message.fallback }}
              <RouterLink :to="fallbackSearchPath(message.keep)">前往普通筛选</RouterLink>
              <span v-if="fallbackKeepSummary(message.keep)" class="keep-summary">
                已保留条件：{{ fallbackKeepSummary(message.keep) }}
              </span>
            </p>
            <p v-if="message.rejected" class="rejected">{{ message.rejected }}</p>
            <p v-if="message.error" class="error-text" role="alert">{{ message.error }}</p>

            <section v-if="message.candidates" class="candidates-result">
              <h2>当前可推荐教室</h2>
              <p class="candidate-sort">排序依据：{{ message.candidates.sortRule }}</p>
              <p v-if="!message.candidates.items.length" class="no-route">
                当前没有可推荐教室，请调整条件或使用普通筛选。
              </p>
              <div v-else class="room-list">
                <article v-for="item in message.candidates.items" :key="item.roomId" class="room-result">
                  <h3>{{ buildingName(item.building) }} · {{ item.roomNo }}</h3>
                  <dl>
                    <div><dt>楼层</dt><dd>{{ item.floor }} 楼</dd></div>
                    <div><dt>可推荐空座</dt><dd>{{ freeSeatText(item) }}</dd></div>
                    <div><dt>数据时间</dt><dd>{{ item.latestCaptureTime ? clock(item.latestCaptureTime) : '暂无' }}</dd></div>
                    <div><dt>适用时段</dt><dd>{{ item.noticeSlot ? periodLabel(item.noticeSlot) : '当前时段' }}</dd></div>
                    <div>
                      <dt>推荐状态</dt>
                      <dd>{{ isRecommendable(item) ? '可推荐' : notRecommendableReason(item) }}</dd>
                    </div>
                  </dl>
                </article>
              </div>
              <p v-if="message.candidates.unavailableScopes?.length" class="degrade">
                部分范围数据不可用：{{ message.candidates.unavailableScopes.map(describeUnavailableScope).join('；') }}
              </p>
            </section>

            <section v-if="message.tide" class="tide-result">
              <h2>可推荐教学楼与教室</h2>
              <p v-if="message.tide.targetBuildings.length === 2" class="tide-notice">
                最近的教学楼已满，已顺延到第 2 栋教学楼。
              </p>
              <div v-if="hasTravelRoute(message.tide)" class="building-table-wrap">
                <table>
                  <thead><tr><th>教学楼</th><th>步行</th><th>骑行</th><th>路径来源</th></tr></thead>
                  <tbody>
                    <tr v-for="building in message.tide.targetBuildings" :key="building.buildingId">
                      <td>{{ building.buildingName }}</td>
                      <td>{{ building.walkMinutes }} 分钟</td>
                      <td>{{ building.rideMinutes }} 分钟</td>
                      <td>{{ building.pathSource === 'FALLBACK' ? '估算' : '路径矩阵' }}</td>
                    </tr>
                  </tbody>
                </table>
              </div>
              <p v-else class="no-route">未提供出发地，仅展示各教室当前和到达时的可推荐空闲座位。</p>
              <div class="room-list">
                <article v-for="item in message.tide.items" :key="item.roomId" class="room-result">
                  <h3>{{ buildingNameFor(message.tide, item.building) }} · {{ item.roomNo }}</h3>
                  <dl>
                    <div><dt>当前可推荐空座</dt><dd>{{ nearbySeatNowText(item) }}</dd></div>
                    <div><dt>到达时空座区间</dt><dd>{{ nearbySeatRangeText(item) }}</dd></div>
                    <div><dt>到座概率</dt><dd>{{ seatProbabilityText(item.seatProbability) }}</dd></div>
                    <div><dt>预测范围</dt><dd>{{ item.horizon }}</dd></div>
                    <div><dt>估计依据</dt><dd>{{ item.basis }}</dd></div>
                    <div><dt>已有选择</dt><dd>已有 {{ item.selectedCount }} 人选择此方案</dd></div>
                  </dl>
                </article>
              </div>
              <p v-if="message.tide.degradeReason.length" class="degrade">
                结果提示：{{ message.tide.degradeReason.join('、') }}
              </p>
              <p v-if="message.tide.unavailableScopes?.length" class="degrade">
                部分范围数据不可用：{{ message.tide.unavailableScopes.map(describeUnavailableScope).join('；') }}
              </p>
            </section>
          </div>
        </template>
      </article>
    </div>

    <form class="composer" @submit.prevent="send">
      <svg class="composer-cloud" viewBox="0 0 640 140" fill="none" aria-hidden="true">
        <path d="M-20 98C50 58 104 98 164 70C204 51 226 92 274 80C316 69 332 32 378 44C418 55 438 88 492 72C548 56 594 84 670 54" stroke="#cfab63" stroke-width="2" stroke-linecap="round" opacity=".5" />
        <path d="M-16 118C64 78 118 126 180 98C228 77 244 112 298 98C342 87 356 52 402 64C446 76 470 108 526 92C580 77 622 98 680 74" stroke="#d9ba77" stroke-width="1.5" stroke-linecap="round" opacity=".42" />
        <path d="M160 52C146 34 174 14 194 28C216 44 198 78 172 72C156 68 158 48 176 46C188 45 190 58 180 62" stroke="#cfa95d" stroke-width="1.8" stroke-linecap="round" opacity=".38" />
        <path d="M430 48C420 35 438 22 452 31C468 42 454 66 436 62C424 58 426 44 438 43" stroke="#d7b46d" stroke-width="1.6" stroke-linecap="round" opacity=".35" />
      </svg>

      <textarea
        v-model="input"
        rows="2"
        maxlength="500"
        aria-label="寻座问题"
        placeholder="输入寻座问题，例如：明天10:30去博二有空座吗…"
        :disabled="streaming || transcribing"
        @keydown.enter.exact.prevent="send"
      />
      <div class="composer-actions">
        <button
          type="button"
          class="record-button"
          :class="{ active: recording }"
          :aria-label="recording ? '停止录音' : '语音输入'"
          :disabled="streaming || transcribing"
          @click="onRecordingButton"
        >
          <svg class="mic-icon" viewBox="0 0 24 24" fill="none" aria-hidden="true">
            <rect x="9" y="3" width="6" height="11" rx="3" stroke="currentColor" stroke-width="1.7" />
            <path d="M5.5 11.5a6.5 6.5 0 0 0 13 0M12 18v3M8.8 21h6.4" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" />
          </svg>
          <span>{{ recording ? '停止录音' : transcribing ? '转写中…' : '语音输入' }}</span>
        </button>
        <button
          type="submit"
          class="send-button"
          :disabled="streaming || recording || transcribing || !input.trim()"
        >
          {{ streaming ? '回复中…' : '发送' }}
        </button>
      </div>
      <p v-if="voiceHint" class="voice-hint">{{ voiceHint }}</p>
      <p v-if="voiceError" class="error-text" role="alert">{{ voiceError }}</p>
    </form>
    </template>
    <StudentAccountDialog v-model="authDialogOpen" mode="register" />
  </section>
</template>

<style scoped>
.chat-page {
  position: relative;
  isolation: isolate;
  display: grid;
  grid-template-rows: auto minmax(0, 1fr) auto;
  width: min(920px, calc(100% - 28px));
  height: min(820px, calc(100vh - 180px));
  min-height: 520px;
  margin: 14px auto;
  padding: 20px 24px 18px;
  overflow: hidden;
  border: 1px solid rgba(255, 255, 255, .75);
  border-radius: 30px;
  background:
    radial-gradient(circle at 78% 32%, rgba(224, 238, 229, .28), transparent 34%),
    radial-gradient(circle at 12% 72%, rgba(247, 233, 203, .45), transparent 40%),
    linear-gradient(145deg, #fbf7ec 0%, #f7f1e3 50%, #eef3e9 100%);
  box-shadow: 0 20px 52px rgba(105, 88, 59, .16), inset 0 1px 0 rgba(255, 255, 255, .85);
  color: #3f3a30;
  font-family: "Songti SC", "STSong", "SimSun", "Noto Serif CJK SC", serif;
}

.chat-page::before {
  content: '';
  position: absolute;
  inset: 0;
  z-index: -2;
  pointer-events: none;
  opacity: .45;
  background-image:
    repeating-linear-gradient(0deg, rgba(133, 111, 75, .035) 0 1px, transparent 1px 4px),
    repeating-linear-gradient(90deg, rgba(255, 255, 255, .18) 0 1px, transparent 1px 5px);
}

.ink-landscape {
  position: absolute;
  right: -32px;
  bottom: 2px;
  z-index: -1;
  width: 86%;
  height: 76%;
  pointer-events: none;
  opacity: .78;
}

.chat-header {
  position: relative;
  z-index: 1;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  padding: 0 4px 12px;
  border-bottom: 1px solid rgba(167, 143, 94, .16);
}

.header-copy { min-width: 0; }
.chat-header h1 {
  margin: 0;
  color: #6b5427;
  font-size: 22px;
  font-weight: 600;
  letter-spacing: .12em;
}
.header-actions { display: flex; align-items: center; gap: 10px; flex: none; }
.clear-chat {
  padding: 7px 12px;
  border: 1px solid rgba(196, 168, 109, .28);
  border-radius: 999px;
  background: rgba(255, 252, 243, .55);
  color: #8b7b60;
  font: inherit;
  font-size: 13px;
  cursor: pointer;
  white-space: nowrap;
}
.clear-chat:hover { background: #fffdf6; color: #6b5427; }
.search-link {
  flex: none;
  padding: 7px 15px;
  border: 1px solid rgba(196, 168, 109, .35);
  border-radius: 999px;
  background: rgba(255, 252, 243, .7);
  color: #7f6b45;
  font-size: 14px;
  text-decoration: none;
  white-space: nowrap;
  transition: background .15s ease, border-color .15s ease;
}
.search-link:hover { background: #fffdf6; border-color: rgba(175, 143, 76, .5); }

.conversation {
  position: relative;
  z-index: 1;
  display: flex;
  flex-direction: column;
  gap: 16px;
  min-height: 0;
  padding: 16px 6px 18px 2px;
  overflow-y: auto;
  scrollbar-width: thin;
  scrollbar-color: rgba(170, 134, 63, .32) transparent;
}
.conversation::-webkit-scrollbar { width: 6px; }
.conversation::-webkit-scrollbar-thumb { border-radius: 999px; background: rgba(170, 134, 63, .32); }

.message { display: flex; align-items: flex-start; gap: 10px; }
.message.user { justify-content: flex-end; }
.message.assistant { padding-right: 6%; }
.avatar {
  flex: 0 0 40px;
  display: grid;
  place-items: center;
  width: 40px;
  height: 40px;
  border-radius: 50%;
}
.assistant-avatar {
  flex-basis: 36px;
  width: 36px;
  height: 36px;
  margin-top: 2px;
  overflow: hidden;
  border-radius: 10px;
  background: transparent;
  box-shadow: 0 4px 12px rgba(0, 107, 89, .22);
}
.assistant-mark { width: 36px; height: 36px; border-radius: 10px; }
.chat-login-gate {
  display: grid;
  place-items: center;
  align-content: center;
  gap: 14px;
  min-height: 320px;
  padding: 36px 24px;
  text-align: center;
  border: 1px solid rgba(255, 255, 255, .92);
  border-radius: 22px;
  background: rgba(255, 253, 247, .88);
  box-shadow: 0 8px 24px rgba(112, 96, 63, .08);
  backdrop-filter: blur(4px);
}
.chat-login-gate h2 { margin: 4px 0 0; color: var(--teal); font-size: 22px; letter-spacing: .04em; }
.chat-login-gate p { max-width: 460px; margin: 0; color: #5a6867; font-size: 14px; line-height: 1.8; }
.login-gate-button {
  margin-top: 6px;
  padding: 10px 28px;
  border: 0;
  border-radius: 999px;
  background: linear-gradient(135deg, #b78c37 0%, #a17520 100%);
  color: #fffaf0;
  font-size: 15px;
  font-weight: 600;
  cursor: pointer;
  box-shadow: 0 6px 16px rgba(160, 118, 34, .23);
}
.login-gate-button:hover { filter: brightness(1.05); }
.user-avatar {
  flex-basis: 32px;
  width: 32px;
  height: 32px;
  margin-top: 4px;
  overflow: hidden;
  border-radius: 10px;
  box-shadow: 0 3px 10px rgba(0, 107, 89, .18);
}
.user-avatar svg { display: block; width: 100%; height: 100%; }
.student-user-avatar { border-radius: 50%; box-shadow: 0 3px 10px rgba(0, 107, 89, .18), 0 0 0 2px rgba(255, 252, 243, .8); }
.message-bubble {
  max-width: min(80%, 690px);
  padding: 15px 21px;
  border: 1px solid rgba(255, 255, 255, .92);
  border-radius: 20px;
  border-top-left-radius: 7px;
  background: rgba(255, 253, 247, .88);
  box-shadow: 0 5px 18px rgba(112, 96, 63, .07);
  backdrop-filter: blur(3px);
}
.message.user .message-bubble {
  max-width: 68%;
  padding: 12px 22px;
  border: 1px solid rgba(255, 255, 255, .18);
  border-top-right-radius: 7px;
  background: linear-gradient(135deg, #b78c37 0%, #a17520 100%);
  color: #fffaf0;
  box-shadow: 0 6px 16px rgba(160, 118, 34, .23);
}
.message-text {
  margin: 0;
  color: inherit;
  font-size: 15.5px;
  line-height: 1.85;
  letter-spacing: .015em;
  white-space: pre-wrap;
}
.message.user .message-text { line-height: 1.55; }
.message-text.thinking { color: #9b8b71; }
.clarify {
  margin: 10px 0 0;
  padding: 10px 12px;
  border-left: 3px solid #c8a356;
  border-radius: 10px;
  background: rgba(255, 247, 223, .85);
}
.fallback { margin: 10px 0 0; }
.fallback a { margin-left: 8px; color: #8e6c2d; text-decoration: underline; text-underline-offset: 3px; }
.keep-summary { display: block; margin-top: 5px; color: #8b7b60; font-size: 13px; }
.rejected, .error-text { color: #b42318; }
.rejected { margin: 8px 0 0; }
.error-text { margin: 8px 0 0; font-size: 13.5px; }

.candidates-result, .tide-result { margin-top: 14px; }
.candidates-result h2, .tide-result h2 { margin: 0 0 8px; color: #5d4a24; font-size: 17px; }
.candidate-sort { margin: -2px 0 8px; color: #8b7b60; font-size: 13px; }
.tide-notice { margin: 0 0 8px; color: #9a5b00; font-size: 13px; }
.building-table-wrap { overflow-x: auto; }
.no-route { margin: 8px 0 0; color: #6d654f; font-size: 14px; }
table { width: 100%; border-collapse: collapse; font-size: 14px; }
th, td { padding: 8px 9px; border-bottom: 1px solid rgba(190, 168, 125, .28); text-align: left; }
th { color: #8b7b60; font-weight: 500; }
.room-list { display: grid; grid-template-columns: repeat(auto-fit, minmax(240px, 1fr)); gap: 12px; margin-top: 13px; }
.room-result { padding: 13px 14px; border: 1px solid rgba(193, 170, 126, .3); border-radius: 14px; background: rgba(255, 253, 246, .66); }
.room-result h3 { margin: 0 0 9px; color: #5e4a24; font-size: 15.5px; }
dl { margin: 0; }
dl div { display: flex; justify-content: space-between; gap: 12px; padding: 3px 0; font-size: 13.5px; }
dt { color: #8b7b60; }
dd { margin: 0; text-align: right; }
.degrade { color: #9a5b00; font-size: 13px; }

.composer {
  position: relative;
  z-index: 2;
  margin-top: 4px;
  padding: 14px 18px 12px;
  overflow: hidden;
  border: 1px solid rgba(255, 255, 255, .95);
  border-radius: 23px;
  background: linear-gradient(180deg, rgba(255, 252, 244, .82), rgba(255, 250, 240, .95));
  box-shadow: 0 8px 24px rgba(117, 99, 63, .09);
}
.composer-cloud {
  position: absolute;
  left: -14px;
  bottom: -28px;
  width: 86%;
  height: 116px;
  pointer-events: none;
  opacity: .9;
}
textarea {
  position: relative;
  z-index: 1;
  width: 100%;
  min-height: 55px;
  max-height: 110px;
  box-sizing: border-box;
  padding: 0;
  border: 0;
  outline: 0;
  resize: none;
  background: transparent;
  color: #473f30;
  font: inherit;
  font-size: 15.5px;
  line-height: 1.7;
}
textarea::placeholder { color: #a09075; }
.composer-actions {
  position: relative;
  z-index: 1;
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: 10px;
  margin-top: 5px;
}
button {
  cursor: pointer;
  border: 0;
  font: inherit;
  transition: transform .15s ease, box-shadow .15s ease, background .15s ease, opacity .15s ease;
}
button:disabled { cursor: not-allowed; opacity: .48; }
.record-button {
  display: inline-flex;
  align-items: center;
  gap: 7px;
  padding: 9px 17px;
  border: 1px solid rgba(185, 154, 88, .28);
  border-radius: 999px;
  background: rgba(255, 255, 255, .92);
  color: #8b6a2d;
  font-size: 14px;
  box-shadow: 0 3px 10px rgba(116, 95, 51, .08);
}
.record-button:hover:not(:disabled) { background: #fffdf8; box-shadow: 0 4px 14px rgba(116, 95, 51, .14); }
.record-button.active { border-color: rgba(190, 95, 67, .32); background: #f7e2d8; color: #a33b25; }
.mic-icon { width: 17px; height: 17px; flex: none; }
.send-button {
  padding: 10px 27px;
  border-radius: 999px;
  background: linear-gradient(135deg, #b88d39 0%, #9f7521 100%);
  color: #fffaf0;
  font-size: 15px;
  letter-spacing: .08em;
  box-shadow: 0 5px 14px rgba(157, 113, 31, .25);
}
.send-button:hover:not(:disabled) { transform: translateY(-1px); box-shadow: 0 7px 16px rgba(157, 113, 31, .31); }
.voice-hint { position: relative; z-index: 1; margin: 8px 0 0; color: #7b6f59; font-size: 12.5px; }
.composer .error-text { position: relative; z-index: 1; }

.sr-only {
  position: absolute;
  width: 1px;
  height: 1px;
  padding: 0;
  margin: -1px;
  overflow: hidden;
  clip: rect(0, 0, 0, 0);
  white-space: nowrap;
  border: 0;
}

@media (max-width: 680px) {
  .chat-page {
    width: calc(100% - 16px);
    height: calc(100vh - 86px);
    min-height: 540px;
    margin: 8px auto;
    padding: 15px 13px 12px;
    border-radius: 22px;
  }
  .chat-header h1 { font-size: 19px; }
  .search-link { padding: 6px 11px; font-size: 13px; }
  .message.assistant { padding-right: 0; }
  .message-bubble { max-width: calc(100% - 48px); padding: 13px 16px; }
  .message.user .message-bubble { max-width: calc(100% - 44px); }
  .avatar { flex-basis: 36px; width: 36px; height: 36px; }
  .user-avatar { flex-basis: 30px; width: 30px; height: 30px; }
  .message-text { font-size: 15px; }
  .composer { padding: 12px 14px 10px; }
  .record-button { padding: 8px 13px; font-size: 13px; }
  .send-button { padding: 9px 20px; font-size: 14px; }
}
</style>