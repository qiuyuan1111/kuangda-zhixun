<script setup lang="ts">
import { buildingName } from '@/studio/context'
import { buildings } from '../boxue'

defineProps<{ selected: string; compact: boolean }>()
defineEmits<{ enter: [id: string] }>()

// 屋顶、道路、绿地共用一张俯视底图。楼栋按钮用百分比定位，避免 SVG 等比缩小时热区变小。
const groves = [
  [106, 52], [164, 47], [292, 23], [330, 50], [406, 48], [99, 202], [93, 264],
  [144, 279], [204, 289], [243, 286], [300, 235], [316, 271], [442, 218],
  [529, 172], [570, 198], [660, 212], [712, 190], [667, 286], [720, 258],
  [96, 352], [101, 401], [148, 458], [186, 463], [299, 345], [338, 369],
  [432, 346], [566, 320], [574, 364], [677, 355], [708, 401], [688, 455],
  [742, 490], [683, 530], [658, 587], [74, 599], [176, 605], [331, 599],
  [376, 594], [519, 610], [101, 680], [371, 689], [621, 659], [717, 623],
]
</script>

<template>
  <div class="campus" :class="{ compact }" role="group" aria-label="南湖校区博学楼选择">
    <svg viewBox="0 0 760 686" preserveAspectRatio="none" aria-hidden="true" class="base">
      <defs>
        <g id="bx-trees">
          <circle r="13" fill="#b9dda9"/>
          <circle cx="14" cy="-6" r="10" fill="#a9d69f"/>
          <circle cx="-9" cy="-8" r="9" fill="#c6e4ad"/>
          <circle cx="5" cy="5" r="9" fill="#b0d7a4"/>
        </g>
        <path id="bx-lanes" d="M-5 310H279L384 317H464V250H770
          M-5 444H260V578Q260 591 275 591H625Q646 591 646 569V425Q646 395 620 395H280Q260 395 260 415V444
          M112 444V132Q112 102 139 102H464L472 -10 M112 444H260
          M284 102V395M370 210V395 M464 102V250 M464 317V563 M428 395V643
          M464 395H664Q693 393 701 350L721 278Q733 233 777 217
          M497 591V640 M-8 119Q70 60 167 57T312 -10"/>
      </defs>

      <!-- 镜湖与沿博学楼西侧的水系 -->
      <rect width="760" height="686" fill="#dbedca"/>
      <path fill="#cce9ba" d="M0 0H305L217 60 72 77 0 156ZM491 213Q590 258 764 159V688H593V590H645V394L477 395Z
        M0 335L95 319 108 443 188 465 220 686H0Z"/>
      <path fill="#a3dff1" stroke="#eef8e6" stroke-width="5" d="M-12 534Q6 497 21 475T28 381L30 186Q37 107 83 92
        Q124 73 181 76L253 59Q290 55 345 72L461 76Q568 75 577 -14H770V158
        Q723 137 685 160T621 166Q574 126 536 129L447 104Q392 99 340 97L287 84
        Q255 82 207 98L100 112Q68 119 63 181L57 384Q58 443 78 457
        Q128 466 138 507Q148 539 182 563L258 609Q290 625 281 692H252Q261 635 226 624
        L159 590Q122 573 97 583Q50 604 9 572Z"/>
      <path d="M576 71q8 -5 16 0t16 0m-62 7q8 -5 16 0t16 0M686 106q8 -5 16 0t16 0M35 540q8 -5 16 0t16 0"
        fill="none" stroke="#d7f4fd" stroke-width="3" stroke-linecap="round"/>
      <path fill="#edf2ec" d="M380 0H563Q546 59 469 61L417 54Z M255 414L269 383H626Q656 383 656 418V570Q655 602 619 602H232L175 560Z"/>
      <g opacity=".82">
        <use v-for="([x,y], i) in groves" :key="i" href="#bx-trees" :transform="'translate(' + x + ' ' + y + ') rotate(' + i * 57 + ')'"/>
      </g>

      <!-- 步道、主路和过水桥 -->
      <g fill="none" stroke="#fcfcf6" stroke-width="5" stroke-linejoin="round">
        <path d="M-4 223L77 184 112 158 284 158M112 208H280M184 201V311M0 260L112 288
          M190 101V71M0 16L84 77M155 0L212 41M309 85L386 0M367 72L426 23 469 47
          M307 212V313M370 198L446 203 462 215M284 214H370M405 304V389M314 317V395
          M64 366L111 352M173 315V395M124 385H266M154 444L217 512
          M113 444L104 487 171 515 210 551M186 456L219 464Q245 477 231 509L258 515
          M291 455H464M281 519H471M497 466H645M496 532H648
          M464 144Q528 120 546 171T632 217L705 186 751 194M465 194L541 168
          M517 248L482 305 501 353 461 386M481 305L547 291 625 312 698 278
          M625 312L600 358 646 386 731 338L770 337M645 501L720 479 770 426
          M686 566Q691 498 762 513M306 637L390 586M33 641L63 584
          M641 641L666 689M476 697L495 644M0 585L37 609 107 596 159 629"/>
        <ellipse cx="92" cy="513" rx="22" ry="26" fill="#cbe7ba"/>
        <circle cx="501" cy="351" r="22"/>
        <circle cx="567" cy="166" r="25"/>
      </g>
      <g fill="none" stroke-linecap="round" stroke-linejoin="round">
        <use href="#bx-lanes" stroke="#c1d4c2" stroke-width="13"/>
        <use href="#bx-lanes" stroke="white" stroke-width="10"/>
        <path d="M-10 646H440Q635 646 695 610L770 569" stroke="#d0ded3" stroke-width="32"/>
        <path d="M-10 646H440Q635 646 695 610L770 569" stroke="#fdfcf8" stroke-width="28"/>
        <path d="M-10 646H440Q635 646 695 610L770 569" stroke="#dcddce" stroke-width="2" stroke-dasharray="14 11"/>
      </g>

      <!-- 正投影建筑轮廓。北侧连廊、院落、南侧两翼与大讲堂。 -->
      <g fill="#f3f4f3" stroke="#b1bdbb" stroke-width="2.5" stroke-linejoin="round" fill-rule="evenodd">
        <path d="M129 119H431V148H408V183H437V209H311V183H333V148H154V184H248V245H271V270H126V184H136V148H129Z
          M154 205V245H226V205Z M354 148H390V183H354Z"/>
        <path d="M415 224H430V261H415Z M386 271H445V303H386Z"/>
        <path d="M136 333H248V427H136Z M157 355H227V403H157Z"/>
        <path d="M279 417H405V548H489V412H624V438H513V474H612V502H513V548H628V575H242V548H380V504H277V478H380V443H279Z"/>
        <circle cx="215" cy="553" r="33"/>
        <circle cx="215" cy="553" r="24" fill="#e1e6e5"/>
        <path d="M525 604H588V621H525Z M9 -5L68 38 55 55 -5 9ZM674 679L729 650 744 675 709 699Z"/>
      </g>

      <g class="places" text-anchor="middle">
        <text x="654" y="71" fill="#256883" stroke="#c2edfa">镜 湖</text>
        <text x="531" y="360">月季园</text>
        <text x="208" y="560">镜湖大讲堂</text>
        <text x="411" y="655" fill="#576762" stroke="white">行健东路</text>
      </g>
    </svg>
    <div class="north" aria-hidden="true">北<svg viewBox="0 0 20 24"><path d="M10 1L19 23 10 18 1 23Z" fill="currentColor"/><path d="M10 1V18L19 23Z" fill="#88a69a"/></svg></div>
    <small class="map-caption">校园示意图</small>
    <button v-for="b in buildings" :key="b.id" type="button" class="poi"
      :aria-label="'进入' + buildingName(b.id) + '（' + b.label + '）'"
      :aria-pressed="selected === b.id" :style="{ left: b.left + '%', top: b.top + '%' }"
      @click="$emit('enter', b.id)">
      <span>
        <svg viewBox="0 0 20 20" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linejoin="round" aria-hidden="true">
          <path d="M2 8L10 3L18 8ZM4 10V15M8 10V15M12 10V15M16 10V15M1 17H19"/>
        </svg>
        {{ b.label }}
      </span>
    </button>
  </div>
