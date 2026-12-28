import { compareCellsRowMajor } from '../layouts'
import {
  cellDistance,
  cellZoneText,
  neighborInfo,
  regionMatches,
  regionLabel,
} from './map'
import type {
  GuideBoard,
  GuidePreferences,
  GuideSeat,
  GuideSeat as Cell,
  RegionPreference,
} from './types'

export type SolveWaitReason =
  | 'NO_ELIGIBLE'
  | 'NO_COMBINATION'
  | 'PENDING_CONFIRMATION'
  | 'NEED_SPLIT_CONSENT'
  | 'NEED_CROSS_REGION'
  | 'NEED_NON_ADJACENT_CONSENT'
  | 'NEED_NEIGHBOR_RELAX'
  | 'REGION_CONFLICT'
  | 'HARD_REGION_EMPTY'
  | 'HARD_NEIGHBOR_EMPTY'
  | 'GAP_TOO_LARGE'

export interface SolvedPlan {
  signature: string
  cellIds: string[]
  seatKeys: string[]
  segments: Array<{ cellIds: string[]; row: number; length: number }>
  segmentCount: number
  regionMatches: boolean
  regionText: string
  neighborSatisfied: boolean
  neighborSummary: string
  overlap: number
  retainedCellIds: string[]
  distance: number
}

export interface SolveResult {
  kind: 'plans' | 'compare' | 'ask_cross_region' | 'ask_split' | 'ask_non_adjacent' | 'wait'
  primary: SolvedPlan | null
  backup: SolvedPlan | null
  planA: SolvedPlan | null
  planB: SolvedPlan | null
  waitReason: SolveWaitReason | null
  gap: number
  regionRelaxed: boolean
}

export interface SolveInput {
  board: GuideBoard
  selectable: ReadonlySet<string>
  pendingCount: number
  need: number
  preferences: GuidePreferences
  anchors: ReadonlyArray<string>
  nearCellId?: string | null
}

interface CostState {
  segments: number
  overlap: number
  regionMismatch: number
  distance: number
  indices: number[]
}

function rowMajorIds(board: GuideBoard, ids: ReadonlyArray<string>): string[] {
  return [...ids].sort((a, b) => {
    const ca = board.byId.get(a)
    const cb = board.byId.get(b)
    if (ca && cb) return compareCellsRowMajor(ca, cb)
    return a.localeCompare(b)
  })
}

export function planSegments(board: GuideBoard, cellIds: ReadonlyArray<string>): SolvedPlan['segments'] {
  const sorted = rowMajorIds(board, cellIds)
  const groups: string[][] = []
  let current: string[] = []
  let prev: Cell | undefined
  for (const id of sorted) {
    const cell = board.byId.get(id)
    if (!cell) continue
    const adjacent = Boolean(
      board.trustedAdjacency &&
      prev &&
      prev.row === cell.row &&
      cell.col === prev.col + 1,
    )
    if (!adjacent && current.length > 0) {
      groups.push(current)
      current = []
    }
    current.push(id)
    prev = cell
  }
  if (current.length > 0) groups.push(current)
  return groups.map((group) => {
    const first = board.byId.get(group[0]!)!
    return { cellIds: group, row: first.row, length: group.length }
  })
}

function compareCost(a: CostState, b: CostState, priority: GuidePreferences['goalPriority']): number {
  if (priority === 'keep') {
    if (a.overlap !== b.overlap) return b.overlap - a.overlap
    if (a.segments !== b.segments) return a.segments - b.segments
  } else {
    if (a.segments !== b.segments) return a.segments - b.segments
    if (a.overlap !== b.overlap) return b.overlap - a.overlap
  }
  if (a.regionMismatch !== b.regionMismatch) return a.regionMismatch - b.regionMismatch
  if (a.distance !== b.distance) return a.distance - b.distance
  const len = Math.min(a.indices.length, b.indices.length)
  for (let i = 0; i < len; i += 1) {
    if (a.indices[i] !== b.indices[i]) return a.indices[i]! - b.indices[i]!
  }
  return a.indices.length - b.indices.length
}

