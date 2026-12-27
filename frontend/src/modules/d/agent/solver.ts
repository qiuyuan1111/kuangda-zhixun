import {
  compareCellListsRowMajor,
  compareCellsRowMajor,
  distanceForCells,
  dominantZoneOf,
  uniqueZonesOf,
  zoneLabel,
} from './layouts'
import { strategyBias } from './memory'
import {
  GROUP_SIZE,
  PLAN_KIND_ORDER,
  type ConcreteZoneId,
  type LayoutTemplate,
  type PlanKind,
  type StrategyFeedbackMap,
  type TemplateCell,
  type ZoneId,
  type ZoneModel,
} from './types'

export interface RawPlanCandidate {
  signature: string
  kind: PlanKind
  cellIds: string[]
  cells: TemplateCell[]
  skippedCellId?: string
}

export interface RankedPlanCandidate extends RawPlanCandidate {
  overlap: number
  retainedCellIds: string[]
  addedCellIds: string[]
  removedAnchorCellIds: string[]
  distance: number
  zoneId: ConcreteZoneId
  zoneText: string
  spansZones: boolean
  bias: number
}

export type WaitReason =
  | 'ALL_REJECTED'
  | 'RELAXATION_DISABLED'
  | 'PENDING_CONFIRMATION'
  | 'NO_ELIGIBLE'
  | 'NO_COMBINATION'

export interface DecisionCounts {
  eligible: number
  pending: number
  strict: number
  gap: number
  split: number
  relaxedAllowed: number
  relaxedBlocked: number
}

export interface PlanDecision {
  outcome: 'STRICT' | 'RELAX' | 'WAIT'
  chosen: RankedPlanCandidate | null
  strictRanked: RankedPlanCandidate[]
  relaxedRanked: RankedPlanCandidate[]
  counts: DecisionCounts
  waitReason?: WaitReason
}

export interface DecisionInput {
  template: LayoutTemplate
  eligible: ReadonlySet<string>
  zones: ZoneModel
  preferenceZone: ZoneId
  allowGap: boolean
  allowSplit: boolean
  rejectedKinds: ReadonlySet<PlanKind>
  rejectedSignatures: ReadonlySet<string>
  anchorCellIds: ReadonlyArray<string> | null
  feedback: StrategyFeedbackMap
  pendingCount: number
}

export interface BruteForceCandidates {
  STRICT: RawPlanCandidate[]
  GAP: RawPlanCandidate[]
  SPLIT: RawPlanCandidate[]
}

function signatureOf(kind: PlanKind, cells: ReadonlyArray<TemplateCell>): string {
  return `${kind}:${cells.map(cell => cell.id).join('|')}`
}

function sortRowMajor(cells: ReadonlyArray<TemplateCell>): TemplateCell[] {
  return [...cells].sort(compareCellsRowMajor)
}

function rawCandidate(
  kind: PlanKind,
  cells: ReadonlyArray<TemplateCell>,
  skippedCellId?: string,
): RawPlanCandidate {
  const sorted = sortRowMajor(cells)
  return {
    signature: signatureOf(kind, sorted),
    kind,
    cellIds: sorted.map(cell => cell.id),
    cells: sorted,
    ...(skippedCellId ? { skippedCellId } : {}),
  }
}

function collectRows(template: LayoutTemplate): Map<number, TemplateCell[]> {
  const rows = new Map<number, TemplateCell[]>()
  for (const cell of template.cells) {
    const list = rows.get(cell.row)
    if (list) list.push(cell)
    else rows.set(cell.row, [cell])
  }
  for (const list of rows.values()) list.sort((a, b) => a.col - b.col)
  return rows
}

function rowsInRuns(rows: Map<number, TemplateCell[]>): TemplateCell[][] {
  const runs: TemplateCell[][] = []
  for (const ordered of rows.values()) {
    let run: TemplateCell[] = []
    for (const cell of ordered) {
      const prev = run[run.length - 1]
      if (prev && cell.col === prev.col + 1) run.push(cell)
      else {
        if (run.length > 0) runs.push(run)
        run = [cell]
      }
    }
    if (run.length > 0) runs.push(run)
  }
  return runs
}

/**
 * 局部扫描求解：每个座位/每一排只查固定形状，三人版为 O(n)。
 * 严格三连：同排连续 3 个真实座位；
 * 同排隔一席：同排连续 4 个真实座位中跳过中间一席；
 * 前后排 2+1：相邻两排、相邻两列组成的 2×2 方格中取任意 3 个角。
 */
