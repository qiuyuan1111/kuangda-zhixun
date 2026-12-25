<script setup lang="ts">
import { computed } from 'vue'
import SeatBoard, { type SeatMark } from '@/studio/SeatBoard.vue'
import { seatPresentation, type SeatPoint } from '../rules'
const props=defineProps<{seats:SeatPoint[];selectedKey?:string|null;interactive?:boolean; replay?:boolean}>()
const emit=defineEmits<{ select:[seat:SeatPoint] }>()
const marks=computed<SeatMark[]>(()=>props.seats.map(s=>{
  const state={FREE:'free',OCCUPIED:'used',RESERVED_BY_ITEM:'bag',UNCONFIRMED:'lost'} as const
  const p=props.replay?{...s,restricted:false}:s
  return {key:p.seatKey, x:p.x, y:p.y, label:seatPresentation(p).accessibleLabel,
    state:p.restricted?'lock':p.restricted===undefined&&p.displayState==='FREE'?'lost':state[p.displayState]||'lost'}
}))
function select(id:string){
  const seat=props.seats.find(s=>s.seatKey===id)
  if(seat && props.interactive)emit('select',seat)
}
</script>
<template><SeatBoard :points="marks" :selected="selectedKey" :interactive="interactive" @choose="select"/></template>