function makePlan(input: SolveInput, cellIds: string[], region: RegionPreference, nearest?: string | null): SolvedPlan {
  const { board, anchors, nearCellId } = input
  const sorted = rowMajorIds(board, cellIds)
  const segments = planSegments(board, sorted)
  const anchorSet = new Set(anchors)
  const retained = sorted.filter((id) => anchorSet.has(id))
  const selected = sorted.map((id) => board.byId.get(id)).filter((cell): cell is GuideSeat => Boolean(cell))
  const regionMatch = selected.every((cell) => regionMatches(region, cell, board))
  const singleId = sorted.length === 1 ? sorted[0]! : null
  const near = nearest === undefined ? nearCellId : nearest
  const distance = near
    ? sorted.reduce((sum, id) => sum + cellDistance(board, id, near), 0)
    : 0
  let neighborSatisfied = false
  let neighborSummary: string
  if (singleId) {
    const info = neighborInfo(board, singleId)
    neighborSatisfied = info.bothEmpty
    neighborSummary = info.summary
  } else {
    neighborSatisfied = false
    neighborSummary = board.trustedAdjacency ? '按同排连续段评估' : '仅按区域和图上相对位置评估'
  }
  const regionParts = [...new Set(selected.map((cell) => cellZoneText(board, cell)))]
  const regionText = singleId && region !== 'ANY' && !regionMatch
    ? `区域外·${regionParts.join('、')}`
    : regionParts.join('、') || regionLabel(region)
  return {
    signature: `G:${sorted.join('|')}`,
    cellIds: sorted,
    seatKeys: sorted.map((id) => board.byId.get(id)!.seatKey),
    segments,
    segmentCount: segments.length,
    regionMatches: regionMatch,
    regionText,
    neighborSatisfied,
    neighborSummary,
    overlap: retained.length,
    retainedCellIds: retained,
    distance,
  }
}

function evaluateCell(input: SolveInput, cellId: string, neighborsEnabled: boolean): { region: boolean; neighbor: boolean } {
  const cell = input.board.byId.get(cellId)!
  return {
    region: regionMatches(input.preferences.region, cell, input.board),
    neighbor: !neighborsEnabled ? true : neighborInfo(input.board, cellId).bothEmpty,
  }
}

function compareSingle(
  board: GuideBoard,
  a: string,
  b: string,
  overlapSet: Set<string>,
  nearId: string | null,
  priority: GuidePreferences['goalPriority'],
): number {
  const aOverlap = overlapSet.has(a) ? 1 : 0
  const bOverlap = overlapSet.has(b) ? 1 : 0
  if (priority === 'keep' && aOverlap !== bOverlap) return bOverlap - aOverlap
  const aDist = nearId ? cellDistance(board, a, nearId) : 0
  const bDist = nearId ? cellDistance(board, b, nearId) : 0
  if (aDist !== bDist) return aDist - bDist
  if (priority !== 'keep' && aOverlap !== bOverlap) return bOverlap - aOverlap
  const ca = board.byId.get(a)!
  const cb = board.byId.get(b)!
  return compareCellsRowMajor(ca, cb)
}

