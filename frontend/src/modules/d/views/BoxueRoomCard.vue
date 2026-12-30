<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import type { RoomItem } from '@/modules/c/api'
import { rooms } from '@/studio/context'
import Glyph from '@/studio/Glyph.vue'
import { fetchSeatDetail } from '../api'
import { cardSlotLabel, roomCardInfo } from '../boxue'
import { floorText, formatDateTime, locationText } from '../rules'

const props = defineProps<{ room: RoomItem; date: string; slot: string; disabled: boolean }>()
defineEmits<{ open: [] }>()
const card = ref<HTMLElement>()
const capacity = ref<number | undefined>(rooms[props.room.roomId]?.capacity)
const info = computed(() => roomCardInfo(props.room, capacity.value))
let observer: IntersectionObserver | undefined
const request = new AbortController()

// IF-C-01 没有容量字段。未注入启动器台账时，只读取可见教室的学生快照，
// 仅取布局中的座位总数，不留存页面键、座位键，也不建立实时订阅。
async function readCapacity() {
  observer?.disconnect()
  try {
    const { data } = await fetchSeatDetail(props.room.roomId, {
      date: props.date, slot: props.slot, signal: request.signal,
    })
    if (!request.signal.aborted && Array.isArray(data?.seats)) capacity.value = data.seats.length
  } catch {
    // 无权限、布局缺失或服务不可用时，保留 C 的原始查询结果，容量标为未知。
  }
}

onMounted(() => {
  if (info.value.total !== null || !card.value) return
  observer = new IntersectionObserver(entries => {
    if (entries.some(entry => entry.isIntersecting)) void readCapacity()
  })
  observer.observe(card.value)
})
onBeforeUnmount(() => {
  observer?.disconnect()
  request.abort()
})
</script>

<template>
  <article ref="card" class="room-card">
    <div class="split">
      <h3>
        <b>{{ locationText(room.roomNo) }}</b>
        <small>{{ floorText(room.floor) }} · {{ cardSlotLabel(room.noticeSlot) }}</small>
      </h3>
      <span class="chip" :class="{ gray: info.free === null, warm: room.stale === 'EXPIRED' }">
        <i class="dot"/>{{ info.status }}
      </span>
    </div>
    <div class="numbers">
      <span class="vacancy" :class="{ unknown: info.free === null }">
        <b>{{ info.free ?? '—' }}</b>{{ info.free === null ? '空座数未知' : '可推荐空座' }}
      </span>
      <span class="capacity">{{ info.total === null ? '总座位数未知' : '共 ' + info.total + ' 座' }}</span>
    </div>
    <div v-if="info.ratio !== null" class="gauge" role="meter" aria-label="可推荐空座比例"
      aria-valuemin="0" :aria-valuemax="info.total ?? undefined" :aria-valuenow="info.free ?? undefined"
      :aria-valuetext="info.free + ' / ' + info.total + ' 座'">
      <i :style="{ width: info.ratio * 100 + '%' }"/>
    </div>
    <div v-else class="gauge missing" aria-hidden="true"/>
    <div class="split foot">
      <span class="updated">
        <Glyph name="Clock" :size="14"/>
        <time v-if="info.updated && room.latestCaptureTime" :datetime="room.latestCaptureTime" :title="formatDateTime(room.latestCaptureTime)">
          {{ info.updated }} 更新
        </time>
        <template v-else>暂无更新时间</template>
      </span>
      <button type="button" :disabled="disabled || info.free === null"
        :aria-label="'查看 ' + locationText(room.roomNo) + ' 座位'" @click="$emit('open')">
        查看座位<Glyph name="Right" :size="16"/>
      </button>
    </div>
  </article>
</template>

<style scoped>
.room-card {position: relative; padding: 13px 16px 3px; border: 1px solid var(--line); border-radius: 13px; background: white}
.room-card:has(button:enabled:hover) {border-color: #a9cdbf; box-shadow: 0 2px 8px #0c31280d}
.room-card:has(button:focus-visible) {outline: 2px solid var(--teal); outline-offset: -2px}
.room-card h3, .numbers, .vacancy, .updated, .foot button {display: flex; align-items: center; gap: 8px}
.room-card h3 {flex-wrap: wrap; gap: 2px 10px}
h3 b {font-size: 19px; font-weight: 650}
h3 small, .numbers, .updated {font-size: 13px; font-weight: 400; color: var(--muted)}
.chip {color: #08634f; background: #edf8f1}
.chip.gray {color: #52645f; background: #eef1f3}
.chip.warm {color: #834911; background: #fff1dd}
.numbers {margin: 8px 0; justify-content: space-between; flex-wrap: wrap; align-items: baseline}
.vacancy {align-items: baseline}
.vacancy b {font: 650 28px/1.2 "Segoe UI", sans-serif; color: var(--teal)}
.unknown b {color: var(--muted)}
.gauge {height: 6px; border-radius: 6px; background: #edf2ef; overflow: hidden}
.gauge i {display: block; height: 100%; border-radius: inherit; background: #2ba989}
.gauge.missing {background: repeating-linear-gradient(115deg, #e6ece9 0 4px, #f7faf9 4px 7px)}
.foot {gap: 0 6px; margin-top: 3px}
.updated {gap: 5px}
.foot button {background: none; color: var(--teal); padding: 0; font-size: 14px; font-weight: 600; gap: 4px}
.foot button:disabled {background: none; color: var(--muted)}
.foot button::after {content: ''; position: absolute; inset: 0; border-radius: 13px}
@media (max-width: 680px) {
  .room-card {padding: 11px 14px 1px; box-shadow: 0 2px 5px #173e3505}
  .room-card .split {gap: 5px}
  .numbers {margin: 4px 0 6px}
  .foot {margin-top: 1px}
  .foot button {gap: 6px}
  .vacancy b {font-size: 26px}
}
@media (max-width: 360px) {
  .room-card {padding-inline: 11px}
  .room-card h3 {column-gap: 7px}
  .foot button {font-size: 13px}
}
</style>
