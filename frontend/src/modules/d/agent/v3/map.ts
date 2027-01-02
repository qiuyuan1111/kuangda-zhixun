import { bindSnapshot, LayoutMappingError, zoneOfCell } from '../layouts'
import {
  COL_ZONES,
  ROW_ZONES,
  ZONE_IDS,
  zoneIdOf,
  zoneLabel,
  type ColZone,
  type ConcreteZoneId,
  type LayoutTemplate,
  type RowZone,
  type ZoneModel,
} from '../types'
import type { GuideBoard, GuideSeat, GuideSnapshotInput, NeighborInfo, NeighborState, RegionPreference } from './types'

function round6(value: number): number {
  return Math.round(value * 1_000_000) / 1_000_000
}

function validSeats(input: GuideSnapshotInput): GuideSeat[] {
  if (!Array.isArray(input.seats)) throw new Error('座位数据格式无效')
  const keys = new Set<string>()
  const coords = new Set<string>()
  const seats: GuideSeat[] = []
  for (const raw of input.seats) {
    if (!raw || typeof raw.seatKey !== 'string' || !raw.seatKey.trim()) {
      throw new Error('座位临时键缺失，无法完成定位')
    }
    if (typeof raw.x !== 'number' || !Number.isFinite(raw.x) || typeof raw.y !== 'number' || !Number.isFinite(raw.y)) {
      throw new Error('座位坐标无效，无法完成定位')
    }
    const x = round6(raw.x)
    const y = round6(raw.y)
    const coord = `${x.toFixed(6)}|${y.toFixed(6)}`
    if (keys.has(raw.seatKey)) throw new Error('座位临时键重复，已停止自动选座')
    if (coords.has(coord)) throw new Error('座位坐标重复，已停止自动选座')
    keys.add(raw.seatKey)
    coords.add(coord)
    seats.push({
      id: '',
      seatKey: raw.seatKey,
      row: 0,
      col: 0,
      x,
      y,
      displayState: raw.displayState,
      restricted: raw.restricted,
    })
  }
  return seats
}

function splitBlocks(values: number[], count: number): Array<{ index: number; min: number; max: number }> {
  const out: Array<{ index: number; min: number; max: number }> = []
  for (let i = 0; i < count; i += 1) {
    const start = Math.floor((i * values.length) / count)
    const end = Math.floor(((i + 1) * values.length) / count) - 1
    if (end >= start && values[start] !== undefined) out.push({ index: i, min: values[start]!, max: values[end]! })
  }
  return out
}

function syntheticZoneModel(seats: GuideSeat[]): { zones: ZoneModel; rows: number; cols: number } {
  if (seats.length === 0) {
    const zones: ZoneModel = { rowBands: [], colBlocks: [], colByColumn: new Map(), definitions: {} as ZoneModel['definitions'] }
    return { zones, rows: 0, cols: 0 }
  }
  const uniqueX = [...new Set(seats.map((seat) => seat.x))].sort((a, b) => a - b)
  const uniqueY = [...new Set(seats.map((seat) => seat.y))].sort((a, b) => a - b)
  const colIndex = new Map(uniqueX.map((x, index) => [x, index + 1]))
  const rowIndex = new Map(uniqueY.map((y, index) => [y, index + 1]))
  for (const seat of seats) {
    seat.row = rowIndex.get(seat.y) ?? 1
    seat.col = colIndex.get(seat.x) ?? 1
  }
  const rowClasses: RowZone[] = ['FRONT', 'MIDDLE', 'BACK']
  const colClasses: ColZone[] = ['LEFT', 'CENTER', 'RIGHT']
  const rowBlocks = splitBlocks(uniqueY.map((_, index) => index + 1), Math.min(3, uniqueY.length))
  const colBlocksRaw = splitBlocks(uniqueX.map((_, index) => index + 1), Math.min(3, uniqueX.length))
  const rowBands = rowBlocks.map((block) => ({
    zone: rowClasses[Math.min(2, Math.floor((block.index * 3) / rowBlocks.length))]!,
    minRow: block.min,
    maxRow: block.max,
  }))
  const colBlocks = colBlocksRaw.map((block) => ({
    zone: colClasses[Math.min(2, Math.floor((block.index * 3) / colBlocksRaw.length))]!,
    minCol: block.min,
    maxCol: block.max,
  }))
  const colByColumn = new Map<number, ColZone>()
  for (const block of colBlocks) {
    for (let col = block.minCol; col <= block.maxCol; col += 1) colByColumn.set(col, block.zone)
  }
  const definitions = {} as ZoneModel['definitions']
  for (const { zone: rowZone } of ROW_ZONES) {
    const band = rowBands.find((item) => item.zone === rowZone)
    const rowCenter = band ? (band.minRow + band.maxRow) / 2 : (uniqueY.length + 1) / 2
    for (const { zone: colZone } of COL_ZONES) {
      const block = colBlocks.find((item) => item.zone === colZone)
      const colCenter = block ? (block.minCol + block.maxCol) / 2 : (uniqueX.length + 1) / 2
      const id = zoneIdOf(rowZone, colZone)
      definitions[id] = { id, rowZone, colZone, label: zoneLabel(id), center: { row: rowCenter, col: colCenter } }
    }
  }
  return {
    zones: { rowBands, colBlocks, colByColumn, definitions },
    rows: uniqueY.length,
    cols: uniqueX.length,
  }
}

