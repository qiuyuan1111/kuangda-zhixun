import { cellIdOf } from './layouts'
import {
  bruteForceCandidates,
  candidateSignatureSet,
  generateCandidates,
  type BruteForceCandidates,
} from './solver'
import { TEMPLATE_REPLAY_FIXTURE, TEMPLATE_V1 } from './templates'
import type { LayoutTemplate, PlanKind } from './types'

export type ScenarioCategory = 'STRICT' | 'GAP' | 'SPLIT' | 'NONE'
export type StageKey = 'S0' | 'S1' | 'S2' | 'S3_GAP' | 'S3_NONE'

export interface ScenarioStageDefinition {
  key: StageKey
  label: string
  free: ReadonlyArray<readonly [number, number]>
  restricted: ReadonlyArray<readonly [number, number]>
}

export const STAGE_DEFINITIONS: ReadonlyArray<ScenarioStageDefinition> = [
  {
    key: 'S0',
    label: 'S0 初选',
    free: [
      [2, 7],
      [2, 8],
      [2, 9],
      [6, 13],
      [6, 14],
      [6, 15],
    ],
    restricted: [],
  },
  {
    key: 'S1',
    label: 'S1 重排',
    free: [
      [2, 7],
      [2, 8],
      [6, 13],
      [6, 14],
      [6, 15],
      [7, 2],
    ],
    restricted: [],
  },
  {
    key: 'S2',
    label: 'S2 协商',
    free: [
      [2, 7],
      [2, 8],
      [6, 13],
      [6, 14],
      [6, 15],
      [7, 2],
      [7, 14],
    ],
    restricted: [[6, 15]],
  },
  {
    key: 'S3_GAP',
    label: 'S3-1 隔一席反例',
    free: [
      [2, 7],
      [2, 8],
      [6, 13],
      [6, 14],
      [6, 15],
      [6, 16],
      [7, 2],
    ],
    restricted: [[6, 15]],
  },
  {
    key: 'S3_NONE',
    label: 'S3-2 无解反例',
    free: [
      [2, 7],
      [2, 8],
      [6, 13],
      [6, 14],
      [6, 15],
      [7, 1],
      [7, 2],
    ],
    restricted: [[6, 15]],
  },
]

export const RELEASE_LOCK_CELL: readonly [number, number] = [6, 15]
export const RELEASE_EXPECTED: Record<ScenarioCategory, number> = {
  STRICT: 2,
  GAP: 2,
  SPLIT: 8,
  NONE: 92,
}

/**
 * R1 现场报修演示场景：复用 S1 的六个空闲位置并同时开放 (7,14)，七席均明确未受限。
 * 学生主动避开故障席 (6,15) 后，只剩保留两位同伴的前后排 2+1。
 */
export const R1_STAGE_DEFINITION: Pick<ScenarioStageDefinition, 'label' | 'free' | 'restricted'> = {
  label: 'R1 现场报修',
  free: [
    [2, 7],
    [2, 8],
    [6, 13],
    [6, 14],
    [6, 15],
    [7, 2],
    [7, 14],
  ],
  restricted: [],
}

export const R1_AVOID_CELL: readonly [number, number] = [6, 15]
export type RepairSpatialVariant = 'R1' | 'R1_AVOID' | 'R1_AVOID_GAP' | 'R1_AVOID_NONE'

export interface RepairVariantDefinition {
  variant: RepairSpatialVariant
  label: string
  free: ReadonlyArray<readonly [number, number]>
  avoided: ReadonlyArray<readonly [number, number]>
}

const R1_BASE_FREE: ReadonlyArray<readonly [number, number]> = [
  [2, 7],
  [2, 8],
  [6, 13],
  [6, 14],
  [6, 15],
  [7, 2],
  [7, 14],
]

export const REPAIR_VARIANTS: Record<RepairSpatialVariant, RepairVariantDefinition> = {
  R1: { variant: 'R1', label: 'R1 入座前', free: R1_BASE_FREE, avoided: [] },
  R1_AVOID: {
    variant: 'R1_AVOID',
    label: 'R1 避开 (6,15)',
    free: R1_BASE_FREE,
    avoided: [R1_AVOID_CELL],
  },
  R1_AVOID_GAP: {
    variant: 'R1_AVOID_GAP',
    label: 'R1 反例：新增 (6,16)',
    free: [
      [2, 7],
      [2, 8],
      [6, 13],
      [6, 14],
      [6, 15],
      [6, 16],
      [7, 2],
    ],
    avoided: [R1_AVOID_CELL],
  },
  R1_AVOID_NONE: {
    variant: 'R1_AVOID_NONE',
    label: 'R1 反例：新增 (7,1)',
    free: [
      [2, 7],
      [2, 8],
      [6, 13],
      [6, 14],
      [6, 15],
      [7, 1],
      [7, 2],
    ],
    avoided: [R1_AVOID_CELL],
  },
}

