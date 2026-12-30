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
  PowerSide,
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
  | 'HARD_POWER_EMPTY'
  | 'NO_POWER_DATA'
  | 'NEED_POWER_POSITION_CONSENT'
  | 'GAP_TOO_LARGE'

export interface PowerSolvePoint {
  id: string
  side: Exclude<PowerSide, 'ANY'>
  frontCellId: string | null
  nearCellIds: ReadonlyArray<string>
  /** 现场“线够不到”等配对纠正：该点对这些座位不计紧靠/附近。 */
  blockedCellIds?: ReadonlyArray<string>
}

export interface PowerSolveConfig {
  points: ReadonlyArray<PowerSolvePoint>
  requireCount: number
  mode: 'soft' | 'hard'
  side: PowerSide
  /** 持久化需求总数（用于说明还缺几处紧靠位置），默认等于 requireCount。 */
  requestedCount?: number
}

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
  powerMatched: number
  powerRequired: number
  powerTightCellIds: string[]
  powerTightSides: Array<Exclude<PowerSide, 'ANY'>>
  powerNearCount: number
  powerNote: string
  powerSeatCellIds: string[]
}

export type CompareKind = 'region_vs_neighbor' | 'region_vs_connect' | 'power_vs_connect' | 'power_vs_region'

export interface SolveResult {
  kind: 'plans' | 'compare' | 'ask_cross_region' | 'ask_split' | 'ask_non_adjacent' | 'wait'
  primary: SolvedPlan | null
  backup: SolvedPlan | null
  planA: SolvedPlan | null
  planB: SolvedPlan | null
  waitReason: SolveWaitReason | null
  gap: number
  regionRelaxed: boolean
  compareKind?: CompareKind
}

export interface SolveInput {
  board: GuideBoard
  selectable: ReadonlySet<string>
  pendingCount: number
  need: number
  preferences: GuidePreferences
  anchors: ReadonlyArray<string>
  nearCellId?: string | null
  power?: PowerSolveConfig | null
}

const solverStatsState = {
  solves: 0,
  durationMs: 0,
  maxStates: 0,
  baselineStates: 0,
  maskedStates: 0,
  runs: 0,
}

export function resetSolverStats(): void {
  solverStatsState.solves = 0
  solverStatsState.durationMs = 0
  solverStatsState.maxStates = 0
  solverStatsState.baselineStates = 0
  solverStatsState.maskedStates = 0
  solverStatsState.runs = 0
}

export function getSolverStats(): typeof solverStatsState {
  return { ...solverStatsState }
}

interface CostState {
  segments: number
  overlap: number
  regionMismatch: number
  distance: number
  nearCount: number
  indices: number[]
}

interface ActivePowerPoint {
  id: string
  side: Exclude<PowerSide, 'ANY'>
  frontCellId: string | null
  nearCellIds: Set<string>
  blocked: Set<string>
}

export function activePowerPoints(power?: PowerSolveConfig | null): ActivePowerPoint[] {
  if (!power || power.requireCount <= 0) return []
  const side = power.side
  return power.points
    .filter((point) => side === 'ANY' || point.side === side)
    .filter((point) => point.frontCellId !== null)
    .slice(0, 2)
    .map((point) => ({
      id: point.id,
      side: point.side,
      frontCellId: point.frontCellId,
      nearCellIds: new Set(point.nearCellIds),
      blocked: new Set(point.blockedCellIds ?? []),
    }))
}

function popcount2(mask: number): number {
  return (mask & 1 ? 1 : 0) + (mask & 2 ? 1 : 0)
}