</template>

<style scoped>
.campus {position: relative; isolation: isolate; overflow: hidden; border-radius: 12px; container-type: inline-size}
.base {width: 100%; display: block}
.map-caption {display: none}
.places {font-weight: 600; font-size: 23px; fill: #436c49; stroke: #f3fbef; stroke-width: 6px; paint-order: stroke; stroke-linejoin: round}
.north {position: absolute; top: 3%; left: 3%; display: grid; justify-items: center; padding: 3px 7px 6px; border-radius: 18px; background: #fffffff0; color: var(--ink); font-size: 12px; font-weight: 600; box-shadow: 0 1px 5px #1e503219}
.north svg {width: 15px}
.poi {position: absolute; transform: translate(-50%, -50%); width: 21%; height: 15%; padding: 0; display: grid; place-items: center; background: none; border-radius: 12px}
.poi span {display: flex; align-items: center; gap: 5px; font-size: clamp(14px, 3.2cqw, 18px); font-weight: 700; white-space: nowrap; line-height: 1.4; padding: 6px 12px; border-radius: 24px; color: #075646; background: white; border: 2px solid white; box-shadow: 0 2px 6px #173a3030, 0 0 0 1px #326f5d38}
.poi svg {width: 1.05em}
.poi:hover span {border-color: var(--teal)}
.poi[aria-pressed="true"] span {color: white; background: var(--teal); box-shadow: 0 0 0 4px #006d592c, 0 2px 7px #113e324d}
@container (max-width: 405px) {
  .poi span {padding: 4px 9px}
  .poi svg {display: none}
  .places {font-size: 27px}
  .north {font-size: 10px; padding: 2px 5px 4px}
  .north svg {width: 12px}
}
@media (max-width: 680px) {
  .campus {border-radius: 14px; border: 1px solid #ccdfd4}
  .base {aspect-ratio: 4 / 3}
  .places text {transform-box: fill-box; transform-origin: center; transform: scaleY(1.2)}
  .poi {height: 17%}
  .poi span {font-size: 16px; padding: 5px 10px}
  .map-caption {display: block; position: absolute; bottom: 0; right: 0; font-size: 11px;
    color: #426054; padding: 2px 7px; border-radius: 8px 0 0; background: #ffffffdf}
  .compact {display: grid; grid-template-columns: repeat(5, minmax(0, 1fr)); gap: 5px; border: 0; border-radius: 0}
  .compact .base, .compact .north, .compact .map-caption, .compact .poi svg {display: none}
  .compact .poi {position: static; transform: none; width: 100%; height: auto; background: white;
    border: 1px solid var(--line); border-radius: 9px; outline-offset: -3px}
  .compact .poi[aria-pressed="true"] {border-color: var(--accent); background: var(--accent)}
  .compact .poi span {padding: 0; border: 0; box-shadow: none; background: none; font-size: 15px}
}
@media (max-width: 360px) {
  .poi span {font-size: 15px; padding-inline: 8px}
}
</style>