function solveSingle(input: SolveInput): SolveResult {
  const { board, selectable, preferences } = input
  const ids = [...selectable].filter((id) => board.byId.has(id))
  const trusted = board.trustedAdjacency
  const neighborActive = preferences.neighborBothEmpty && trusted
  const neighborCanEvaluate = trusted
  const hardRegion = preferences.regionLevel === 'hard' && preferences.region !== 'ANY'
  const hardNeighbor = neighborActive && preferences.neighborLevel === 'hard'
  const anchors = new Set(input.anchors)
  const nearId = input.nearCellId ?? null
  const pendingCount = input.pendingCount

  if (ids.length === 0) {
    return {
      kind: 'wait',
      primary: null, backup: null, planA: null, planB: null,
      waitReason: pendingCount > 0 ? 'PENDING_CONFIRMATION' : 'NO_ELIGIBLE',
      gap: Math.max(0, input.need - ids.length), regionRelaxed: false,
    }
  }
  // 普通坐标地图不能确认邻座：硬邻座条件须先征得“只按区域安排”同意，软条件仅降级说明能力边界。
  if (preferences.neighborBothEmpty && preferences.neighborLevel === 'hard' && !trusted && !preferences.allowNonAdjacent) {
    return {
      kind: 'ask_non_adjacent',
      primary: null, backup: null, planA: null, planB: null,
      waitReason: 'NEED_NON_ADJACENT_CONSENT',
      gap: Math.max(0, input.need - ids.length),
      regionRelaxed: false,
    }
  }

  const regionPool = preferences.region !== 'ANY' ? ids.filter((id) => evaluateCell(input, id, false).region) : ids
  const neighborPool = neighborActive && neighborCanEvaluate
    ? ids.filter((id) => evaluateCell(input, id, true).neighbor)
    : ids
  if (hardRegion && regionPool.length === 0) {
    return {
      kind: 'wait',
      primary: null, backup: null, planA: null, planB: null,
      waitReason: 'HARD_REGION_EMPTY',
      gap: Math.max(0, input.need - ids.length),
      regionRelaxed: false,
    }
  }
  if (hardNeighbor && neighborPool.length === 0) {
    return {
      kind: 'wait',
      primary: null, backup: null, planA: null, planB: null,
      waitReason: 'HARD_NEIGHBOR_EMPTY',
      gap: Math.max(0, input.need - ids.length),
      regionRelaxed: false,
    }
  }

  const sorter = (list: string[]) => [...list].sort((a, b) => compareSingle(board, a, b, anchors, nearId, preferences.goalPriority))
  if (preferences.region !== 'ANY' && regionPool.length === 0) {
    if (preferences.regionLevel === 'hard') {
      return {
        kind: 'wait', primary: null, backup: null, planA: null, planB: null,
        waitReason: 'HARD_REGION_EMPTY', gap: Math.max(0, input.need - ids.length), regionRelaxed: false,
      }
    }
    const outside = neighborActive && neighborCanEvaluate && neighborPool.length > 0 ? neighborPool : ids
    if (!preferences.allowCrossRegion && outside.length > 0) {
      return {
        kind: 'ask_cross_region', primary: null, backup: null, planA: null, planB: null,
        waitReason: 'NEED_CROSS_REGION', gap: maxGap(input, ids.length), regionRelaxed: false,
      }
    }
    if (outside.length > 0) {
      const ordered = sorter(outside)
      const primaryId = ordered[0]!
      const backupId = ordered.find((id) => id !== primaryId)
      return {
        kind: 'plans',
        primary: makePlan(input, [primaryId], preferences.region, nearId),
        backup: backupId ? makePlan(input, [backupId], preferences.region, nearId) : null,
        planA: null, planB: null, waitReason: null, gap: 0, regionRelaxed: true,
      }
    }
    return {
      kind: 'wait', primary: null, backup: null, planA: null, planB: null,
      waitReason: 'NO_COMBINATION', gap: maxGap(input, ids.length), regionRelaxed: false,
    }
  }

  const pool = preferences.region !== 'ANY' && !preferences.allowCrossRegion ? regionPool : ids
  const full = pool.filter((id) => neighborActive ? neighborPool.includes(id) : true)
  const withPreference = (id: string) => {
    const ev = evaluateCell(input, id, neighborActive && neighborCanEvaluate)
    return ev
  }

  if (full.length > 0) {
    const ordered = sorter(full)
    const primaryId = ordered[0]!
    const backupCandidates = pool.filter((id) => id !== primaryId)
    // 同区域/同偏好优先作为备选
    const primaryPref = withPreference(primaryId)
    backupCandidates.sort((a, b) => {
      const ea = withPreference(a)
      const eb = withPreference(b)
      const score = (e: { region: boolean; neighbor: boolean }) =>
        (e.region === primaryPref.region ? 0 : 1) * 2 + (e.neighbor === primaryPref.neighbor ? 0 : 1)
      const diff = score(ea) - score(eb)
      if (diff !== 0) return diff
      return compareSingle(board, a, b, anchors, nearId, preferences.goalPriority)
    })
    const backupId = backupCandidates[0]
    return {
      kind: 'plans',
      primary: makePlan(input, [primaryId], preferences.region, nearId),
      backup: backupId ? makePlan(input, [backupId], preferences.region, nearId) : null,
      planA: null, planB: null, waitReason: null,
      gap: 0, regionRelaxed: false,
    }
  }

  if (hardNeighbor) {
    // 硬性邻座条件不可被区域比较放宽：只在满足硬邻座的候选内继续，必要时按跨区协商。
    const compliant = neighborPool.filter((id) => !hardRegion || regionMatches(preferences.region, board.byId.get(id)!, board))
    if (compliant.length === 0) {
      return {
        kind: 'wait', primary: null, backup: null, planA: null, planB: null,
        waitReason: hardRegion ? 'HARD_REGION_EMPTY' : 'HARD_NEIGHBOR_EMPTY',
        gap: Math.max(0, input.need - ids.length), regionRelaxed: false,
      }
    }
    if (preferences.region !== 'ANY' && !hardRegion) {
      const inRegion = compliant.filter((id) => regionMatches(preferences.region, board.byId.get(id)!, board))
      if (inRegion.length === 0 && !preferences.allowCrossRegion) {
        return {
          kind: 'ask_cross_region', primary: null, backup: null, planA: null, planB: null,
          waitReason: 'NEED_CROSS_REGION', gap: maxGap(input, ids.length), regionRelaxed: false,
        }
      }
      const poolC = inRegion.length > 0 ? inRegion : compliant
      const ordered = sorter(poolC)
      const primaryId = ordered[0]!
      const backupId = ordered.find((id) => id !== primaryId)
      return {
        kind: 'plans',
        primary: makePlan(input, [primaryId], preferences.region, nearId),
        backup: backupId ? makePlan(input, [backupId], preferences.region, nearId) : null,
        planA: null, planB: null, waitReason: null, gap: 0, regionRelaxed: inRegion.length === 0,
      }
    }
    const ordered = sorter(compliant)
    const primaryId = ordered[0]!
    const backupId = ordered.find((id) => id !== primaryId)
    return {
      kind: 'plans',
      primary: makePlan(input, [primaryId], preferences.region, nearId),
      backup: backupId ? makePlan(input, [backupId], preferences.region, nearId) : null,
      planA: null, planB: null, waitReason: null, gap: 0, regionRelaxed: false,
    }
  }

  const regionOnly = regionPool
  const neighborOnly = neighborActive && neighborCanEvaluate ? neighborPool.filter((id) => !hardRegion || regionMatches(preferences.region, board.byId.get(id)!, board)) : []

  if (neighborActive && preferences.regionLevel === 'soft' && preferences.region !== 'ANY' && regionOnly.length > 0 && neighborOnly.length > 0 && neighborOnly.every((id) => !regionMatches(preferences.region, board.byId.get(id)!, board))) {
    const a = sorter(regionOnly)[0]!
    const b = sorter(neighborOnly)[0]!
    return {
      kind: 'compare',
      primary: null, backup: null,
      planA: makePlan(input, [a], preferences.region, nearId),
      planB: makePlan(input, [b], preferences.region, nearId),
      waitReason: 'REGION_CONFLICT', gap: 0, regionRelaxed: false,
    }
  }

  if (hardRegion) {
    const primaryId = sorter(regionOnly)[0]
    if (!primaryId) {
      return {
        kind: 'wait', primary: null, backup: null, planA: null, planB: null,
        waitReason: 'HARD_REGION_EMPTY', gap: Math.max(0, input.need - ids.length), regionRelaxed: false,
      }
    }
    const backupId = sorter(regionOnly.filter((id) => id !== primaryId))[0]
    return {
      kind: 'plans',
      primary: makePlan(input, [primaryId], preferences.region, nearId),
      backup: backupId ? makePlan(input, [backupId], preferences.region, nearId) : null,
      planA: null, planB: null, waitReason: null, gap: 0, regionRelaxed: false,
    }
  }

  if (preferences.region !== 'ANY' && regionOnly.length === 0) {
    const outside = neighborActive && neighborCanEvaluate ? neighborPool : ids
    if (!preferences.allowCrossRegion && preferences.regionLevel === 'soft' && outside.length > 0) {
      return {
        kind: 'ask_cross_region', primary: null, backup: null, planA: null, planB: null,
        waitReason: 'NEED_CROSS_REGION', gap: maxGap(input, ids.length), regionRelaxed: false,
      }
    }
    if (outside.length > 0) {
      const ordered = sorter(outside)
      const primaryId = ordered[0]!
      const backupId = ordered.find((id) => id !== primaryId)
      return {
        kind: 'plans',
        primary: makePlan(input, [primaryId], preferences.region, nearId),
        backup: backupId ? makePlan(input, [backupId], preferences.region, nearId) : null,
        planA: null, planB: null, waitReason: null, gap: 0, regionRelaxed: true,
      }
    }
    return {
      kind: 'wait', primary: null, backup: null, planA: null, planB: null,
      waitReason: 'NO_COMBINATION', gap: maxGap(input, ids.length), regionRelaxed: false,
    }
  }

  // 有区域候选但邻座偏好无候选：优先按区域给方案，解释邻座无法满足
  const ordered = sorter(pool)
  const primaryId = ordered[0]
  if (!primaryId) {
    return {
      kind: 'wait', primary: null, backup: null, planA: null, planB: null,
      waitReason: pendingCount > 0 ? 'PENDING_CONFIRMATION' : 'NO_ELIGIBLE',
      gap: maxGap(input, ids.length), regionRelaxed: false,
    }
  }
  const backupId = ordered.find((id) => id !== primaryId)
  return {
    kind: 'plans',
    primary: makePlan(input, [primaryId], preferences.region, nearId),
    backup: backupId ? makePlan(input, [backupId], preferences.region, nearId) : null,
    planA: null, planB: null, waitReason: null, gap: 0, regionRelaxed: false,
  }
}

