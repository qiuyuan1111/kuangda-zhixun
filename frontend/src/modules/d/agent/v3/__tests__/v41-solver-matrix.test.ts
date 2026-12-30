import { describe, expect, it } from 'vitest'
import { SeatGuideAgent } from '../agent'
import { TEMPLATE_V1 } from '../../templates'
import { resetSolverStats, getSolverStats } from '../solver'
import { NOW } from '../../__tests__/helpers'
import type { GuideSnapshotInput } from '../types'

const G8_IDS = ['2-1', '2-2', '2-3', '2-4', '2-13', '2-14', '3-13', '3-14']
const POWER_COLS = [6, 7, 8, 9, 10, 11]

function snapshotFromIds(freeIds: ReadonlySet<string>, now = NOW): GuideSnapshotInput {
  return {
    layoutVersion: 1,
    latestCaptureTime: new Date(now).toISOString(),
    seats: TEMPLATE_V1.cells.map((cell) => ({
      seatKey: `test_${cell.id}`,
      x: cell.x,
      y: cell.y,
      displayState: freeIds.has(cell.id) ? 'FREE' as const : 'OCCUPIED' as const,
      restricted: false,
    })),
  }
}

function newAgent(now = NOW): SeatGuideAgent {
  return new SeatGuideAgent({
    roomId: 'B2-B204',
    date: '2026-12-28',
    slot: 'S3',
    now: () => now,
  })
}

function byGeometry(ids: ReadonlyArray<string>, n: number): boolean {
  const set = new Set(ids)
  const right = ids.filter((id) => Number(id.split('-')[1]!) >= 13)
  const consecutiveRight = n === 2 && [2, 3].some((row) => set.has(`${row}-13`) && set.has(`${row}-14`))
  const consecutiveLeft = Array.from({ length: 5 - n }, (_, index) => index + 1)
    .some((offset) => Array.from({ length: n }, (_, j) => `2-${offset + j}`).every((id) => set.has(id)))
  return right.length >= n && !consecutiveRight && consecutiveLeft
}

describe('固定输入对照：G8 每版 768 组（2/3/4 人，软右侧）', () => {
  it('48 个“右侧需分排且左侧可连座”样本都在同一任务一次求解中给出两案并可分别选择', () => {
    resetSolverStats()
    const summary: Array<{ n: number; trade: number; visible: number; validActions: number }> = []
    const failures: string[] = []
    for (let n = 2; n <= 4; n += 1) {
      let trade = 0
      let visible = 0
      let validActions = 0
      for (let mask = 0; mask < 256; mask += 1) {
        const freeIds = new Set(G8_IDS.filter((_, index) => (mask & (1 << index)) !== 0))
        const expected = byGeometry([...freeIds], n)
        if (expected) trade += 1
        const agent = newAgent()
        agent.onSnapshot(snapshotFromIds(freeIds), NOW)
        agent.setGroupSize(n, NOW)
        agent.setRegion('RIGHT', 'soft', NOW)
        const view = agent.getView()
        const a = view.comparison?.plans.find((plan) => plan.role === 'A')
        const b = view.comparison?.plans.find((plan) => plan.role === 'B')
        const available = new Set(freeIds)
        const validPlan = (plan: typeof a) => Boolean(
          plan && plan.cellIds.length === n && new Set(plan.cellIds).size === n &&
          plan.cellIds.every((id) => available.has(id)),
        )
        const seen = Boolean(
          expected && view.state === 'COMPARING' && view.comparison?.kind === 'region_vs_connect' &&
          validPlan(a) && validPlan(b) &&
          a!.segmentCount > 1 && a!.cellIds.every((id) => Number(id.split('-')[1]!) >= 13) &&
          b!.segmentCount === 1 && b!.cellIds.every((id) => Number(id.split('-')[1]!) <= 4) &&
          a!.signature !== b!.signature &&
          view.question?.some((item) => item.id === 'choose_a') &&
          view.question?.some((item) => item.id === 'choose_b'),
        )
        if (seen) visible += 1
        if (expected && seen) {
          // 分别验证两个操作来自同一份视图：A 直接采用，B 仅先预览，确认跨区后才采用。
          const adoptA = agent.answerQuestion('choose_a', view.comparison!.revision, NOW)
          const agentB = newAgent()
          agentB.onSnapshot(snapshotFromIds(freeIds), NOW)
          agentB.setGroupSize(n, NOW)
          agentB.setRegion('RIGHT', 'soft', NOW)
          const viewB = agentB.getView()
          const chooseB = agentB.answerQuestion('choose_b', viewB.comparison!.revision, NOW)
          const previewOnly = agentB.getView()
          const adoptB = agentB.applyWhatIf(true, NOW)
          const finalB = agentB.getView()
          if (
            adoptA.ok && agent.getView().adopted?.cellIds.join('|') === a!.cellIds.join('|') &&
            chooseB.ok && previewOnly.adopted === null && previewOnly.whatIf?.active === true &&
            adoptB.ok && finalB.adopted?.cellIds.join('|') === b!.cellIds.join('|')
          ) validActions += 1
          else failures.push(`n=${n} mask=${mask}`)
        }
      }
      summary.push({ n, trade, visible, validActions })
    }
    const totals = summary.reduce((acc, item) => ({
      trade: acc.trade + item.trade,
      visible: acc.visible + item.visible,
      validActions: acc.validActions + item.validActions,
    }), { trade: 0, visible: 0, validActions: 0 })
    expect(summary.map((item) => [item.n, item.trade, item.visible, item.validActions])).toEqual([
      [2, 32, 32, 32],
      [3, 15, 15, 15],
      [4, 1, 1, 1],
    ])
    expect(totals.visible).toBe(48)
    expect(failures).toEqual([])
    expect(getSolverStats().solves).toBeGreaterThanOrEqual(768)
  }, 60_000)
})

