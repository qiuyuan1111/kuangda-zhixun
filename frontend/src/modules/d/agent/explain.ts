import {
  PLAN_KIND_LABELS,
  RELAXED_KINDS,
  zoneLabel,
  type EndedReason,
  type PlanExplanation,
  type PlanKind,
  type PlanView,
  type PreferenceMemory,
  type SuspendReason,
  type ZoneId,
} from './types'
import type { PlanDecision, RankedPlanCandidate } from './solver'

function preferencePhrase(preferenceZone: ZoneId): string {
  return preferenceZone === 'ANY' ? '未设置区域偏好' : `你偏好的${zoneLabel(preferenceZone)}`
}

function memoryFeedbackNote(memory: PreferenceMemory, kind: PlanKind): string | undefined {
  if (kind === 'STRICT') return undefined
  const item = memory.feedback[kind]
  if (item.accepted === 0 && item.rejected === 0) return undefined
  const parts: string[] = []
  if (item.accepted > 0) parts.push(`采用 ${item.accepted} 次`)
  if (item.rejected > 0) parts.push(`未接受 ${item.rejected} 次`)
  return `偏好记忆：「${PLAN_KIND_LABELS[kind]}」你此前${parts.join('、')}，已作为候选排序的轻量参考。`
}

export function summarizeDecisionCounts(counts: {
  eligible: number
  pending: number
  strict: number
  gap: number
  split: number
}): string {
  return `明确可用 ${counts.eligible} 席 · 待确认 ${counts.pending} 席 · 三连 ${counts.strict} 组 · 隔位 ${counts.gap} 组 · 前后排 ${counts.split} 组`
}

export function explainInitial(): PlanExplanation {
  return {
    title: '等待有效座位数据',
    summary: '收到本页座位快照后，我会校验布局版本与几何映射，再结合你的偏好开始规划。',
    reasons: ['偏好只保存在当前页面与本机浏览器，不上传身份信息。'],
  }
}

export interface ExplainStrictInput {
  chosen: RankedPlanCandidate
  strictRanked: RankedPlanCandidate[]
  preferenceZone: ZoneId
  anchorCellIds: ReadonlyArray<string> | null
  keepPeers?: boolean
}

export function explainStrict(input: ExplainStrictInput): PlanExplanation {
  const { chosen, strictRanked, preferenceZone, anchorCellIds, keepPeers = false } = input
  const restored = Boolean(anchorCellIds && anchorCellIds.length === 3 && chosen.overlap === 3)
  let title = '推荐方案：同排三连座'
  let summary: string
  if (restored) {
    title = '原方案已恢复'
    summary = `原三连座方案重新绑定后仍可推荐，已恢复位于${chosen.zoneText}的 3 个位置。`
  } else if (anchorCellIds && chosen.overlap > 0) {
    title = '已换到新的三连座'
    summary = `原方案中 ${chosen.overlap} 个座位仍可用并已保留，其余换到同排相邻空位；新方案位于${chosen.zoneText}。`
  } else {
    summary = `已找到 ${strictRanked.length} 组三连座并选出最优一组：位于${chosen.zoneText}，3 席连续相邻。`
  }
  const reasons: string[] = []
  if (preferenceZone === 'ANY') {
    reasons.push('偏好：未设置区域偏好，按固定行列顺序稳定选择')
  } else if (chosen.zoneId === preferenceZone) {
    reasons.push(`偏好匹配：方案位于${preferencePhrase(preferenceZone)}`)
  } else {
    reasons.push(
      `偏好距离：方案位于${chosen.zoneText}，距${preferencePhrase(preferenceZone)}共 ${chosen.distance} 格`,
    )
  }
  if (anchorCellIds && anchorCellIds.length > 0 && chosen.overlap > 0 && !restored) {
    reasons.push(`延续性：保留原方案 ${chosen.overlap} 个位置，只更换 ${3 - chosen.overlap} 个位置`)
  }
  if (keepPeers) {
    reasons.push('保留同伴：已按“尽量保留同伴位置”的诉求，优先比较旧座位保留数')
  }
  reasons.push('相邻判定只沿同排连续真实座位，跨过道、空列或缺失座位都不相连')
  if (strictRanked.length > 1) {
    reasons.push('比较顺序：保留旧座位数 → 到偏好区总距离 → 固定行列顺序')
  }
  return {
    title,
    summary,
    reasons,
    compareNote:
      strictRanked.length > 1
        ? `共比较 ${strictRanked.length} 组三连座，所选方案按上述顺序位列第一；另有 ${strictRanked.length - 1} 组可行。`
        : '当前只有 1 组可行三连座。',
  }
}