export function generateCandidates(
  template: LayoutTemplate,
  eligible: ReadonlySet<string>,
  kind: PlanKind,
): RawPlanCandidate[] {
  const rows = collectRows(template)
  const out: RawPlanCandidate[] = []
  if (kind === 'STRICT') {
    for (const run of rowsInRuns(rows)) {
      for (let index = 0; index + GROUP_SIZE <= run.length; index += 1) {
        const window = run.slice(index, index + GROUP_SIZE)
        if (window.every(cell => eligible.has(cell.id))) out.push(rawCandidate('STRICT', window))
      }
    }
    return out
  }
  if (kind === 'GAP') {
    for (const run of rowsInRuns(rows)) {
      for (let index = 0; index + GROUP_SIZE + 1 <= run.length; index += 1) {
        const window = run.slice(index, index + GROUP_SIZE + 1)
        for (const skip of [1, 2]) {
          const selected = window.filter((_, position) => position !== skip)
          if (selected.every(cell => eligible.has(cell.id))) {
            out.push(rawCandidate('GAP', selected, window[skip]!.id))
          }
        }
      }
    }
    return out
  }
  const byId = new Map(template.cells.map(cell => [cell.id, cell]))
  const rowSet = new Set(rows.keys())
  for (let row = 1; row < template.gridRows; row += 1) {
    if (!rowSet.has(row) || !rowSet.has(row + 1)) continue
    for (let col = 1; col < template.gridCols; col += 1) {
      const corners = [
        byId.get(`${row}-${col}`),
        byId.get(`${row}-${col + 1}`),
        byId.get(`${row + 1}-${col}`),
        byId.get(`${row + 1}-${col + 1}`),
      ]
      for (let skipIndex = 0; skipIndex < 4; skipIndex += 1) {
        const selected = corners.filter((_, position) => position !== skipIndex)
        if (selected.every(cell => cell && eligible.has(cell.id))) {
          const skipped = corners[skipIndex]
          out.push(
            rawCandidate(
              'SPLIT',
              selected as TemplateCell[],
              skipped?.id ?? `${row + (skipIndex >= 2 ? 1 : 0)}-${col + (skipIndex % 2)}`,
            ),
          )
        }
      }
    }
  }
  return out
}

/** 仅用于小样本对照的全组合枚举（C(n,3) × 3 种形状）。 */
export function bruteForceCandidates(
  template: LayoutTemplate,
  eligible: ReadonlySet<string>,
): BruteForceCandidates {
  const cells = template.cells.filter(cell => eligible.has(cell.id)).sort(compareCellsRowMajor)
  const all = new Set(template.cells.map(cell => `${cell.row}-${cell.col}`))
  const result: BruteForceCandidates = { STRICT: [], GAP: [], SPLIT: [] }
  for (let i = 0; i < cells.length; i += 1) {
    for (let j = i + 1; j < cells.length; j += 1) {
      for (let k = j + 1; k < cells.length; k += 1) {
        const group = sortRowMajor([cells[i]!, cells[j]!, cells[k]!])
        const rows = new Set(group.map(cell => cell.row))
        const cols = new Set(group.map(cell => cell.col))
        if (rows.size === 1 && cols.size === 3) {
          const row = group[0]!.row
          const minCol = Math.min(...group.map(cell => cell.col))
          const maxCol = Math.max(...group.map(cell => cell.col))
          if (maxCol - minCol === 2) {
            result.STRICT.push(rawCandidate('STRICT', group))
          } else if (maxCol - minCol === 3) {
            const fourCols = [0, 1, 2, 3].map(offset => `${row}-${minCol + offset}`)
            if (fourCols.every(id => all.has(id))) {
              const selectedIds = new Set(group.map(cell => cell.id))
              const skippedId = fourCols.find(id => !selectedIds.has(id))!
              result.GAP.push(rawCandidate('GAP', group, skippedId))
            }
          }
        } else if (rows.size === 2 && cols.size === 2) {
          const rowValues = group.map(cell => cell.row)
          const colValues = group.map(cell => cell.col)
          const minRow = Math.min(...rowValues)
          const maxRow = Math.max(...rowValues)
          const minCol = Math.min(...colValues)
          const maxCol = Math.max(...colValues)
          // 只有相邻两排、相邻两列上的 3 个角才是 L 形 2+1；跨度更大的 2×2 点集不是连座。
          if (maxRow - minRow !== 1 || maxCol - minCol !== 1) continue
          const selectedIds = new Set(group.map(cell => cell.id))
          const corners = [
            `${minRow}-${minCol}`,
            `${minRow}-${minCol + 1}`,
            `${minRow + 1}-${minCol}`,
            `${minRow + 1}-${minCol + 1}`,
          ]
          const skippedId = corners.find(id => !selectedIds.has(id)) ?? corners[0]!
          result.SPLIT.push(rawCandidate('SPLIT', group, skippedId))
        }
      }
    }
  }
  return result
}

export function candidateSignatureSet(candidates: ReadonlyArray<RawPlanCandidate>): Set<string> {
  return new Set(candidates.map(candidate => candidate.signature))
}

