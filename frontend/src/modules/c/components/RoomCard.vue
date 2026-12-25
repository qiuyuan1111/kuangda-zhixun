<script setup lang="ts">
import { computed } from 'vue'
import { type RoomItem } from '../api'
import { isRecommendable, notRecommendableReason } from '../rules'
import Glyph from '@/studio/Glyph.vue'
import { buildingName, rooms, clock } from '@/studio/context'
const props = defineProps<{ room:RoomItem; disabled:boolean; compact:boolean }>()
const emit = defineEmits<{ open:[] }>()
const fresh=computed(() => isRecommendable(props.room))
const free=computed(() => fresh.value ? props.room.recommendableFree : null)
const total=computed(() => rooms[props.room.roomId]?.capacity)
</script>
<template>
  <article class="panel room-card" :class="{compact}">
    <div class="room-head split">
      <h3>{{buildingName(room.building)}} <b>{{room.roomNo}}</b></h3>
      <span class="chip" :class="{gray:!fresh}"><i class="dot"/>{{fresh?'可自习':room.stale==='EXPIRED'?'已过期':'待确认'}}</span>
    </div>
    <div class="muted small location"><Glyph name="Location" :size="14"/>{{room.floor}} 楼<span>·</span>{{room.roomId}}</div>
    <div class="numbers">
      <b>{{free ?? '—'}}</b><span>{{fresh?'可推荐空座':'空座数未知'}}</span><span class="capacity" v-if="total">共 {{total}} 座</span>
    </div>
    <div class="gauge" v-if="total"><i :style="{width:Math.min(100,100*(free||0)/total)+'%'}"/></div>
    <div class="split foot">
      <span class="muted small">{{fresh ? clock(room.latestCaptureTime)+' 更新' : notRecommendableReason(room)}}</span>
      <button :disabled="disabled || !fresh" @click="emit('open')">查看座位<Glyph name="Right" :size="16"/></button>
    </div>
  </article>
</template>
<style scoped>
.room-card{padding:21px 22px 16px;transition:.16s}.room-card:hover{border-color:#a9cdbf;box-shadow:0 6px 18px #1b524407}
h3{font-weight:650;font-size:17px}h3 b{margin-left:4px;font-size:19px;letter-spacing:.25px}
.location{display:flex;gap:6px;align-items:center;margin:4px 0 17px}.chip{background:#edf8f1;color:#107552}
.chip.gray{background:#eef1f3;color:#60706e}.numbers{display:flex;align-items:baseline;gap:9px;color:#627371;font-size:13px}
.numbers b{font:650 34px/1.2 "Segoe UI",sans-serif;color:var(--teal);letter-spacing:-1px}.capacity{margin-left:auto;font-size:12px}
.gauge{height:6px;border-radius:6px;background:#edf2ef;margin-top:9px;overflow:hidden}
.gauge i{display:block;background:#2ba989;height:100%;border-radius:inherit}
.foot{margin-top:17px}.foot button{display:flex;gap:7px;align-items:center;background:none;color:var(--teal);padding:3px 0 3px 8px;font-size:14px;font-weight:600}
.foot button:hover:not(:disabled){text-decoration:underline}
@media(min-width:760px){.compact{display:grid;align-items:center;grid-template-columns:1.4fr 1fr .9fr 1.3fr;gap:28px;padding:16px 22px}.compact .location{display:none}.compact .foot,.compact .gauge{margin:0}.compact .numbers b{font-size:24px}}
@media(max-width:560px){.room-card{padding:15px 17px}.location{margin:0 0 9px}.numbers b{font-size:28px}.foot{margin-top:10px}}
</style>