export interface ExplainRelaxedInput {
  chosen: RankedPlanCandidate
  relaxedRanked: RankedPlanCandidate[]
  preferenceZone: ZoneId
  anchorCellIds: ReadonlyArray<string> | null
  memory: PreferenceMemory
  keepPeers?: boolean
}

export function explainRelaxed(input: ExplainRelaxedInput): PlanExplanation {
  const { chosen, relaxedRanked, preferenceZone, anchorCellIds, memory, keepPeers = false } = input
  const label = PLAN_KIND_LABELS[chosen.kind]
  const title =
    chosen.kind === 'GAP' ? '需要协商：可以同排隔一席吗？' : '需要协商：可以前后排 2+1 吗？'
  let summary: string
  if (chosen.kind === 'SPLIT') {
    if (chosen.overlap >= 2) {
      summary = `暂时没有同排三连座。可以保留刚才的 ${chosen.overlap} 个位置，第三位坐正后方吗？`
    } else if (chosen.overlap === 1) {
      summary = '暂时没有同排三连座。可以保留刚才的 1 个位置，另外两位坐到相邻的前后排吗？'
    } else {
      summary = '暂时没有同排三连座。可以改坐相邻前后排的 2+1 组合吗？'
    }
  } else if (chosen.overlap >= 2) {
    summary = `暂时没有同排三连座。可以保留刚才的 ${chosen.overlap} 个位置，另一位移到同排隔一个座位的位置吗？`
  } else {
    summary = '暂时没有同排三连座。可以接受同排隔一席的组合吗？'
  }
  summary += `待确认方案位于${chosen.zoneText}，只有你确认后才会标为采用。`

  const reasons: string[] = [
    `严格三连座为 0 组；只放宽“连续相邻”这一条，找到 ${relaxedRanked.length} 组可行替代`,
    '人数、权限、暂停推荐、限制待核和 90 秒时效均不放宽',
  ]
  if (anchorCellIds && chosen.overlap > 0) {
    reasons.push(`延续性：保留原方案 ${chosen.overlap} 个位置，只调整 ${3 - chosen.overlap} 个位置`)
  } else {
    reasons.push('当前替代方案与原方案没有重叠位置')
  }
  if (keepPeers) {
    reasons.push(
      chosen.overlap > 0
        ? `保留同伴：按你的诉求，优先保留原方案中 ${chosen.overlap} 位同伴的位置`
        : '保留同伴：你希望尽量不动同伴，但当前可行替代与原方案没有重叠位置',
    )
  }
  if (preferenceZone === 'ANY') {
    reasons.push('偏好：未设置区域偏好，按固定行列顺序稳定选择')
  } else if (chosen.zoneId === preferenceZone) {
    reasons.push(`偏好匹配：方案位于${preferencePhrase(preferenceZone)}`)
  } else {
    reasons.push(`偏好距离：距${preferencePhrase(preferenceZone)}共 ${chosen.distance} 格`)
  }
  reasons.push('比较顺序：保留旧座位数 → 到偏好区总距离 → 历史反馈偏置 → 固定行列顺序')

  const tiedGapButSplitFirst =
    chosen.kind === 'SPLIT' &&
    relaxedRanked.some(
      item =>
        item.kind === 'GAP' &&
        item.overlap === chosen.overlap &&
        item.distance === chosen.distance &&
        item.bias < chosen.bias,
    )
  let memoryNote = memoryFeedbackNote(memory, chosen.kind)
  if (tiedGapButSplitFirst) {
    memoryNote = `结合你的历史反馈，本次在同等保留旧位与偏好距离下，优先展示「${label}」（反馈偏置 ${chosen.bias}）。`
  }

  return {
    title,
    summary,
    reasons,
    compareNote:
      relaxedRanked.length > 1
        ? `共比较 ${relaxedRanked.length} 组可行替代，可展开查看其他方案；采用前会再次复核。`
        : '当前只有这一种可行替代坐法。',
    ...(memoryNote ? { memoryNote } : {}),
  }
}