export function powerSummaryFor(power: PowerSolveConfig | null | undefined, cellIds: ReadonlyArray<string>): {
  matched: number
  required: number
  tightCellIds: string[]
  tightSides: Array<Exclude<PowerSide, 'ANY'>>
  nearCount: number
  note: string
} {
  if (!power || power.requireCount <= 0) {
    return { matched: 0, required: 0, tightCellIds: [], tightSides: [], nearCount: 0, note: '' }
  }
  const points = activePowerPoints(power)
  const selected = new Set(cellIds)
  const hit = points.filter((point) =>
    point.frontCellId !== null && selected.has(point.frontCellId) && !point.blocked.has(point.frontCellId),
  )
  const required = Math.max(0, Math.min(power.requireCount, power.requestedCount ?? power.requireCount))
  const matched = Math.min(required, hit.length)
  const tightCellIds = [...new Set(hit.map((point) => point.frontCellId!).filter(Boolean))]
  const tightSides = hit.map((point) => point.side)
  const nearCells = new Set<string>()
  for (const point of points) {
    for (const id of point.nearCellIds) {
      if (selected.has(id) && !point.blocked.has(id) && !tightCellIds.includes(id)) nearCells.add(id)
    }
  }
  const nearCount = nearCells.size
  const sideLabel = tightSides.length > 0
    ? `（${tightSides.map((side) => side === 'LEFT' ? '左端' : '右端').join('、')}）`
    : ''
  let note: string
  if (matched >= required && required > 0) {
    note = `紧靠参考位置 ${matched} 人${sideLabel}` + (nearCount > 0 ? `，另有 ${nearCount} 席在附近` : '')
  } else if (points.length === 0) {
    note = `还缺 ${required} 处紧靠参考位置（没有可用的参考位置资料）`
  } else if (matched === 0) {
    note = `未紧靠任何参考位置，还缺 ${required} 处紧靠位置（参考位置只表示图上关系，不保证能用）`
  } else {
    note = `紧靠参考位置 ${matched}/${required} 人${sideLabel}，还缺 ${required - matched} 处紧靠位置（不估计实际插孔容量）`
  }
  return { matched, required, tightCellIds, tightSides, nearCount, note }
}