function maxGap(input: SolveInput, selectableCount: number): number {
  return Math.max(0, input.need - selectableCount)
}

function bestGroupPlanFromPool(
  input: SolveInput,
  pool: ReadonlyArray<string>,
  allowSplit: boolean,
): SolvedPlan | null {
  const { board, selectable, preferences } = input
  const k = input.need
  const ids = rowMajorIds(board, pool.filter((id) => selectable.has(id) && board.byId.has(id)))
  if (k <= 0 || ids.length < k) return null
  const cells = ids.map((id) => board.byId.get(id)!)
  const anchors = new Set(input.anchors)
  const nearId = input.nearCellId ?? null
  interface State {
    segments: number
    overlap: number
    regionMismatch: number
    distance: number
    indices: number[]
  }
  const keyOf = (j: number, prev: number) => `${j}|${prev}`
  let states = new Map<string, State>()
  states.set(keyOf(0, 0), { segments: 0, overlap: 0, regionMismatch: 0, distance: 0, indices: [] })
  for (let index = 0; index < cells.length; index += 1) {
    const cell = cells[index]!
    const next = new Map<string, State>()
    const put = (key: string, candidate: State) => {
      const existing = next.get(key)
      if (!existing || compareCost(candidate, existing, preferences.goalPriority) < 0) next.set(key, candidate)
    }
    for (const [key, state] of states) {
      const [jRaw, prevRaw] = key.split('|')
      const j = Number(jRaw)
      const prev = Number(prevRaw)
      put(keyOf(j, 0), { ...state, indices: [...state.indices] })
      if (j >= k) continue
      const adjacent = prev === 1 && index > 0 && board.trustedAdjacency &&
        cells[index - 1]!.row === cell.row && cell.col === cells[index - 1]!.col + 1
      const newSegments = state.segments + (adjacent ? 0 : 1)
      if (!allowSplit && newSegments > 1) continue
      const mismatch = regionMatches(preferences.region, cell, board) ? 0 : 1
      const dist = nearId ? cellDistance(board, cell.id, nearId) : 0
      put(keyOf(j + 1, 1), {
        segments: newSegments,
        overlap: state.overlap + (anchors.has(cell.id) ? 1 : 0),
        regionMismatch: state.regionMismatch + mismatch,
        distance: state.distance + dist,
        indices: [...state.indices, index],
      })
    }
    states = next
  }
  let best: State | null = null
  for (const prev of [0, 1]) {
    const candidate = states.get(keyOf(k, prev))
    if (candidate && (!best || compareCost(candidate, best, preferences.goalPriority) < 0)) best = candidate
  }
  if (!best) return null
  return makePlan(input, best.indices.map((index) => ids[index]!), preferences.region, nearId)
}

