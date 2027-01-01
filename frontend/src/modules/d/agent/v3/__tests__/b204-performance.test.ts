import { readFileSync } from 'node:fs'
import { expect, it } from 'vitest'
import { SeatGuideAgent } from '../agent'
import type { GuideSnapshotInput } from '../types'

// 显式启用，结果不充当时间门禁。坐标取自团队展示图，座位状态为合成输入。
const bench = process.env.D_LOCAL_BENCH === '1'
it('B204 110 席快照、四人靠电与座位变化重规划', () => {
  const url = new URL('../../../../../../../deploy/local/layouts.json', import.meta.url)
  const positions: { x: number; y: number; row: number; col: number }[] =
    JSON.parse(readFileSync(url, 'utf8'))['B2-B204'].seats
  const now = Date.parse('2026-12-30T02:17:33Z')
  const snapshot = (left: number): GuideSnapshotInput => ({
    layoutVersion: 1, latestCaptureTime: new Date(now).toISOString(),
    seats: positions.map(({ x, y, row, col }, i) => ({
      seatKey: 'bench-' + i, x, y, restricted: false,
      displayState: row === 9 && col >= left && col < left + 4 ? 'FREE' : 'OCCUPIED',
    })),
  })
  const before = snapshot(6)
  const after = snapshot(8)
  expect(positions).toHaveLength(110)
  const plan: number[] = []
  const change: number[] = []
  for (let i = bench ? -50 : 0; i < (bench ? 500 : 1); i++) {
    const start = performance.now()
    const guide = new SeatGuideAgent({ roomId: 'B2-B204', now: () => now })
    guide.onSnapshot(before)
    guide.applyPreferenceText('我们四个人想坐一起，只有我电脑快没电了。')
    const a = guide.getView().primary
    const mid = performance.now()
    guide.onSeatsChanged(after, 'state')
    const b = guide.getView().primary
    const end = performance.now()
    if (a?.cellIds.length !== 4 || a.powerMatched !== 1 || !a.cellIds.includes('9-6') || b?.cellIds.length !== 4 ||
        b.powerMatched !== 1 || b.cellIds.includes('9-6')) throw Error('推荐出现异常')
    if (i >= 0) { plan.push(mid - start); change.push(end - mid) }
  }
  if (!bench) return
  for (const [name, values] of Object.entries({ plan, change })) {
    values.sort((a, b) => a - b)
    const pct = (p: number) => Number(values[Math.ceil(values.length * p) - 1].toFixed(4))
    console.log('D_BENCH', JSON.stringify({ name, count: values.length, warmup: 50,
      p50_ms: pct(.50), p95_ms: pct(.95), p99_ms: pct(.99) }))
  }
}, 15000)
