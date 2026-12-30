import type { DisplayState, SeatPoint } from '@/modules/d/rules'

export type { DisplayState, SeatPoint }

export type RowZone = 'FRONT' | 'MIDDLE' | 'BACK'
export type ColZone = 'LEFT' | 'CENTER' | 'RIGHT'
export type ConcreteZoneId = `${RowZone}_${ColZone}`
export type ZoneId = 'ANY' | ConcreteZoneId
export type PlanKind = 'STRICT' | 'GAP' | 'SPLIT'
export type RelaxedKind = Exclude<PlanKind, 'STRICT'>

export const PLAN_KIND_ORDER: ReadonlyArray<PlanKind> = ['STRICT', 'GAP', 'SPLIT']
export const RELAXED_KINDS: ReadonlyArray<RelaxedKind> = ['GAP', 'SPLIT']
export const PLAN_KIND_LABELS: Record<PlanKind, string> = {
  STRICT: '同排三连座',
  GAP: '同排隔一席',
  SPLIT: '前后排 2+1',
}

export const GROUP_SIZE = 3 as const
export const STALE_AFTER_MS = 90_000

export const ROW_ZONES: ReadonlyArray<{ zone: RowZone; label: string }> = [
  { zone: 'FRONT', label: '前区' },
  { zone: 'MIDDLE', label: '中区' },
  { zone: 'BACK', label: '后区' },
]

export const COL_ZONES: ReadonlyArray<{ zone: ColZone; label: string }> = [
  { zone: 'LEFT', label: '左列' },
  { zone: 'CENTER', label: '中列' },
  { zone: 'RIGHT', label: '右列' },
]

export const ZONE_IDS: ReadonlyArray<ConcreteZoneId> = ROW_ZONES.flatMap(({ zone: row }) =>
  COL_ZONES.map(({ zone: col }) => `${row}_${col}` as ConcreteZoneId),
)

export const ALL_ZONE_IDS: ReadonlyArray<ZoneId> = ['ANY', ...ZONE_IDS]

export function isZoneId(value: unknown): value is ZoneId {
  return typeof value === 'string' && (ALL_ZONE_IDS as readonly string[]).includes(value)
}

export function zoneIdOf(rowZone: RowZone, colZone: ColZone): ConcreteZoneId {
  return `${rowZone}_${colZone}`
}

export function zoneLabel(zoneId: ZoneId): string {
  if (zoneId === 'ANY') return '不限区域'
  const [row, col] = zoneId.split('_') as [RowZone, ColZone]
  const rowLabel = ROW_ZONES.find(item => item.zone === row)?.label ?? row
  const colLabel = COL_ZONES.find(item => item.zone === col)?.label ?? col
  return `${rowLabel}·${colLabel}`
}

export interface TemplateCell {
  id: string
  row: number
  col: number
  x: number
  y: number
}

export interface LayoutTemplate {
  roomId: string
  layoutVersion: number
  source: string
  gridRows: number
  gridCols: number
  changeSummary?: string
  cells: TemplateCell[]
}

export interface BoundCell {
  cell: TemplateCell
  seatKey: string
  displayState: DisplayState
  restricted?: boolean
}

export interface AdjacentCells {
  horizontal: string[]
  vertical: string[]
}

export interface ZoneDefinition {
  id: ConcreteZoneId
  rowZone: RowZone
  colZone: ColZone
  label: string
  center: { row: number; col: number }
}

export interface ZoneModel {
  rowBands: Array<{ zone: RowZone; minRow: number; maxRow: number }>
  colBlocks: Array<{ zone: ColZone; minCol: number; maxCol: number }>
  colByColumn: Map<number, ColZone>
  definitions: Record<ConcreteZoneId, ZoneDefinition>
}

export interface PlanBoard {
  template: LayoutTemplate
  cells: BoundCell[]
  byId: Map<string, BoundCell>
  adjacency: Map<string, AdjacentCells>
  zones: ZoneModel
}

export type MappingErrorCode =
  | 'UNKNOWN_LAYOUT'
  | 'COUNT_MISMATCH'
  | 'DUPLICATE_COORDINATE'
  | 'COORDINATE_MISMATCH'
  | 'DUPLICATE_SEAT_KEY'
  | 'INVALID_SEAT'

export class LayoutMappingError extends Error {
  readonly code: MappingErrorCode

  constructor(code: MappingErrorCode, message: string) {
    super(message)
    this.name = 'LayoutMappingError'
    this.code = code
  }
}

export interface StrategyFeedback {
  accepted: number
  rejected: number
}

export type StrategyFeedbackMap = Record<RelaxedKind, StrategyFeedback>

export interface PreferenceMemory {
  version: 1
  preferredZone: ZoneId
  allowGap: boolean
  allowSplit: boolean
  remember: boolean
  feedback: StrategyFeedbackMap
  updatedAt: string | null
}

export interface SnapshotSeat {
  seatKey: string
  x: number
  y: number
  displayState: DisplayState
  restricted?: boolean
}

export interface SnapshotInput {
  layoutVersion: number
  seats: ReadonlyArray<SnapshotSeat | SeatPoint>
  latestCaptureTime: string | null
}

export interface InvalidInfo {
  type: 'PAUSED' | 'STREAM_LOST' | 'INFERENCE_FAILED' | 'STALE'
  since: string
}

export type PlanStatus = 'recommended' | 'accepted' | 'pending'
export type PlanOrigin = 'strict' | 'relaxed'

export interface PlanView {
  signature: string
  kind: PlanKind
  cellIds: string[]
  seatKeys: string[]
  skippedCellId?: string
  status: PlanStatus
  origin: PlanOrigin
  revision: number
  layoutVersion: number
  overlap: number
  retainedCellIds: string[]
  addedCellIds: string[]
  removedAnchorCellIds: string[]
  distance: number
  zoneId: ConcreteZoneId
  zoneText: string
  spansZones: boolean
  bias: number
  createdAt: number
  acceptedAt?: number
}

export interface PlanExplanation {
  title: string
  summary: string
  reasons: string[]
  compareNote?: string
  memoryNote?: string
}

export type SuspendReason = 'STREAM_LOST' | 'STALE' | 'LAYOUT_RELOAD'
export type EndedReason = 'ROOM_CLOSED' | 'CANCELLED'
export type TracePhase = 'PERCEIVE' | 'CHECK' | 'DECIDE' | 'ACT' | 'MEMORY'