function bestGroupPlan(input: SolveInput, pool: ReadonlyArray<string>, allowSplit: boolean): SolvedPlan | null {
  return bestGroupPlanFromPool(input, pool, allowSplit)
}

function groupBackup(input: SolveInput, primary: SolvedPlan, pool: ReadonlyArray<string>, allowSplit: boolean): SolvedPlan | null {
  if (input.need > 4) return null
  const candidates: SolvedPlan[] = []
  for (const excluded of primary.cellIds) {
    const plan = bestGroupPlan(input, pool.filter((id) => id !== excluded), allowSplit)
    if (plan) candidates.push(plan)
  }
  candidates.sort((a, b) => {
    if (a.segmentCount !== b.segmentCount) return a.segmentCount - b.segmentCount
    if (a.overlap !== b.overlap) return b.overlap - a.overlap
    if (a.distance !== b.distance) return a.distance - b.distance
    return a.cellIds.join('|').localeCompare(b.cellIds.join('|'))
  })
  return candidates[0] ?? null
}

function solveGroup(input: SolveInput): SolveResult {
  const { board, selectable, preferences, need } = input
  const ids = [...selectable].filter((id) => board.byId.has(id))
  const pendingCount = input.pendingCount
  const gapBase = Math.max(0, need - ids.length)
  if (need > ids.length) {
    return {
      kind: 'wait', primary: null, backup: null, planA: null, planB: null,
      waitReason: pendingCount > 0 && need <= ids.length + pendingCount ? 'PENDING_CONFIRMATION' : 'GAP_TOO_LARGE',
      gap: gapBase, regionRelaxed: false,
    }
  }
  if (!board.trustedAdjacency && !preferences.allowNonAdjacent) {
    return {
      kind: 'ask_non_adjacent', primary: null, backup: null, planA: null, planB: null,
      waitReason: 'NEED_NON_ADJACENT_CONSENT', gap: gapBase, regionRelaxed: false,
    }
  }
  const hardRegion = preferences.regionLevel === 'hard' && preferences.region !== 'ANY'
  const regionPool = hardRegion ? ids.filter((id) => regionMatches(preferences.region, board.byId.get(id)!, board)) : ids
  if (hardRegion && regionPool.length < need) {
    return {
      kind: 'wait', primary: null, backup: null, planA: null, planB: null,
      waitReason: 'HARD_REGION_EMPTY', gap: Math.max(0, need - regionPool.length), regionRelaxed: false,
    }
  }
  const empty = { planA: null, planB: null }
  const withPlans = (primary: SolvedPlan, backup: SolvedPlan | null, regionRelaxed: boolean): SolveResult => ({
    kind: 'plans',
    primary,
    // 分排方案需要单独确认，不作为无需二次确认的备选直接采用。
    backup: backup && primary.segmentCount === 1 && backup.segmentCount === 1 && backup.signature !== primary.signature ? backup : null,
    ...empty,
    waitReason: null,
    gap: 0,
    regionRelaxed,
  })
  const askSplit = (plan: SolvedPlan, regionRelaxed = false): SolveResult => ({
    kind: 'ask_split', primary: plan, backup: null, ...empty,
    waitReason: 'NEED_SPLIT_CONSENT', gap: 0, regionRelaxed,
  })
  const planWithBackup = (
    plan: SolvedPlan,
    pool: ReadonlyArray<string>,
    allowSplit: boolean,
    backupPool?: ReadonlyArray<string>,
  ): SolveResult => {
    const backup = groupBackup(input, plan, pool, allowSplit) ??
      (backupPool ? groupBackup(input, plan, backupPool, true) : null)
    return withPlans(plan, backup, false)
  }
  const attempt = (pool: ReadonlyArray<string>): { result: SolveResult; hasPlan: boolean } => {
    // 学生允许的坐法内统一按 goalPriority 比较：优先保留先看保留席数，优先连座先看分段数。
    if (preferences.allowSplit) {
      const plan = bestGroupPlan(input, pool, true)
      return plan ? { result: planWithBackup(plan, pool, true), hasPlan: true } : { result: emptyWait(), hasPlan: false }
    }
    const single = bestGroupPlan(input, pool, false)
    if (single) return { result: planWithBackup(single, pool, false), hasPlan: true }
    const split = bestGroupPlan(input, pool, true)
    if (split) return { result: askSplit(split), hasPlan: true }
    return { result: emptyWait(), hasPlan: false }
  }
  const emptyWait = (regionRelaxed = false): SolveResult => ({
    kind: 'wait', primary: null, backup: null, ...empty,
    waitReason: 'NO_COMBINATION', gap: 0, regionRelaxed,
  })

  if (hardRegion) {
    const { result, hasPlan } = attempt(regionPool)
    if (hasPlan) return result
    return emptyWait()
  }

  const hasRegion = preferences.region !== 'ANY'
  const regionCandidates = hasRegion ? ids.filter((id) => regionMatches(preferences.region, board.byId.get(id)!, board)) : ids
  if (hasRegion && regionCandidates.length > 0) {
    const { result, hasPlan } = attempt(regionCandidates)
    if (hasPlan && result.kind !== 'wait') {
      if (result.kind === 'plans' && result.primary) {
        const backup = groupBackup(input, result.primary, regionCandidates, preferences.allowSplit) ??
          (preferences.allowCrossRegion ? groupBackup(input, result.primary, ids, true) : null)
        return withPlans(result.primary, backup, false)
      }
      return result
    }
  }

  if (hasRegion && !preferences.allowCrossRegion) {
    const wholeAllowed = preferences.allowSplit
      ? bestGroupPlan(input, ids, true)
      : bestGroupPlan(input, ids, false)
    if (wholeAllowed) {
      return {
        kind: 'ask_cross_region', primary: null, backup: null, ...empty,
        waitReason: 'NEED_CROSS_REGION', gap: 0, regionRelaxed: false,
      }
    }
    if (!preferences.allowSplit) {
      const split = bestGroupPlan(input, ids, true)
      if (split) return askSplit(split)
    }
    return emptyWait()
  }

  // 不限区域或学生已同意跨区：按当前允许坐法与优先级在全部可选席位中求解
  const { result, hasPlan } = attempt(ids)
  if (hasPlan && result.kind === 'plans' && result.primary) {
    const backup = groupBackup(input, result.primary, ids, preferences.allowSplit)
    return withPlans(result.primary, backup, hasRegion)
  }
  if (hasPlan) return { ...result, regionRelaxed: hasRegion }
  return emptyWait(hasRegion)
}