function subsets<T>(items: ReadonlyArray<T>, size: number): T[][] {
  const out: T[][] = []
  const visit = (start: number, chosen: T[]) => {
    if (chosen.length === size) {
      out.push([...chosen])
      return
    }
    for (let i = start; i < items.length; i += 1) {
      chosen.push(items[i]!)
      visit(i + 1, chosen)
      chosen.pop()
    }
  }
  visit(0, [])
  return out
}

function expectedPowerClass(freeCols: ReadonlyArray<number>, k: number, q: number): 'cont' | 'split' | 'none' {
  let direct = false
  let any = false
  for (const subset of subsets(freeCols, k)) {
    const min = Math.min(...subset)
    const max = Math.max(...subset)
    const matched = (subset.includes(6) ? 1 : 0) + (subset.includes(11) ? 1 : 0)
    if (matched >= q) {
      any = true
      if (max - min + 1 === k) direct = true
    }
  }
  return direct ? 'cont' : any ? 'split' : 'none'
}

describe('固定输入对照：320 组靠近插座求解（第9排中间区 6 席）', () => {
  it('必须连续与允许分段两种设置下，320 组全部匹配几何预期，近邻不能冒充紧靠', () => {
    resetSolverStats()
    const pairs: Array<[number, number]> = [[1, 1], [2, 1], [4, 1], [4, 2], [6, 2]]
    const expectedTotals: Record<string, { cont: number; split: number; none: number; matched: number }> = {}
    const mismatches: string[] = []
    let totalChecks = 0
    let totalMatched = 0
    for (const [k, q] of pairs) {
      const counts = { cont: 0, split: 0, none: 0, matched: 0 }
      for (let mask = 0; mask < 64; mask += 1) {
        const freeCols = POWER_COLS.filter((_, index) => (mask & (1 << index)) !== 0)
        const expected = expectedPowerClass(freeCols, k, q)
        counts[expected] += 1
        const freeIds = new Set(freeCols.map((col) => `9-${col}`))
        for (const allowSplit of [true, false]) {
          totalChecks += 1
          const agent = newAgent()
          agent.onSnapshot(snapshotFromIds(freeIds), NOW)
          agent.setGroupSize(k, NOW)
          agent.updatePreferences({ allowSplit, goalPriority: 'connect' }, NOW)
          const updated = agent.updatePreferences({
            powerMode: 'soft', powerSide: 'ANY', powerCount: q, powerAssignment: 'SPECIFIED',
          }, NOW)
          if (!updated.ok) {
            mismatches.push(`k=${k} q=${q} mask=${mask} split=${allowSplit} update=${updated.message}`)
            continue
          }
          const view = agent.getView()
          const plan = view.primary ?? view.comparison?.plans[0] ?? null
          const matched = plan?.powerMatched ?? 0
          const actual = plan && matched >= q ? (plan.segmentCount === 1 ? 'cont' : 'split') : 'none'
          const seatsValid = expected === 'none'
            ? true
            : Boolean(
                plan && plan.seatKeys.length === k && new Set(plan.seatKeys).size === k &&
                plan.cellIds.every((id) => freeIds.has(id)) && matched >= q,
              )
          const compareChoice = view.state === 'COMPARING' && view.comparison?.kind === 'power_vs_connect' &&
            view.question?.some((item) => item.id === 'choose_a') && view.question?.some((item) => item.id === 'choose_b')
          const consent =
            expected !== 'split'
              ? true
              : compareChoice || (allowSplit
                ? view.state === 'NEGOTIATING' && view.question?.some((item) => item.id === 'adopt_split')
                : view.state === 'NEGOTIATING' && view.question?.some((item) => item.id === 'allow_split'))
          if (actual === expected && seatsValid && consent) counts.matched += 1
          else mismatches.push(`k=${k} q=${q} mask=${mask} split=${allowSplit} expected=${expected} actual=${actual} state=${view.state}`)
        }
      }
      expectedTotals[`${k},${q}`] = counts
      totalMatched += counts.matched
    }
    expect(expectedTotals).toEqual({
      '1,1': { cont: 48, split: 0, none: 16, matched: 128 },
      '2,1': { cont: 28, split: 18, none: 18, matched: 128 },
      '4,1': { cont: 7, split: 14, none: 43, matched: 128 },
      '4,2': { cont: 0, split: 11, none: 53, matched: 128 },
      '6,2': { cont: 1, split: 0, none: 63, matched: 128 },
    })
    expect(totalChecks).toBe(640)
    expect(totalMatched).toBe(640)
    expect(mismatches).toEqual([])
    const stats = getSolverStats()
    expect(stats.maskedStates).toBeGreaterThan(stats.baselineStates)
  }, 60_000)
})