function rankCandidate(
  candidate: RawPlanCandidate,
  input: DecisionInput,
  anchorSet: Set<string>,
): RankedPlanCandidate {
  const anchor = input.anchorCellIds ? [...input.anchorCellIds] : []
  const retainedCellIds = candidate.cellIds.filter(id => anchorSet.has(id))
  const addedCellIds = candidate.cellIds.filter(id => !anchorSet.has(id))
  const removedAnchorCellIds =
    anchorSet.size > 0 ? anchor.filter(id => !candidate.cellIds.includes(id)) : []
  const zones = uniqueZonesOf(candidate.cells, input.zones)
  const zoneId = dominantZoneOf(candidate.cells, input.zones)
  return {
    ...candidate,
    overlap: retainedCellIds.length,
    retainedCellIds,
    addedCellIds,
    removedAnchorCellIds,
    distance: distanceForCells(candidate.cells, input.preferenceZone, input.zones),
    zoneId,
    zoneText: zoneLabel(zoneId),
    spansZones: zones.length > 1,
    bias: candidate.kind === 'STRICT' ? 0 : strategyBias(candidate.kind, input.feedback),
  }
}

function compareStrict(a: RankedPlanCandidate, b: RankedPlanCandidate): number {
  if (b.overlap !== a.overlap) return b.overlap - a.overlap
  if (a.distance !== b.distance) return a.distance - b.distance
  return compareCellListsRowMajor(a.cells, b.cells)
}

function compareRelaxed(a: RankedPlanCandidate, b: RankedPlanCandidate): number {
  if (b.overlap !== a.overlap) return b.overlap - a.overlap
  if (a.distance !== b.distance) return a.distance - b.distance
  if (a.bias !== b.bias) return a.bias - b.bias
  const kindOrder = PLAN_KIND_ORDER.indexOf(a.kind) - PLAN_KIND_ORDER.indexOf(b.kind)
  if (kindOrder !== 0) return kindOrder
  return compareCellListsRowMajor(a.cells, b.cells)
}

export function decidePlan(input: DecisionInput): PlanDecision {
  const raw: Record<PlanKind, RawPlanCandidate[]> = {
    STRICT: generateCandidates(input.template, input.eligible, 'STRICT'),
    GAP: generateCandidates(input.template, input.eligible, 'GAP'),
    SPLIT: generateCandidates(input.template, input.eligible, 'SPLIT'),
  }
  const anchorSet = new Set(input.anchorCellIds ?? [])
  const strictRanked = raw.STRICT.map(candidate => rankCandidate(candidate, input, anchorSet)).sort(
    compareStrict,
  )

  const allowedRawRelaxed = [...raw.GAP, ...raw.SPLIT].filter(candidate => {
    if (candidate.kind === 'GAP') return input.allowGap
    if (candidate.kind === 'SPLIT') return input.allowSplit
    return false
  })
  const relaxedRanked = allowedRawRelaxed
    .filter(
      candidate =>
        !input.rejectedKinds.has(candidate.kind) &&
        !input.rejectedSignatures.has(candidate.signature),
    )
    .map(candidate => rankCandidate(candidate, input, anchorSet))
    .sort(compareRelaxed)

  const counts: DecisionCounts = {
    eligible: input.eligible.size,
    pending: input.pendingCount,
    strict: raw.STRICT.length,
    gap: raw.GAP.length,
    split: raw.SPLIT.length,
    relaxedAllowed: relaxedRanked.length,
    relaxedBlocked: raw.GAP.length + raw.SPLIT.length - relaxedRanked.length,
  }

  if (strictRanked.length > 0) {
    return { outcome: 'STRICT', chosen: strictRanked[0]!, strictRanked, relaxedRanked, counts }
  }
  if (relaxedRanked.length > 0) {
    return { outcome: 'RELAX', chosen: relaxedRanked[0]!, strictRanked, relaxedRanked, counts }
  }

  const rawRelaxedCount = counts.gap + counts.split
  let waitReason: WaitReason
  if (rawRelaxedCount > 0) {
    waitReason = allowedRawRelaxed.length > 0 ? 'ALL_REJECTED' : 'RELAXATION_DISABLED'
  } else if (counts.eligible === 0) {
    waitReason = counts.pending > 0 ? 'PENDING_CONFIRMATION' : 'NO_ELIGIBLE'
  } else if (counts.pending > 0) {
    waitReason = 'PENDING_CONFIRMATION'
  } else {
    waitReason = 'NO_COMBINATION'
  }
  return { outcome: 'WAIT', chosen: null, strictRanked, relaxedRanked, counts, waitReason }
}

export function solverCounts(
  template: LayoutTemplate,
  eligible: ReadonlySet<string>,
): { strict: number; gap: number; split: number } {
  return {
    strict: generateCandidates(template, eligible, 'STRICT').length,
    gap: generateCandidates(template, eligible, 'GAP').length,
    split: generateCandidates(template, eligible, 'SPLIT').length,
  }
}

export function bruteForceCounts(
  template: LayoutTemplate,
  eligible: ReadonlySet<string>,
): { strict: number; gap: number; split: number } {
  const brute = bruteForceCandidates(template, eligible)
  return { strict: brute.STRICT.length, gap: brute.GAP.length, split: brute.SPLIT.length }
}
