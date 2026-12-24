<script setup lang="ts">
import { computed } from 'vue'
import SourceBadge from '@/components/SourceBadge.vue'
import type { RoomItem } from '../api'
import { freeSeatText, isRecommendable, notRecommendableReason, staleLabel } from '../rules'

const props = defineProps<{
  room: RoomItem
}>()

const emit = defineEmits<{ open: [] }>()

const recommendable = computed(() => isRecommendable(props.room))
const reason = computed(() => notRecommendableReason(props.room))
const freeText = computed(() => freeSeatText(props.room))

function onOpen() {
  if (!recommendable.value) return
  emit('open')
}
</script>

<template>
  <article class="room-card" :class="{ 'room-card-disabled': !recommendable }">
    <header class="room-head">
      <div>
        <h2 class="room-title">{{ room.building }} · {{ room.roomNo }}</h2>
        <p class="room-meta">
          教室编号 {{ room.roomId }} · {{ room.floor }} 层 · 公告时段 {{ room.noticeSlot }}
        </p>
      </div>
      <div class="room-tags">
        <el-tag size="small" :type="room.eligibility === 'AVAILABLE' ? 'success' : 'danger'">
          {{ room.eligibility === 'AVAILABLE' ? '可用 AVAILABLE' : '不可用 UNAVAILABLE' }}
        </el-tag>
        <el-tag
          size="small"
          :type="room.stale === 'FRESH' ? 'success' : room.stale === 'EXPIRED' ? 'warning' : 'info'"
          effect="plain"
        >
          {{ staleLabel(room.stale) }}
        </el-tag>
      </div>
    </header>

    <div class="room-body">
      <div class="free-seat" :class="{ 'free-seat-unknown': room.recommendableFree === null || room.stale !== 'FRESH' }">
        <span class="free-value">{{ room.recommendableFree === null ? '—' : room.recommendableFree }}</span>
        <span class="free-label">{{ room.recommendableFree === null ? freeText : `个可推荐空座` }}</span>
        <span v-if="room.recommendableFree !== null && room.stale !== 'FRESH'" class="free-warning">
          {{ room.stale === 'EXPIRED' ? '已过期，不推荐' : '状态未知，不推荐' }}
        </span>
      </div>

      <div class="room-source">
        <SourceBadge :stale="room.stale" :capture-time="room.latestCaptureTime" />
        <span class="room-sort">排序依据：{{ room.sortRule }}</span>
      </div>
    </div>

    <footer class="room-foot">
      <span v-if="!recommendable" class="room-reason">{{ reason }}</span>
      <span v-else class="room-hint">空座数与采集时间仅用于筛选展示，进入座位分布页后可查看四态座位图。</span>
      <el-button type="primary" size="small" :disabled="!recommendable" @click="onOpen">
        查看座位分布
      </el-button>
    </footer>
  </article>
</template>

<style scoped>
.room-card {
  border: 1px solid var(--c-border);
  border-radius: var(--radius);
  padding: 14px 16px;
  background: var(--c-surface);
  display: flex;
  flex-direction: column;
  gap: 12px;
}
.room-card-disabled {
  background: #fafbfc;
  border-style: dashed;
}
.room-head {
  display: flex;
  justify-content: space-between;
  gap: 12px;
  align-items: flex-start;
  flex-wrap: wrap;
}
.room-title {
  margin: 0 0 4px;
  font-size: 18px;
}
.room-meta {
  margin: 0;
  color: var(--c-muted);
  font-size: 13px;
}
.room-tags {
  display: flex;
  gap: 6px;
  flex-wrap: wrap;
  align-items: center;
}
.room-body {
  display: flex;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
  align-items: flex-end;
}
.free-seat {
  display: flex;
  align-items: baseline;
  gap: 6px;
  color: var(--c-free);
  flex-wrap: wrap;
}
.free-seat-unknown {
  color: var(--c-muted);
}
.free-value {
  font-size: 30px;
  font-weight: 700;
  line-height: 1;
}
.free-label {
  font-size: 14px;
  font-weight: 600;
}
.free-warning {
  font-size: 12px;
  color: var(--c-occupied);
}
.room-source {
  display: flex;
  flex-direction: column;
  gap: 4px;
  align-items: flex-end;
  text-align: right;
}
.room-sort {
  color: var(--c-muted);
  font-size: 12px;
}
.room-foot {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
  border-top: 1px dashed var(--c-border);
  padding-top: 10px;
}
.room-hint,
.room-reason {
  font-size: 12px;
  color: var(--c-muted);
}
.room-reason {
  color: var(--c-occupied);
}
@media (max-width: 600px) {
  .room-source {
    align-items: flex-start;
    text-align: left;
  }
}
</style>