export function bindGuideBoard(roomId: string, input: GuideSnapshotInput, templates: ReadonlyArray<LayoutTemplate>): GuideBoard {
  const hasTemplate = templates.some(
    (item) => item.roomId === roomId && item.layoutVersion === input.layoutVersion,
  )
  if (hasTemplate) {
    try {
      const bound = bindSnapshot(templates, roomId, input.layoutVersion, input.seats)
      const cells: GuideSeat[] = bound.cells.map((item) => ({
        id: item.cell.id,
        seatKey: item.seatKey,
        row: item.cell.row,
        col: item.cell.col,
        x: item.cell.x,
        y: item.cell.y,
        displayState: item.displayState,
        restricted: item.restricted,
      }))
      const byId = new Map(cells.map((cell) => [cell.id, cell]))
      const adjacency = new Map<string, { left?: string; right?: string }>()
      for (const cell of cells) {
        const left = byId.get(`${cell.row}-${cell.col - 1}`)
        const right = byId.get(`${cell.row}-${cell.col + 1}`)
        adjacency.set(cell.id, { ...(left ? { left: left.id } : {}), ...(right ? { right: right.id } : {}) })
      }
      return {
        roomId,
        layoutVersion: input.layoutVersion,
        trustedAdjacency: true,
        templateSource: bound.template.source,
        cells,
        byId,
        bySeatKey: new Map(cells.map((cell) => [cell.seatKey, cell])),
        adjacency,
        zones: bound.zones,
        gridRows: bound.template.gridRows,
        gridCols: bound.template.gridCols,
        capabilityText: `已核对 ${roomId} v${input.layoutVersion} 几何与邻接模板`,
      }
    } catch (error) {
      // 合法的新坐标集（未校准模板）降级为普通坐标地图；重复键/坐标、非法输入仍必须拒绝。
      const legalUncalibrated = error instanceof LayoutMappingError &&
        ['COUNT_MISMATCH', 'COORDINATE_MISMATCH', 'UNKNOWN_LAYOUT'].includes(error.code)
      if (!legalUncalibrated) throw error
    }
  }
  const cells = validSeats(input)
  const { zones, rows, cols } = syntheticZoneModel(cells)
  for (const cell of cells) {
    cell.id = `xy:${cell.x.toFixed(6)}:${cell.y.toFixed(6)}`
  }
  const byId = new Map(cells.map((cell) => [cell.id, cell]))
  const adjacency = new Map<string, { left?: string; right?: string }>()
  for (const cell of cells) adjacency.set(cell.id, {})
  cells.sort((a, b) => a.row - b.row || a.col - b.col)
  return {
    roomId,
    layoutVersion: input.layoutVersion,
    trustedAdjacency: false,
    templateSource: null,
    cells,
    byId,
    bySeatKey: new Map(cells.map((cell) => [cell.seatKey, cell])),
    adjacency,
    zones,
    gridRows: rows,
    gridCols: cols,
    capabilityText: hasTemplate
      ? `普通坐标地图（${roomId} v${input.layoutVersion} 未匹配已校准模板）：可单人选座、避开和换座；暂不能确认相邻连座`
      : '普通坐标地图：可单人选座、避开和换座；暂不能确认相邻连座',
  }
}

export function isSelectable(cell: Pick<GuideSeat, 'displayState' | 'restricted'>): boolean {
  return cell.displayState === 'FREE' && cell.restricted === false
}

export function classifyNeighbor(cell: GuideSeat | undefined): NeighborState {
  if (!cell) return 'none'
  if (cell.displayState === 'OCCUPIED') return 'person'
  if (cell.displayState === 'RESERVED_BY_ITEM') return 'item'
  if (cell.displayState === 'FREE') {
    if (cell.restricted === false) return 'free'
    if (cell.restricted === true) return 'restricted'
    return 'unknown'
  }
  return 'unknown'
}

function stateText(state: NeighborState): string {
  switch (state) {
    case 'free': return '空闲'
    case 'person': return '有人'
    case 'item': return '有物品'
    case 'restricted': return '被暂停推荐'
    case 'unknown': return '状态待确认'
    default: return '无邻座'
  }
}