export function solveGuide(input: SolveInput): SolveResult {
  if (input.need <= 0) {
    return {
      kind: 'plans', primary: null, backup: null, planA: null, planB: null,
      waitReason: null, gap: 0, regionRelaxed: false,
    }
  }
  return input.need === 1 ? solveSingle(input) : solveGroup(input)
}

export function bruteForceGroupBest(
  board: GuideBoard,
  selectable: ReadonlyArray<string>,
  need: number,
  preferences: GuidePreferences,
  anchors: ReadonlyArray<string> = [],
): string[] | null {
  const ids = rowMajorIds(board, selectable)
  if (need <= 0 || ids.length < need) return null
  if (need > ids.length) return null
  if (preferences.regionLevel === 'hard' && preferences.region !== 'ANY') {
    const filtered = ids.filter((id) => regionMatches(preferences.region, board.byId.get(id)!, board))
    if (filtered.length < need) return null
    return bruteForceGroupBest(board, filtered, need, { ...preferences, region: 'ANY', regionLevel: 'soft' }, anchors)
  }
  const anchorSet = new Set(anchors)
  let best: { cost: CostState; ids: string[] } | null = null
  const chosen: number[] = []
  const visit = (start: number, remaining: number) => {
    if (remaining === 0) {
      const selected = chosen.map((index) => ids[index]!)
      const plan = makePlan({ board, selectable: new Set(selectable), pendingCount: 0, need, preferences, anchors }, selected, preferences.region, null)
      const cost: CostState = {
        segments: plan.segmentCount,
        overlap: selected.filter((id) => anchorSet.has(id)).length,
        regionMismatch: selected.filter((id) => !regionMatches(preferences.region, board.byId.get(id)!, board)).length,
        distance: 0,
        indices: [...chosen],
      }
      if (!best || compareCost(cost, best.cost, preferences.goalPriority) < 0) best = { cost, ids: selected }
      return
    }
    for (let i = start; i <= ids.length - remaining; i += 1) {
      chosen.push(i)
      visit(i + 1, remaining - 1)
      chosen.pop()
    }
  }
  visit(0, need)
  if (!best) return null
  return (best as { cost: CostState; ids: string[] }).ids
}