function applyPowerPlanSummary(input: SolveInput, plan: Omit<SolvedPlan, 'powerMatched' | 'powerRequired' | 'powerTightCellIds' | 'powerTightSides' | 'powerNearCount' | 'powerNote' | 'powerSeatCellIds'>): SolvedPlan {
  const summary = powerSummaryFor(input.power, plan.cellIds)
  return {
    ...plan,
    powerMatched: summary.matched,
    powerRequired: summary.required,
    powerTightCellIds: summary.tightCellIds,
    powerTightSides: summary.tightSides,
    powerNearCount: summary.nearCount,
    powerNote: summary.note,
    powerSeatCellIds: [...summary.tightCellIds],
  }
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

export type GroupCostOrder = 'default' | 'power' | 'connect-first'

function comparePowerOrder(
  a: CostState,
  b: CostState,
  order: 'power' | 'connect-first',
  required: number,
  maskA: number,
  maskB: number,
): number {
  const matchedA = Math.min(required, popcount2(maskA))
  const matchedB = Math.min(required, popcount2(maskB))
  if (order === 'power') {
    if (matchedA !== matchedB) return matchedB - matchedA
    if (a.overlap !== b.overlap) return b.overlap - a.overlap
    if (a.segments !== b.segments) return a.segments - b.segments
    if (a.nearCount !== b.nearCount) return b.nearCount - a.nearCount
  } else {
    if (a.segments !== b.segments) return a.segments - b.segments
    if (matchedA !== matchedB) return matchedB - matchedA
    if (a.overlap !== b.overlap) return b.overlap - a.overlap
    if (a.nearCount !== b.nearCount) return b.nearCount - a.nearCount
  }
  if (a.regionMismatch !== b.regionMismatch) return a.regionMismatch - b.regionMismatch
  if (a.distance !== b.distance) return a.distance - b.distance
  const len = Math.min(a.indices.length, b.indices.length)
  for (let i = 0; i < len; i += 1) {
    if (a.indices[i] !== b.indices[i]) return a.indices[i]! - b.indices[i]!
  }
  return a.indices.length - b.indices.length
}

function compareCost(
  a: CostState,
  b: CostState,
  priority: GuidePreferences['goalPriority'],
  powerOrder?: { order: 'power' | 'connect-first'; required: number; maskA: number; maskB: number },
): number {
  if (powerOrder) return comparePowerOrder(a, b, powerOrder.order, powerOrder.required, powerOrder.maskA, powerOrder.maskB)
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
  return applyPowerPlanSummary(input, {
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
  })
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

function solveSinglePower(input: SolveInput): SolveResult | null {
  const power = input.power
  if (!power || power.requireCount <= 0) return null
  const { board, selectable, preferences } = input
  const ids = [...selectable].filter((id) => board.byId.has(id))
  if (ids.length === 0) return null
  if (preferences.neighborBothEmpty && preferences.neighborLevel === 'hard' && !board.trustedAdjacency && !preferences.allowNonAdjacent) {
    return null
  }
  const hardRegion = preferences.regionLevel === 'hard' && preferences.region !== 'ANY'
  let pool = hardRegion ? ids.filter((id) => regionMatches(preferences.region, board.byId.get(id)!, board)) : ids
  if (hardRegion && pool.length === 0) return null
  const neighborActive = preferences.neighborBothEmpty && board.trustedAdjacency
  const hardNeighbor = neighborActive && preferences.neighborLevel === 'hard'
  if (hardNeighbor) {
    const neighborPool = pool.filter((id) => neighborInfo(board, id).bothEmpty)
    if (neighborPool.length === 0) return null
    pool = neighborPool
  }
  const points = activePowerPoints(power)
  const matchOf = (id: string) => points.find((point) => point.frontCellId === id && !point.blocked.has(id))
  const nearOf = (id: string) => points.some((point) => point.nearCellIds.has(id) && !point.blocked.has(id))
  const anchors = new Set(input.anchors)
  const nearId = input.nearCellId ?? null
  const tightPool = pool.filter((id) => Boolean(matchOf(id)))
  if (power.mode === 'hard' && tightPool.length === 0) {
    return {
      kind: 'wait', primary: null, backup: null, planA: null, planB: null,
      waitReason: 'HARD_POWER_EMPTY', gap: Math.max(0, input.need - ids.length), regionRelaxed: false,
    }
  }
  const sortPower = (list: string[]) => [...list].sort((a, b) => {
    const ma = matchOf(a) ? 1 : 0
    const mb = matchOf(b) ? 1 : 0
    if (ma !== mb) return mb - ma
    const na = nearOf(a) ? 1 : 0
    const nb = nearOf(b) ? 1 : 0
    if (na !== nb) return nb - na
    const ra = regionMatches(preferences.region, board.byId.get(a)!, board) ? 1 : 0
    const rb = regionMatches(preferences.region, board.byId.get(b)!, board) ? 1 : 0
    if (preferences.region !== 'ANY' && ra !== rb) return rb - ra
    if (neighborActive) {
      const ba = neighborInfo(board, a).bothEmpty ? 1 : 0
      const bb = neighborInfo(board, b).bothEmpty ? 1 : 0
      if (ba !== bb) return bb - ba
    }
    return compareSingle(board, a, b, anchors, nearId, preferences.goalPriority)
  })
  const regionMatchesSoft = preferences.region !== 'ANY' && !hardRegion
  // 先过滤必须紧靠的硬条件，区域软偏好只能在可行席位中排序。
  const feasible = power.mode === 'hard' ? pool.filter((id) => Boolean(matchOf(id))) : pool
  let rankedPool = feasible
  if (regionMatchesSoft) {
    const inRegion = feasible.filter((id) => regionMatches(preferences.region, board.byId.get(id)!, board))
    if (inRegion.length > 0) rankedPool = inRegion
    else if (!preferences.allowCrossRegion) {
      const outsideHasTight = pool.some((id) => Boolean(matchOf(id)))
      if (outsideHasTight) {
        return {
          kind: 'ask_cross_region', primary: null, backup: null, planA: null, planB: null,
          waitReason: 'NEED_CROSS_REGION', gap: Math.max(0, input.need - ids.length), regionRelaxed: false,
        }
      }
    }
  }
  if (rankedPool.length === 0) {
    return {
      kind: 'wait', primary: null, backup: null, planA: null, planB: null,
      waitReason: power.mode === 'hard' ? 'HARD_POWER_EMPTY' : 'NO_COMBINATION',
      gap: Math.max(0, input.need - ids.length),
      regionRelaxed: false,
    }
  }
  const ordered = sortPower(rankedPool)
  const primaryId = ordered[0]!
  const backupId = ordered.find((id) => id !== primaryId)
  return {
    kind: 'plans',
    primary: makePlan(input, [primaryId], preferences.region, nearId),
    backup: backupId ? makePlan(input, [backupId], preferences.region, nearId) : null,
    planA: null, planB: null, waitReason: null, gap: 0,
    regionRelaxed: regionMatchesSoft && !regionMatches(preferences.region, board.byId.get(primaryId)!, board),
  }
}

function solveSingle(input: SolveInput): SolveResult {
  if (input.power && input.power.requireCount > 0) {
    const powered = solveSinglePower(input)
    if (powered) return powered
  }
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
  powerOrder?: 'power' | 'connect-first',
): SolvedPlan | null {
  const { board, selectable, preferences } = input
  const k = input.need
  const ids = rowMajorIds(board, pool.filter((id) => selectable.has(id) && board.byId.has(id)))
  if (k <= 0 || ids.length < k) return null
  const cells = ids.map((id) => board.byId.get(id)!)
  const anchors = new Set(input.anchors)
  const nearId = input.nearCellId ?? null
  const power = input.power ?? null
  const powerPoints = powerOrder ? activePowerPoints(power) : []
  const maskEnabled = powerOrder !== undefined && powerPoints.length > 0
  const required = power ? Math.max(0, power.requireCount) : 0
  const keyOf = (j: number, prev: number, mask: number) => `${j}|${prev}|${mask}`
  const parseKey = (key: string): [number, number, number] => {
    const [jRaw, prevRaw, maskRaw] = key.split('|')
    return [Number(jRaw), Number(prevRaw), Number(maskRaw ?? 0)]
  }
  let states = new Map<string, CostState>()
  states.set(keyOf(0, 0, 0), { segments: 0, overlap: 0, regionMismatch: 0, distance: 0, nearCount: 0, indices: [] })
  let maxStates = states.size
  for (let index = 0; index < cells.length; index += 1) {
    const cell = cells[index]!
    const next = new Map<string, CostState>()
    const put = (key: string, candidate: CostState) => {
      const existing = next.get(key)
      if (!existing) {
        next.set(key, candidate)
        return
      }
      const [, , maskA] = parseKey(key)
      const [, , maskB] = parseKey(key)
      void maskB
      const orderInfo = powerOrder && maskEnabled
        ? { order: powerOrder, required, maskA, maskB: maskA }
        : undefined
      if (compareCost(candidate, existing, preferences.goalPriority, orderInfo) < 0) next.set(key, candidate)
    }
    // put 比较同 key 状态时两端掩码一致，不需要额外 mask 参数；跨掩码比较在 put 外按 key 相同处理。
    const putWith = (candidateKey: string, candidate: CostState, existingKey?: string) => {
      const existing = next.get(candidateKey)
      if (!existing) {
        next.set(candidateKey, candidate)
        return
      }
      const [, , maskA] = parseKey(candidateKey)
      const [, , maskB] = parseKey(existingKey ?? candidateKey)
      const orderInfo = powerOrder && maskEnabled
        ? { order: powerOrder, required, maskA, maskB }
        : undefined
      if (compareCost(candidate, existing, preferences.goalPriority, orderInfo) < 0) next.set(candidateKey, candidate)
    }
    void put
    let cellMask = 0
    let nearHit = 0
    if (maskEnabled) {
      powerPoints.forEach((point, pointIndex) => {
        if (point.frontCellId === cell.id && !point.blocked.has(cell.id)) cellMask |= (1 << pointIndex)
        if (point.nearCellIds.has(cell.id) && !point.blocked.has(cell.id)) nearHit = 1
      })
    }
    for (const [key, state] of states) {
      const [j, prev, mask] = parseKey(key)
      putWith(keyOf(j, 0, mask), { ...state, indices: [...state.indices] })
      if (j >= k) continue
      const adjacent = prev === 1 && index > 0 && board.trustedAdjacency &&
        cells[index - 1]!.row === cell.row && cell.col === cells[index - 1]!.col + 1
      const newSegments = state.segments + (adjacent ? 0 : 1)
      if (!allowSplit && newSegments > 1) continue
      const mismatch = regionMatches(preferences.region, cell, board) ? 0 : 1
      const dist = nearId ? cellDistance(board, cell.id, nearId) : 0
      const newMask = maskEnabled ? (mask | cellMask) : 0
      putWith(keyOf(j + 1, 1, newMask), {
        segments: newSegments,
        overlap: state.overlap + (anchors.has(cell.id) ? 1 : 0),
        regionMismatch: state.regionMismatch + mismatch,
        distance: state.distance + dist,
        nearCount: state.nearCount + nearHit,
        indices: [...state.indices, index],
      })
    }
    states = next
    if (states.size > maxStates) maxStates = states.size
  }
  solverStatsState.maxStates = Math.max(solverStatsState.maxStates, maxStates)
  if (maskEnabled) solverStatsState.maskedStates = Math.max(solverStatsState.maskedStates, maxStates)
  else solverStatsState.baselineStates = Math.max(solverStatsState.baselineStates, maxStates)
  let best: CostState | null = null
  let bestMask = 0
  for (const [key, candidate] of states) {
    const [j, , mask] = parseKey(key)
    if (j !== k) continue
    if (maskEnabled && power?.mode === 'hard') {
      if (Math.min(required, popcount2(mask)) < required) continue
    }
    const orderInfo = powerOrder && maskEnabled
      ? { order: powerOrder, required, maskA: mask, maskB: bestMask }
      : undefined
    if (!best || compareCost(candidate, best, preferences.goalPriority, orderInfo) < 0) {
      best = candidate
      bestMask = mask
    }
  }
  if (!best) return null
  return makePlan(input, best.indices.map((index) => ids[index]!), preferences.region, nearId)
}

function bestGroupPlan(
  input: SolveInput,
  pool: ReadonlyArray<string>,
  allowSplit: boolean,
  powerOrder?: 'power' | 'connect-first',
): SolvedPlan | null {
  return bestGroupPlanFromPool(input, pool, allowSplit, powerOrder)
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

function solveGroupPower(
  input: SolveInput,
  ids: ReadonlyArray<string>,
  hardRegion: boolean,
  regionPool: ReadonlyArray<string>,
): SolveResult | null {
  const power = input.power
  if (!power || power.requireCount <= 0) return null
  const { board, preferences, need } = input
  const empty = { planA: null, planB: null }
  const wait = (reason: SolveWaitReason, gap = 0): SolveResult => ({
    kind: 'wait', primary: null, backup: null, ...empty, waitReason: reason, gap, regionRelaxed: false,
  })
  const plans = (primary: SolvedPlan, backup: SolvedPlan | null, regionRelaxed: boolean): SolveResult => ({
    kind: 'plans', primary,
    backup: backup && primary.segmentCount === 1 && backup.segmentCount === 1 && backup.signature !== primary.signature ? backup : null,
    ...empty, waitReason: null, gap: 0, regionRelaxed,
  })
  const askSplit = (plan: SolvedPlan, regionRelaxed = false): SolveResult => ({
    kind: 'ask_split', primary: plan, backup: null, ...empty, waitReason: 'NEED_SPLIT_CONSENT', gap: 0, regionRelaxed,
  })
  const compare = (kind: CompareKind, planA: SolvedPlan, planB: SolvedPlan): SolveResult => ({
    kind: 'compare', primary: null, backup: null, planA, planB,
    waitReason: 'REGION_CONFLICT', gap: 0, regionRelaxed: false, compareKind: kind,
  })
  const matchedOf = (plan: SolvedPlan) => plan.powerMatched
  const solvePool = (pool: ReadonlyArray<string>): { result: SolveResult | null; plan: SolvedPlan | null } => {
    if (preferences.allowSplit) {
      const powerPlan = bestGroupPlan(input, pool, true, 'power')
      if (!powerPlan) return { result: null, plan: null }
      if (power.mode === 'hard' && matchedOf(powerPlan) < power.requireCount) return { result: null, plan: null }
      return { result: null, plan: powerPlan }
    }
    const single = bestGroupPlan(input, pool, false, 'power')
    const split = preferences.splitForbidden ? null : bestGroupPlan(input, pool, true, 'power')
    if (single && power.mode === 'hard' && matchedOf(single) < power.requireCount) {
      // 连续方案不满足必须紧靠要求，但分段方案可能满足：仍需征得拆分同意。
      if (split && matchedOf(split) >= power.requireCount) return { result: askSplit(split), plan: null }
      return { result: null, plan: null }
    }
    if (split && matchedOf(split) >= 1 && (!single || (matchedOf(split) > matchedOf(single) && (power.mode === 'soft' || matchedOf(split) >= power.requireCount)))) {
      return { result: askSplit(split), plan: null }
    }
    if (single) return { result: null, plan: single }
    if (split) {
      if (power.mode === 'hard' && matchedOf(split) < power.requireCount) return { result: null, plan: null }
      return { result: askSplit(split), plan: null }
    }
    return { result: null, plan: null }
  }
  const finalize = (pool: ReadonlyArray<string>, plan: SolvedPlan, regionRelaxed: boolean): SolveResult => {
    if (preferences.allowSplit) {
      const connectPlan = bestGroupPlan(input, pool, true, 'connect-first')
      if (
        connectPlan &&
        connectPlan.signature !== plan.signature &&
        connectPlan.powerMatched >= 1 &&
        power.mode !== 'hard' &&
        (connectPlan.powerMatched !== plan.powerMatched || connectPlan.segmentCount !== plan.segmentCount)
      ) {
        return compare('power_vs_connect', plan, connectPlan)
      }
      let backup: SolvedPlan | null = null
      if (connectPlan && connectPlan.signature !== plan.signature && connectPlan.powerMatched === plan.powerMatched) backup = connectPlan
      return plans(plan, backup, regionRelaxed)
    }
    return plans(plan, null, regionRelaxed)
  }

  if (hardRegion) {
    const { result, plan } = solvePool(regionPool)
    if (result) return result
    if (plan) return finalize(regionPool, plan, false)
    return power.mode === 'hard' ? wait('HARD_POWER_EMPTY') : wait('NO_COMBINATION')
  }

  const hasRegion = preferences.region !== 'ANY'
  const regionCandidates = hasRegion ? ids.filter((id) => regionMatches(preferences.region, board.byId.get(id)!, board)) : ids
  if (hasRegion && regionCandidates.length >= need) {
    const regionTry = solvePool(regionCandidates)
    if (regionTry.result) return regionTry.result
    if (regionTry.plan) {
      const regionPlan = regionTry.plan
      if (!preferences.allowCrossRegion) {
        const allTry = solvePool(ids)
        if (allTry.plan && allTry.plan.powerMatched > regionPlan.powerMatched && allTry.plan.powerMatched >= 1) {
          return compare('power_vs_region', regionPlan, allTry.plan)
        }
      }
      return finalize(regionCandidates, regionPlan, false)
    }
  }
  if (hasRegion && !preferences.allowCrossRegion) {
    const allTry = solvePool(ids)
    if (allTry.result) return allTry.result
    if (allTry.plan) {
      return {
        kind: 'ask_cross_region', primary: null, backup: null, ...empty,
        waitReason: 'NEED_CROSS_REGION', gap: 0, regionRelaxed: false,
      }
    }
    return power.mode === 'hard' ? wait('HARD_POWER_EMPTY') : wait('NO_COMBINATION')
  }
  const allTry = solvePool(ids)
  if (allTry.result) return allTry.result
  if (allTry.plan) return finalize(ids, allTry.plan, hasRegion)
  return power.mode === 'hard' ? wait('HARD_POWER_EMPTY') : wait('NO_COMBINATION', 0)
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
  if (input.power && input.power.requireCount > 0) {
    const powered = solveGroupPower(input, ids, hardRegion, regionPool)
    if (powered) return powered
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
    const split = preferences.splitForbidden ? null : bestGroupPlan(input, pool, true)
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
  if (hasRegion && preferences.regionLevel === 'soft' && preferences.allowSplit && !preferences.allowCrossRegion && regionCandidates.length >= need) {
    // 软区域偏好下：本区可排但需要分段，而放宽区域后存在同排连续方案 → 同时给出两种取舍。
    const regionPlan = bestGroupPlan(input, regionCandidates, true)
    if (regionPlan && regionPlan.segmentCount > 1) {
      const anyPrefs = { ...preferences, region: 'ANY' as RegionPreference }
      const connectPlan = bestGroupPlan({ ...input, preferences: anyPrefs }, ids, false)
      const outside = connectPlan && connectPlan.cellIds.every((id) => !regionMatches(preferences.region, board.byId.get(id)!, board))
      if (connectPlan && outside && connectPlan.signature !== regionPlan.signature) {
        return {
          kind: 'compare', primary: null, backup: null,
          // ANY 仅用于搜索。比较卡与跨区预览仍须按用户原偏好标记区域。
          planA: regionPlan, planB: makePlan(input, connectPlan.cellIds, preferences.region),
          waitReason: 'REGION_CONFLICT', gap: 0, regionRelaxed: false,
          compareKind: 'region_vs_connect',
        }
      }
    }
  }
  if (hasRegion && regionCandidates.length > 0) {
    const { result, hasPlan } = attempt(regionCandidates)
    if (hasPlan && result.kind !== 'wait') {
      if (result.kind === 'plans' && result.primary) {
        const backup = result.backup ?? groupBackup(input, result.primary, regionCandidates, preferences.allowSplit) ??
          (preferences.allowCrossRegion ? groupBackup(input, result.primary, ids, preferences.allowSplit) : null)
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
    if (!preferences.allowSplit && !preferences.splitForbidden) {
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
  const started = Date.now()
  solverStatsState.solves += 1
  solverStatsState.runs += 1
  try {
    return input.need === 1 ? solveSingle(input) : solveGroup(input)
  } finally {
    solverStatsState.durationMs += Date.now() - started
  }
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
        nearCount: 0,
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