export function neighborInfo(board: GuideBoard, cellId: string): NeighborInfo {
  if (!board.trustedAdjacency) {
    return {
      left: 'none',
      right: 'none',
      sideCount: 0,
      bothEmpty: false,
      summary: '缺少可信邻接模板，暂不能判断邻座',
    }
  }
  const adjacent = board.adjacency.get(cellId) ?? {}
  const leftCell = adjacent.left ? board.byId.get(adjacent.left) : undefined
  const rightCell = adjacent.right ? board.byId.get(adjacent.right) : undefined
  const left = classifyNeighbor(leftCell)
  const right = classifyNeighbor(rightCell)
  const sideCount = (left !== 'none' ? 1 : 0) + (right !== 'none' ? 1 : 0)
  const bothEmpty = sideCount === 2 && left === 'free' && right === 'free'
  let summary: string
  if (sideCount === 0) summary = '两侧均无邻座'
  else if (sideCount === 1) {
    const only = left !== 'none' ? left : right
    summary = `只有一侧邻座且${stateText(only)}`
  } else if (bothEmpty) summary = '左右两侧邻座均空闲'
  else {
    const parts = [left, right].filter((item) => item !== 'free').map(stateText)
    summary = parts.length === 2 && left !== right
      ? `左侧邻座${stateText(left)}、右侧邻座${stateText(right)}`
      : `邻座${[...new Set(parts)].join('或')}`
  }
  return { left, right, sideCount, bothEmpty, summary }
}

export function regionLabel(region: RegionPreference): string {
  switch (region) {
    case 'ANY': return '不限区域'
    case 'LEFT': return '左侧'
    case 'CENTER': return '中间列'
    case 'RIGHT': return '右侧'
    case 'FRONT': return '前排'
    case 'MIDDLE': return '中间排'
    case 'BACK': return '后排'
    default: return zoneLabel(region)
  }
}

export function friendlyRegion(region: RegionPreference): string {
  if (region === 'RIGHT') return '右侧'
  if (region === 'LEFT') return '左侧'
  if (region === 'FRONT') return '前排'
  if (region === 'BACK') return '后排'
  if (region === 'CENTER') return '中间列'
  if (region === 'MIDDLE') return '中间排'
  if (region === 'ANY') return '全图'
  if (region === 'BACK_LEFT') return '左后方'
  if (region === 'BACK_RIGHT') return '右后方'
  if (region === 'FRONT_LEFT') return '左前方'
  if (region === 'FRONT_RIGHT') return '右前方'
  return regionLabel(region)
}

export function regionMatches(region: RegionPreference, cell: Pick<GuideSeat, 'row' | 'col'>, board: GuideBoard): boolean {
  if (region === 'ANY') return true
  const zone = zoneOfCell(board.zones, cell)
  if (!zone) return false
  const line = zone.split('_') as [RowZone, ColZone]
  if (region === 'LEFT' || region === 'CENTER' || region === 'RIGHT') return line[1] === region
  if (region === 'FRONT' || region === 'MIDDLE' || region === 'BACK') return line[0] === region
  return zone === region
}

export function cellZoneText(board: GuideBoard, cell: Pick<GuideSeat, 'row' | 'col'>): string {
  const zone = zoneOfCell(board.zones, cell)
  return zone ? zoneLabel(zone) : '当前区域'
}

export function cellDominantRegion(board: GuideBoard, cellIds: ReadonlyArray<string>): RegionPreference {
  const counts = new Map<ConcreteZoneId, number>()
  for (const id of cellIds) {
    const cell = board.byId.get(id)
    if (!cell) continue
    const zone = zoneOfCell(board.zones, cell)
    if (!zone) continue
    counts.set(zone, (counts.get(zone) ?? 0) + 1)
  }
  let best: ConcreteZoneId | null = null
  let bestCount = 0
  for (const zone of ZONE_IDS) {
    const count = counts.get(zone) ?? 0
    if (count > bestCount) {
      best = zone
      bestCount = count
    }
  }
  return best ?? 'ANY'
}

export function planRegionText(board: GuideBoard, cellIds: ReadonlyArray<string>): string {
  const labels: string[] = []
  const seen = new Set<string>()
  for (const id of cellIds) {
    const cell = board.byId.get(id)
    if (!cell) continue
    const zone = zoneOfCell(board.zones, cell)
    const label = zone ? zoneLabel(zone) : '当前区域'
    if (!seen.has(label)) {
      seen.add(label)
      labels.push(label)
    }
  }
  return labels.join('、') || '当前区域'
}

export function cellDistance(board: GuideBoard, a: string, b: string): number {
  const ca = board.byId.get(a)
  const cb = board.byId.get(b)
  if (!ca || !cb) return 0
  return Math.abs(ca.row - cb.row) + Math.abs(ca.col - cb.col)
}