export function repairVariantEligible(
  template: LayoutTemplate,
  variant: RepairSpatialVariant,
): Set<string> {
  const definition = REPAIR_VARIANTS[variant]
  const free = idsFromCoords(template, definition.free)
  const avoided = idsFromCoords(template, definition.avoided)
  return new Set([...free].filter(id => !avoided.has(id)))
}

export interface CountTriple {
  strict: number
  gap: number
  split: number
}

export interface StageEvaluation {
  key: StageKey
  label: string
  freeSeats: number
  eligibleSeats: number
  lockedFreeSeats: number
  counts: CountTriple
  brute: CountTriple
  setsMatchBrute: boolean
  category: ScenarioCategory
}

export interface ReleaseScenario {
  cellId: string
  row: number
  col: number
  category: ScenarioCategory
  counts: CountTriple
  brute: CountTriple
  setsMatchBrute: boolean
}

export interface OfflineExperimentResult {
  templateSource: string
  layoutVersion: number
  capacity: number
  stages: Record<StageKey, StageEvaluation>
  releases: ReleaseScenario[]
  releaseTotals: Record<ScenarioCategory, number>
  allSingleCategory: boolean
  allBruteMatch: boolean
  matchesExpectedTotals: boolean
}

function idsFromCoords(
  template: LayoutTemplate,
  coords: ReadonlyArray<readonly [number, number]>,
): Set<string> {
  const existing = new Set(template.cells.map(cell => cell.id))
  const result = new Set<string>()
  for (const [row, col] of coords) {
    const id = cellIdOf(row, col)
    if (existing.has(id)) result.add(id)
  }
  return result
}

export function eligibleSetForStage(
  template: LayoutTemplate,
  stage: Pick<ScenarioStageDefinition, 'free' | 'restricted'>,
): { free: Set<string>; locked: Set<string>; eligible: Set<string> } {
  const free = idsFromCoords(template, stage.free)
  const locked = idsFromCoords(template, stage.restricted)
  const eligible = new Set([...free].filter(id => !locked.has(id)))
  return { free, locked, eligible }
}

function countsFromCandidateSets(sets: Record<PlanKind, Set<string>>): CountTriple {
  return { strict: sets.STRICT.size, gap: sets.GAP.size, split: sets.SPLIT.size }
}

function setsForTemplate(
  template: LayoutTemplate,
  eligible: ReadonlySet<string>,
): Record<PlanKind, Set<string>> {
  return {
    STRICT: candidateSignatureSet(generateCandidates(template, eligible, 'STRICT')),
    GAP: candidateSignatureSet(generateCandidates(template, eligible, 'GAP')),
    SPLIT: candidateSignatureSet(generateCandidates(template, eligible, 'SPLIT')),
  }
}

function bruteSets(brute: BruteForceCandidates): Record<PlanKind, Set<string>> {
  return {
    STRICT: candidateSignatureSet(brute.STRICT),
    GAP: candidateSignatureSet(brute.GAP),
    SPLIT: candidateSignatureSet(brute.SPLIT),
  }
}

function sameSets(a: Set<string>, b: Set<string>): boolean {
  if (a.size !== b.size) return false
  for (const item of a) if (!b.has(item)) return false
  return true
}

function evaluateEligible(
  template: LayoutTemplate,
  eligible: ReadonlySet<string>,
): {
  counts: CountTriple
  brute: CountTriple
  setsMatchBrute: boolean
  category: ScenarioCategory
} {
  const scan = setsForTemplate(template, eligible)
  const brute = bruteSets(bruteForceCandidates(template, eligible))
  const setsMatchBrute =
    sameSets(scan.STRICT, brute.STRICT) &&
    sameSets(scan.GAP, brute.GAP) &&
    sameSets(scan.SPLIT, brute.SPLIT)
  const counts = countsFromCandidateSets(scan)
  const category: ScenarioCategory =
    counts.strict > 0 ? 'STRICT' : counts.gap > 0 ? 'GAP' : counts.split > 0 ? 'SPLIT' : 'NONE'
  return { counts, brute: countsFromCandidateSets(brute), setsMatchBrute, category }
}