export interface ExplainWaitInput {
  decision: PlanDecision
  preferenceZone: ZoneId
  rejectedKinds: ReadonlySet<PlanKind>
  memory: PreferenceMemory
  lastRejectedKind?: PlanKind | null
}

export function explainWait(input: ExplainWaitInput): PlanExplanation {
  const { decision, preferenceZone, rejectedKinds, memory } = input
  const counts = decision.counts
  const compareNote = summarizeDecisionCounts(counts)
  const rejectedLabels = RELAXED_KINDS.filter(kind => rejectedKinds.has(kind)).map(
    kind => PLAN_KIND_LABELS[kind],
  )
  const pendingReason =
    counts.pending > 0
      ? `另有 ${counts.pending} 个座位暂未确认或限制待核；数据恢复有效后会自动重新评估。`
      : ''
  const memoryNote = memoryFeedbackNote(
    memory,
    input.lastRejectedKind ?? decision.relaxedRanked[0]?.kind ?? 'GAP',
  )

  switch (decision.waitReason) {
    case 'ALL_REJECTED': {
      const summary =
        rejectedKinds.size >= 2
          ? '已按你的要求只等同排三连座，本次任务不再重复询问替代坐法。出现新的三连座或数据变化时，我会自动重新规划。'
          : '当前可行的替代坐法都已被你拒绝，本次任务不再重复询问同一坐法。出现新的可行方案时，我会重新评估。'
      const excluded =
        rejectedLabels.length > 0
          ? `本次任务已排除坐法：${rejectedLabels.join('、')}${counts.relaxedBlocked > rejectedKinds.size ? '，以及刚才被拒绝的具体组合' : ''}`
          : '本次任务已排除刚才被拒绝的具体组合'
      return {
        title: rejectedKinds.size >= 2 ? '已记住：只等同排三连座' : '已记住你的拒绝，继续等待',
        summary,
        reasons: [
          excluded,
          '拒绝只在当前任务内生效；你可以随时重新开启替代坐法，或结束并重新开始任务。',
          ...(counts.pending > 0 ? [pendingReason] : []),
        ],
        compareNote,
        ...(memoryNote ? { memoryNote } : {}),
      }
    }
    case 'RELAXATION_DISABLED': {
      const allowed = [
        memory.allowGap ? '同排隔一席' : null,
        memory.allowSplit ? '前后排 2+1' : null,
      ].filter((item): item is string => Boolean(item))
      const disabled = [
        memory.allowGap ? null : '「同排隔一席」',
        memory.allowSplit ? null : '「前后排 2+1」',
      ].filter((item): item is string => Boolean(item))
      const summary =
        allowed.length === 0
          ? '当前没有同排三连座；你未允许任何替代坐法，因此不会主动提出放宽。出现三连座时会立即提醒你。'
          : `当前没有同排三连座；你暂未允许${disabled.join('或')}，因此不会主动提出放宽。出现已允许的方案或三连座时会立即更新。`
      return {
        title: '按你的设置只等同排三连座',
        summary,
        reasons: [
          `检测到 ${counts.gap + counts.split} 组替代坐法，但均不在你当前允许的范围内（已开启：${allowed.join('、') || '无'}）`,
          '如需协商，可在偏好设置中勾选愿意接受的替代坐法。',
          ...(counts.pending > 0 ? [pendingReason] : []),
        ],
        compareNote,
      }
    }
    case 'PENDING_CONFIRMATION':
      return {
        title: '暂时无法确认合适组合',
        summary: `当前没有已确认可行的组合，仍有 ${counts.pending} 个座位待确认（暂未确认或限制待核）。等数据恢复有效后，我会自动重新评估。`,
        reasons: [
          '未确认、限制待核、暂停推荐、物品占座、有人就座及过期数据都不会被拼入方案',
          `当前明确可用 ${counts.eligible} 席；已确认的严格三连、隔位、前后排 2+1 均为 0 组`,
        ],
        compareNote,
      }
    case 'NO_ELIGIBLE':
      return {
        title: '当前没有可用空座',
        summary: '当前没有已确认空闲且未受限的座位。我会继续监测，一旦出现可用空位就重新规划。',
        reasons: ['限制待核、暂停推荐、物品占座、有人就座和暂未确认的座位均不计入可用'],
        compareNote,
      }
    case 'NO_COMBINATION':
    default:
      return {
        title: '暂时没有合适的组合',
        summary:
          '当前可用空座不足以组成允许的连座或替代坐法。我会继续监测，出现变化时自动重新规划，不会提出无效问题。',
        reasons: [
          `已确认可用空座 ${counts.eligible} 个；同排三连 0 组、隔位 ${counts.gap} 组、前后排 2+1 ${counts.split} 组`,
          preferenceZone === 'ANY'
            ? '未设置区域偏好'
            : `偏好区：${preferencePhrase(preferenceZone)}；无解时不降低权限、限制或时效要求`,
        ],
        compareNote,
      }
  }
}

