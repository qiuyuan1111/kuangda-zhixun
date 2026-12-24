<script setup lang="ts">
import { computed, ref } from 'vue'
import Glyph from './Glyph.vue'
export type SeatMark = { key:string; x:number; y:number; label:string; state:'free'|'used'|'bag'|'lost'|'lock' }
const props = defineProps<{ points:SeatMark[]; selected?:string|null; interactive?:boolean; flat?:boolean }>()
const emit = defineEmits<{ choose:[id:string] }>()
const states = [
  ['free','空闲'],['used','有人就座'],['bag','物品占座'],['lost','暂未确认'],['lock','暂停推荐'],
] as const
const zoom=ref(1)
const focus=ref('')
const summary=computed(() => states.map(([key,name])=>({key,name,count:props.points.filter(p=>p.state===key).length})).filter(s=>s.key!=='lock'||s.count))
const bounds=computed(() => {
  const xs=props.points.map(p=>p.x),ys=props.points.map(p=>p.y)
  const l=Math.min(...xs), r=Math.max(...xs), t=Math.min(...ys), b=Math.max(...ys)
  return props.points.map(p=>({...p,x:35+(p.x-l)/(r-l||1)*558+(r===l?279:0),y:22+(p.y-t)/(b-t||1)*340+(b===t?170:0)}))
})
function choose(key:string){ if(props.interactive)emit('choose',key) }
</script>
<template>
  <div class="board">
    <div class="stats">
      <button v-for="s in summary" :key="s.key" :class="['stat',s.key,{on:focus===s.key}]" @click="focus=focus===s.key?'':s.key" :aria-pressed="focus===s.key" :title="'突出显示'+s.name">
        <i/>{{s.name}} <b>{{s.count}}</b>
      </button>
    </div>
    <div class="plot">
      <div class="lectern">{{flat?'按接口顺序排列':'讲　　台'}}</div>
      <div class="zoom"><button aria-label="缩小" @click="zoom-=.5" :disabled="zoom<=1"><Glyph name="ZoomOut"/></button><button aria-label="放大" @click="zoom+=.5" :disabled="zoom>=2"><Glyph name="ZoomIn"/></button></div>
      <div class="scroll">
        <svg viewBox="0 0 628 386" :class="{fit:zoom===1}" :style="{width:zoom*100+'%'}" :role="interactive?'group':'img'" aria-label="座位分布">
          <g v-for="p in bounds" :key="p.key" :transform="'translate('+p.x+' '+p.y+')'" :class="[p.state,{fade:focus&&focus!==p.state,pick:interactive}]"
            :tabindex="interactive?0:undefined" :role="interactive?'button':undefined" :aria-label="p.label" :aria-pressed="interactive?selected===p.key:undefined"
            @click="choose(p.key)" @keydown.enter.prevent="choose(p.key)" @keydown.space.prevent="choose(p.key)">
            <title>{{p.label}}</title>
            <rect x="-16.5" y="-16.5" width="33" height="33" rx="9" class="outline" :class="{show:selected===p.key}"/>
            <rect x="-13" y="-13" width="26" height="25" rx="5" fill="var(--fill)" stroke="currentColor" stroke-width="1.4"/>
            <path d="M-10 9H10" stroke="currentColor" stroke-linecap="round" stroke-width="2.5"/>
            <path v-if="p.state==='free'" d="M-4-1l3 3 6-6" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round"/>
            <g v-if="p.state==='used'" fill="currentColor"><circle cy="-4.5" r="3.2"/><path d="M-6 5q0-6 6-6t6 6z"/></g>
            <path v-if="p.state==='bag'" d="M-6-3H6L7 5H-7ZM-3-3v-2a3 3 0 0 1 6 0v2" fill="none" stroke="currentColor" stroke-width="2"/>
            <text v-if="p.state==='lost'" text-anchor="middle" y="4" font-size="14" font-weight="bold" fill="currentColor">?</text>
            <path v-if="p.state==='lock'" d="M-5-6 5 4m0-10L-5 4" stroke="currentColor" stroke-linecap="round" stroke-width="2"/>
          </g>
        </svg>
      </div>
    </div>
  </div>
</template>
<style scoped>
.board{min-width:0;--seat-line:#eaf0ee}
.free{--tone:#138566;--fill:#caf1de}.used{--tone:#486fa9;--fill:#dce9fa}.bag{--tone:#bc7718;--fill:#ffedc7}.lost{--tone:#8897a1;--fill:#edf0f3}.lock{--tone:#bc5447;--fill:#fce3dd}
.stats{display:flex;align-items:center;justify-content:space-between;gap:6px 12px;flex-wrap:wrap;margin-bottom:17px}
.stat{display:flex;align-items:center;background:none;font-size:13px;gap:7px;color:#5a6d68;border-radius:8px;padding:4px}
.stat i{height:11px;width:11px;background:var(--fill);border:1px solid var(--tone);border-radius:3px}.stat b{font-weight:600;color:var(--ink);font-size:17px}.stat.on{background:var(--fill)}
.plot{position:relative;padding:16px 10px 13px;background:#f7faf9;border:1px solid var(--seat-line);border-radius:13px}
.lectern{max-width:40%;width:162px;border-radius:4px 4px 12px 12px;background:#e5ece9;font-size:12px;color:#5a706a;margin:0 auto 16px;padding:4px;text-align:center}
.zoom{position:absolute;top:14px;right:15px;display:flex;gap:2px}.zoom button{display:grid;place-items:center;padding:7px;background:white;border:1px solid var(--line);color:#385e55;border-radius:7px}
.scroll{overflow:auto;max-height:clamp(330px,53vh,570px);max-width:850px;margin:auto}
.scroll svg.fit{max-width:clamp(478px,calc(150vh - 745px),688px)}
svg{display:block;margin:auto;max-height:none}g{color:var(--tone)}.pick{cursor:pointer;outline:none}
.outline{fill:none;stroke:transparent;stroke-width:2.5}.pick:hover>.outline,.pick:focus-visible>.outline{stroke:#6caa9d}
.pick>.outline.show{stroke:#083e34;fill:#fff}.fade{opacity:.22}.fade:hover,.fade:focus-visible{opacity:1}
@media(max-width:650px){.plot{padding:10px 2px}.zoom{top:7px;right:7px}.lectern{margin-bottom:10px}.stats{gap:2px;margin-bottom:9px}.stat{font-size:12px;gap:4px}.stat b{font-size:14px}.stat i{width:9px;height:9px}.scroll{max-height:420px}}
</style>
