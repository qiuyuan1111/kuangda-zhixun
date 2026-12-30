import { STAGE_DEFINITIONS, type StageKey } from '../experiments'
import { cellIdOf } from '../layouts'
import type { LayoutTemplate, SnapshotInput, SnapshotSeat } from '../types'
import type { DisplayState } from '@/modules/d/rules'

export const NOW = Date.parse('2026-12-28T02:00:00.000Z')

export function iso(ms: number): string {
  return new Date(ms).toISOString()
}

export interface SeatPatch {
  displayState?: DisplayState
  /** null 表示省略 restricted 字段，即限制待核。 */
  restricted?: boolean | null
}

export interface BuildOptions {
  stage?: StageKey
  free?: ReadonlyArray<readonly [number, number]>
  restricted?: ReadonlyArray<readonly [number, number]>
  captureAt?: number | null
  latestCaptureTime?: string | null
  page?: string
  keys?: Record<string, string>
  patch?: Record<string, SeatPatch>
}

export interface BuiltSnapshot {
  input: SnapshotInput
  keys: Record<string, string>
}

export function stageSeatOptions(stage: StageKey): Pick<BuildOptions, 'free' | 'restricted'> {
  const definition = STAGE_DEFINITIONS.find(item => item.key === stage)!
  return { free: definition.free, restricted: definition.restricted }
}

export function buildSnapshot(template: LayoutTemplate, options: BuildOptions = {}): BuiltSnapshot {
  const stage = options.stage ? stageSeatOptions(options.stage) : null
  const free = options.free ?? stage?.free ?? []
  const restricted = options.restricted ?? stage?.restricted ?? []
  const freeIds = new Set(free.map(([row, col]) => cellIdOf(row, col)))
  const restrictedIds = new Set(restricted.map(([row, col]) => cellIdOf(row, col)))
  const keys: Record<string, string> = { ...(options.keys ?? {}) }
  const page = options.page ?? 'p1'
  const seats: SnapshotSeat[] = template.cells.map((cell, index) => {
    const seatKey = keys[cell.id] ?? `k_${page}_${String(index).padStart(3, '0')}`
    keys[cell.id] = seatKey
    const baseState: DisplayState = freeIds.has(cell.id) ? 'FREE' : 'OCCUPIED'
    let displayState: DisplayState = baseState
    let restrictedValue: boolean | undefined = restrictedIds.has(cell.id) ? true : false
    const patch = options.patch?.[cell.id]
    if (patch) {
      if (patch.displayState) displayState = patch.displayState
      if (patch.restricted === null) restrictedValue = undefined
      else if (typeof patch.restricted === 'boolean') restrictedValue = patch.restricted
    }
    return {
      seatKey,
      x: cell.x,
      y: cell.y,
      displayState,
      ...(restrictedValue === undefined ? {} : { restricted: restrictedValue }),
    }
  })
  let latestCaptureTime: string | null
  if (Object.prototype.hasOwnProperty.call(options, 'latestCaptureTime')) {
    latestCaptureTime = options.latestCaptureTime ?? null
  } else {
    const captureAt = options.captureAt === undefined ? NOW : options.captureAt
    latestCaptureTime = captureAt === null ? null : iso(captureAt)
  }
  return {
    input: { layoutVersion: template.layoutVersion, seats, latestCaptureTime },
    keys,
  }
}

export function stageSnapshot(
  template: LayoutTemplate,
  stage: StageKey,
  extra: BuildOptions = {},
): BuiltSnapshot {
  return buildSnapshot(template, { ...stageSeatOptions(stage), ...extra })
}