export function explainAccepted(plan: PlanView, autoConfirmed: boolean): PlanExplanation {
  const label = PLAN_KIND_LABELS[plan.kind]
  const reasons = [
    '确认只表示你选择了当前展示的方案，不会预留座位，也不会改变四态统计',
    '后续状态、限制、时效或布局变化时，我会先复核；失效则撤回并重新规划',
  ]
  if (plan.overlap > 0) reasons.unshift(`沿用原方案 ${plan.overlap} 个位置`)
  if (plan.kind !== 'STRICT') {
    reasons.push('已记入长期偏好记忆：以后在候选条件并列时会优先考虑你接受过的坐法')
  }
  return {
    title: autoConfirmed ? '已确认采用三连座方案' : '已采用替代方案',
    summary: autoConfirmed
      ? `已采用位于${plan.zoneText}的${label}。此确认不会预留座位；若之后座位变化导致失效，我会立即撤回并重新规划。`
      : `已确认采用「${label}」方案，位于${plan.zoneText}。此确认不会预留座位；若之后座位状态或限制变化，我会先撤回并重新规划。`,
    reasons,
  }
}

export function explainDisconnected(): PlanExplanation {
  return {
    title: '连接中断，已撤回建议',
    summary:
      '实时连接已断开，旧方案不再展示。正在重新获取本页快照并重连，只有重新绑定成功后才恢复规划。',
    reasons: ['断线期间所有座位视为暂未确认，不会沿用旧空闲状态或旧临时键'],
  }
}

export function explainStale(): PlanExplanation {
  return {
    title: '数据超龄，已撤回建议',
    summary: '最新采集时间已超过 90 秒有效期，无法确认座位仍可用。已先撤下方案，等待新数据恢复。',
    reasons: ['90 秒及以内仍有效，超过 90 秒即失效；旧方案不会在失效期间继续高亮'],
  }
}

export function explainLayoutReload(fromVersion: number, toVersion: number): PlanExplanation {
  return {
    title: `布局版本已更新（v${fromVersion} → v${toVersion}）`,
    summary: '已撤回旧方案，正在按新版本重新获取快照并校验几何映射；旧页面的临时键不会跨版本复用。',
    reasons: ['布局版本变化后必须重新绑定坐标与邻接关系，不能沿用上一版本的方案'],
  }
}

export function explainUnsupported(detail: string): PlanExplanation {
  return {
    title: '当前布局无法确认连座',
    summary: `${detail}。自动选座已停用，普通座位图仍可查看，单座反馈仍按原流程使用。`,
    reasons: [
      '不会按屏幕像素距离、数组顺序或座位总数猜测相邻关系',
      '只有版本绑定且全部坐标逐一匹配时才会恢复规划',
    ],
  }
}

export function explainEnded(reason: EndedReason, message?: string): PlanExplanation {
  if (reason === 'ROOM_CLOSED') {
    return {
      title: '教室当前不可用，规划已结束',
      summary: `${message?.trim() || '教室已关闭或不再满足开放资格'}。座位图已收起，原方案已清空。`,
      reasons: ['闭室后不再保留候选方案；重新开放后需要重新获取快照并新建任务'],
    }
  }
  return {
    title: '已结束本次同行规划',
    summary: '当前方案与本次任务的拒绝记录已清空；你可以随时重新开始，本机偏好记忆不会被清除。',
    reasons: ['结束任务后不会再高亮组合，普通座位图与单座反馈仍可使用'],
  }
}

export function explainSuspended(reason: SuspendReason): PlanExplanation {
  if (reason === 'STALE') return explainStale()
  if (reason === 'LAYOUT_RELOAD') {
    return {
      title: '正在按新布局重新绑定',
      summary: '已撤回旧方案，等待新布局快照到达后重新校验连座关系。',
      reasons: [],
    }
  }
  return explainDisconnected()
}
