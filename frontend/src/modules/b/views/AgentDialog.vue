<script setup lang="ts">
import { computed, ref } from 'vue'
import { mediaClock } from '@/studio/context'
import { seatLabels, type SeatState } from '../api'
import { exportText, hitName, opinion, position, type Channel, type Plan, type Report, type Review, type Seat, type Snapshot } from '../agent'
const props=defineProps<{
  mode:'patrol'|'review'|'diagnose'
  report:Report
  plan:Plan
  snapshot?: Snapshot
  seat?: Seat
  review?: Review
}>()
const emit=defineEmits<{close:[];confirm:[decision?:SeatState];undo:[];room:[room:Channel];reason:[code:string];locate:[focus:NonNullable<Plan['focus']>];inspect:[focus:NonNullable<Plan['focus']>]}>()
const decision=ref<SeatState>()
const choices=Object.keys(seatLabels) as SeatState[]
const choice=computed(()=>decision.value??props.review?.proposal?.state)
const heading=computed(()=>({patrol:'巡检报告',diagnose:'异常诊断',review:'视觉复核'})[props.mode])
function save() {
  const blob = new Blob(['\ufeff',exportText(props.report,props.plan)],{type:'text/plain;charset=utf-8'})
  const a=document.createElement('a')
  a.href=URL.createObjectURL(blob)
  a.download='B-巡检报告-'+props.report.checkedAt.substring(0,10)+'.txt'
  a.click()
  setTimeout(()=>URL.revokeObjectURL(a.href),1000)
}
</script>

<template>
  <el-dialog :model-value="true" :title="heading" width="min(810px,94vw)" align-center
    :close-on-click-modal="false" @close="emit('close')">
    <div class="content">
      <template v-if="mode==='patrol'">
        <p>已检查 <b>{{report.total}}</b> 间教室、<b>{{report.checked}}</b> 个采样点。运行异常 {{report.errors}} 间，识别需复核 {{report.watch}} 间。</p>
        <p class="muted">恢复定位 {{report.restored??0}} 座 · 待补定位 {{report.mappedMissing}} 座 · 已确认 {{report.changes?.length??0}} 处</p>
        <div class="scroll">
          <table aria-label="逐路巡检">
            <thead><tr><th>教室</th><th>采样</th><th>推理 P95</th><th>发现的问题</th></tr></thead>
            <tbody><tr v-for="c in report.rooms" :key="c.ref">
              <td><button @click="emit('room',c)">{{c.room}}</button></td>
              <td>{{c.samples}}</td><td>{{c.p95==null?'—':c.p95+' ms'}}</td>
              <td :class="{err:c.level==='error'}">{{c.issues.join('，')||'未发现异常'}}</td>
            </tr></tbody>
          </table>
        </div>
      </template>
      <template v-else-if="mode==='diagnose' && snapshot">
        <p><b>{{snapshot.room}}</b>　{{mediaClock(snapshot.mediaMs)}}　·　未知 {{snapshot.counts.UNKNOWN}} 座</p>
        <p v-if="!snapshot.causes.length" class="muted">当前采样点没有未知座位。</p>
        <button class="reason" v-for="c in snapshot.causes" :key="c.code" @click="emit('reason',c.code)">
          <strong>{{c.label}}　{{c.count}} 座</strong>
          <span>{{c.action}}</span>
          <em>定位 ›</em>
        </button>
      </template>
      <template v-else-if="review && seat && snapshot">
        <p><b>{{snapshot.room}}</b>　{{position(seat)}}　·　目标 {{mediaClock(snapshot.mediaMs)}}</p>
        <div class="frames">
          <figure v-for="p in review.points" :key="p.number" :class="{target:p.target}">
            <img :src="'data:image/jpeg;base64,'+p.jpeg" :alt="mediaClock(p.mediaMs)+'座位局部图'"/>
            <figcaption>
              <strong>{{mediaClock(p.mediaMs)}} {{p.target?'· 目标帧':''}}</strong>
              <span>原判　{{seatLabels[p.before]}}</span>
              <b>{{hitName[p.hit]}} {{p.score == null?'':Math.round(100*p.score)+'%'}}</b>
            </figcaption>
          </figure>
        </div>
        <p class="muted">黄圈标出待核位置。百分比为局部检测得分。图片仅供本机查看。</p>
        <h3>{{opinion[review.opinion]}}</h3>
        <p v-if="review.confirmed" class="decision">已人工确认为{{seatLabels[review.confirmed]}}。如需重判，请先撤销。</p>
        <p v-else-if="review.proposal" class="decision">模型建议改为{{seatLabels[review.proposal.state]}}，你也可以根据画面另选。</p>
        <p v-else-if="review.manual" class="muted">请对照黄圈内的画面，在下方选择实际状态。看不清时选“未知”。</p>
        <p v-else class="muted">本次画面无法核实，暂不能更改。</p>
      </template>
      <section>
        <div class="byline"><b>{{plan.source==='rules'?'本地规则':plan.model}}</b> {{plan.source==='rules'?'规则选择':'AI 选择'}} · {{plan.label}}</div>
        <p v-if="mode==='patrol' && plan.options?.length" class="muted">可选检查　{{plan.options.join(' / ')}}</p>
        <p>{{plan.finding}}{{plan.advice}}</p>
        <p v-if="plan.execution" class="execution"><b>执行结果</b>　{{plan.execution}}</p>
        <div v-if="plan.hits?.length" class="hits">局部复检　{{plan.hits.map(h=>hitName[h]).join(' → ')}}</div>
        <button class="locate" v-if="plan.focus" @click="emit('locate',plan.focus)">
          定位到 {{plan.focus.room}} · {{mediaClock(plan.focus.mediaMs)}} · 第 {{plan.focus.row}} 排第 {{plan.focus.col}} 列 ›
        </button>
        <button v-if="plan.focus && plan.hits?.length" class="btn primary inspect" @click="emit('inspect',plan.focus)">打开人工复核</button>
        <p class="fallback" v-if="plan.fallback">模型不可用、响应不合规或已达调用上限，本次使用本地规则。</p>
      </section>
    </div>
    <template #footer>
      <div v-if="mode==='review' && review?.manual && seat" class="manual">
        <div class="manual-title"><b>人工判定</b><span>当前为{{seatLabels[seat.state]}} · 仅修改此回放时点</span></div>
        <div class="picks" role="group" aria-label="人工判定">
          <button v-for="s in choices" :key="s" :aria-pressed="choice===s" @click="decision=s">{{seatLabels[s]}}</button>
        </div>
        <div v-if="choice==='AVAILABLE'" class="caution">请确认目标位置清晰可见、无人且无物品。未检出目标不能证明空闲。</div>
      </div>
      <button v-if="mode==='patrol'" class="btn" @click="save">导出报告</button>
      <button class="btn" :class="{primary:!review?.manual}" @click="emit('close')">{{review?.manual?'取消':'完成'}}</button>
      <button v-if="mode==='review' && review?.confirmed" class="btn" @click="emit('undo')">撤销纠错</button>
      <button v-if="mode==='review' && review?.manual" class="btn primary" :disabled="!choice" @click="emit('confirm',decision)">{{!choice?'请先选择状态':choice===seat?.state?'确认原判':'确认改为'+seatLabels[choice]}}</button>
    </template>
  </el-dialog>