function evaluateStage(template: LayoutTemplate, stage: ScenarioStageDefinition): StageEvaluation {
  const { free, locked, eligible } = eligibleSetForStage(template, stage)
  const evaluated = evaluateEligible(template, eligible)
  return {
    key: stage.key,
    label: stage.label,
    freeSeats: free.size,
    eligibleSeats: eligible.size,
    lockedFreeSeats: [...locked].filter(id => free.has(id)).length,
    counts: evaluated.counts,
    brute: evaluated.brute,
    setsMatchBrute: evaluated.setsMatchBrute,
    category: evaluated.category,
  }
}

export function computeOfflineExperiment(template: LayoutTemplate): OfflineExperimentResult {
  const stages = Object.fromEntries(
    STAGE_DEFINITIONS.map(stage => [stage.key, evaluateStage(template, stage)]),
  ) as Record<StageKey, StageEvaluation>

  const s1 = STAGE_DEFINITIONS.find(stage => stage.key === 'S1')!
  const s1Free = idsFromCoords(template, s1.free)
  const lockId = cellIdOf(...RELEASE_LOCK_CELL)
  const baseline = new Set([...s1Free].filter(id => id !== lockId))
  const releaseCells = template.cells.filter(cell => !s1Free.has(cell.id))
  const releaseTotals: Record<ScenarioCategory, number> = { STRICT: 0, GAP: 0, SPLIT: 0, NONE: 0 }
  const releases: ReleaseScenario[] = []
  for (const cell of releaseCells) {
    const eligible = new Set([...baseline, cell.id])
    const evaluated = evaluateEligible(template, eligible)
    releaseTotals[evaluated.category] += 1
    releases.push({
      cellId: cell.id,
      row: cell.row,
      col: cell.col,
      category: evaluated.category,
      counts: evaluated.counts,
      brute: evaluated.brute,
      setsMatchBrute: evaluated.setsMatchBrute,
    })
  }
  const allSingleCategory = releases.every(item => {
    const present = [item.counts.strict > 0, item.counts.gap > 0, item.counts.split > 0].filter(
      Boolean,
    ).length
    return present <= 1
  })
  const allBruteMatch =
    Object.values(stages).every(stage => stage.setsMatchBrute) &&
    releases.every(item => item.setsMatchBrute)
  return {
    templateSource: template.source,
    layoutVersion: template.layoutVersion,
    capacity: template.cells.length,
    stages,
    releases,
    releaseTotals,
    allSingleCategory,
    allBruteMatch,
    matchesExpectedTotals: (Object.keys(RELEASE_EXPECTED) as ScenarioCategory[]).every(
      category => releaseTotals[category] === RELEASE_EXPECTED[category],
    ),
  }
}

export interface TemplateOverlap {
  capacityA: number
  capacityB: number
  sameRowColCells: number
  sameCoordinates: number
  interchangeable: boolean
}

export function compareTemplateGeometry(a: LayoutTemplate, b: LayoutTemplate): TemplateOverlap {
  const rcA = new Set(a.cells.map(cell => cell.id))
  const rcB = new Set(b.cells.map(cell => cell.id))
  const xyA = new Set(a.cells.map(cell => `${cell.x.toFixed(6)},${cell.y.toFixed(6)}`))
  const xyB = new Set(b.cells.map(cell => `${cell.x.toFixed(6)},${cell.y.toFixed(6)}`))
  const sameRowColCells = [...rcA].filter(id => rcB.has(id)).length
  const sameCoordinates = [...xyA].filter(key => xyB.has(key)).length
  return {
    capacityA: a.cells.length,
    capacityB: b.cells.length,
    sameRowColCells,
    sameCoordinates,
    interchangeable:
      a.cells.length === b.cells.length &&
      sameRowColCells === a.cells.length &&
      sameCoordinates === a.cells.length,
  }
}

let cachedDefaultExperiments: {
  primary: OfflineExperimentResult
  replay: OfflineExperimentResult
  overlap: TemplateOverlap
} | null = null

export function defaultOfflineExperiments() {
  if (!cachedDefaultExperiments) {
    cachedDefaultExperiments = {
      primary: computeOfflineExperiment(TEMPLATE_V1),
      replay: computeOfflineExperiment(TEMPLATE_REPLAY_FIXTURE),
      overlap: compareTemplateGeometry(TEMPLATE_V1, TEMPLATE_REPLAY_FIXTURE),
    }
  }
  return cachedDefaultExperiments
}