</template>

<style scoped>
.content{display:grid;gap:12px;max-height:calc(100dvh - 186px);overflow:auto;padding:1px 6px 1px 1px;color:var(--ink)}
.content>*{min-width:0}.content p{line-height:1.75}.btn+.btn{margin-left:10px}
.inspect{display:flex;margin-top:12px}
.content:has(.frames){max-height:calc(100dvh - 340px)}
.manual{display:grid;gap:9px;text-align:left;margin-bottom:14px;padding-top:10px;border-top:1px solid var(--line)}
.manual-title{display:flex;gap:10px;align-items:center;flex-wrap:wrap;color:var(--ink)}
.manual-title span{font-size:12px;color:var(--muted)}
.picks{display:grid;grid-template-columns:repeat(4,1fr);gap:6px}
.picks button{border:1px solid var(--line);border-radius:8px;background:white;padding:10px 2px;color:var(--ink);font-size:14px}
.picks button[aria-pressed=true]{border-color:var(--teal);box-shadow:inset 0 0 0 1px var(--teal);background:#e6f7f0;color:#00594e;font-weight:650}
.caution{font-size:12px;color:#98470f;line-height:1.5}
@media(max-width:480px){.picks button{font-size:12px}.manual-title{gap:4px}}
@media(max-height:540px){.content:has(.frames){max-height:230px}}
.execution,.hits{margin-top:6px;color:#07634f}
.decision{padding:10px 14px;background:#edf7f3;border-radius:10px}
.content:has(.scroll) section{order:-1}
.content .muted{font-size:13px;margin-bottom:4px}
section{border-radius:12px;background:#edf7f3;padding:16px 18px}
.byline{display:flex;align-items:center;gap:9px;flex-wrap:wrap;color:var(--teal);margin-bottom:6px;font-size:13px}
.locate{margin-top:8px;padding:4px 0;text-align:left;color:var(--teal);font-weight:650;background:none}
.locate:hover{text-decoration:underline}
.fallback,.err{color:#a33d13}.fallback{font-size:12px;margin-top:6px}
.scroll{overflow:auto;max-height:39vh;min-height:145px}table{width:100%;border-collapse:collapse;text-align:left;font-size:13px}
th,td{border-bottom:1px solid var(--line);padding:10px;white-space:nowrap}
th{background:#f3f6f5;position:sticky;top:0}td button{background:none;padding:0;color:var(--teal);font-weight:650}
.reason{border:1px solid var(--line);border-radius:10px;background:white;display:grid;grid-template-columns:1fr auto;gap:6px;text-align:left;padding:14px}
.reason:hover{border-color:var(--teal)}.reason span{grid-row:2;color:var(--muted);font-size:13px}.reason em{grid-column:2;grid-row:1/3;align-self:center;color:var(--teal);font-style:normal}
.frames{display:flex;gap:10px;justify-content:center}
figure{width:32%;margin:0;border:2px solid transparent;background:#f3f6f5;border-radius:12px;overflow:hidden}
figure.target{border-color:var(--teal);background:#edf8f4}
img{display:block;aspect-ratio:1;width:100%;object-fit:contain;background:#112828}
figcaption{padding:8px 12px 10px;display:grid;gap:3px;color:var(--muted);font-size:13px}
figcaption strong{color:var(--ink)}figcaption b{color:var(--teal)}
@media(max-width:550px){.frames{gap:4px}figcaption{font-size:11px;padding:6px 3px}th,td{padding:6px}section{padding:12px}}
</style>
