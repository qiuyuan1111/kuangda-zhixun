import { describe, expect, it, vi } from 'vitest'
import { exportText, localAgent, modelChoices, position, requestAgent, reviewQueue, type Seat } from './agent'

const seat: Seat = {
  id: 'p', row: 3, col: 2, state: 'UNKNOWN', reason: 'UNCERTAIN', canCheck: true, uncertain: 5,
}

describe('B 本机监测助手', () => {
  it('只在本机启动器明确启用时注册助手', () => {
    expect(localAgent('127.0.0.1', 'local')).toBe(true)
    expect(localAgent('127.0.0.1')).toBe(false)
    expect(localAgent('other.example', 'local')).toBe(false)
  })

  it('普通部署不发出本地复核请求', async () => {
    const fetch = vi.fn()
    vi.stubGlobal('fetch', fetch)
    try {
      await expect(requestAgent('review', 'T01', 1, 'p')).rejects.toThrow('管理员')
      expect(fetch).not.toHaveBeenCalled()
    } finally {
      vi.unstubAllGlobals()
    }
  })

  it('模型按预设排序，读到列表后只保留可见候选并区分已停用和即将停用', () => {
    const catalog = {
      default: 'gpt-5.4-mini',
      presets: {'gpt-5.4-mini':'推荐', 'gpt-6-luna':'轻量'},
      shutdown: {'gpt-4.1-mini':'2027-01-14','gpt-5-mini':'2026-12-11'},
      retired: ['gpt-5-mini'],
    }
    expect(modelChoices(catalog, null)[0]?.ids).toEqual(['gpt-5.4-mini', 'gpt-6-luna'])
    expect(modelChoices(catalog, [])).toEqual([])
    expect(modelChoices(catalog, ['gpt-7', 'gpt-4.1-mini', 'gpt-6-luna', 'gpt-5-mini'])).toEqual([
      {label: '常用模型', ids: ['gpt-6-luna']},
      {label: '其他候选', ids: ['gpt-7']},
      {label: '即将停用', ids: ['gpt-4.1-mini']},
    ])
  })

  it('读取模型、启动和停止只使用同源请求，三项配置互相独立，密钥不写浏览器存储', async () => {
    vi.resetModules()
    const storage = { getItem: vi.fn(() => 'MONITOR_ADMIN'), setItem: vi.fn() }
    const fetch = vi.fn(async (_url: string, init: RequestInit) => ({
      ok: true, json: async () => ({
        models: ['gpt-5.4-mini'], control: {running: JSON.parse(String(init.body)).action === 'start'},
      }),
    }))
    vi.stubGlobal('document', {querySelector: () => ({content: 'local'})})
    vi.stubGlobal('location', {hostname: '127.0.0.1'})
    vi.stubGlobal('localStorage', storage)
    vi.stubGlobal('fetch', fetch)
    try {
      const { configureAgent, readAgentModels } = await import('./agent')
      const settings = {
        provider: 'openai' as const, model: 'gpt-5.4-mini', apiKey: 'test-only',
        features: {patrol: false, diagnose: true, review: false},
      }
      expect(await readAgentModels(settings.apiKey, 'openai')).toEqual([settings.model])
      expect((await configureAgent(settings)).running).toBe(true)
      expect(await readAgentModels(undefined, 'deepseek')).toEqual([settings.model])
      expect((await configureAgent()).running).toBe(false)
      for (const [url, init] of fetch.mock.calls) {
        expect(url).toBe('/local/b-agent')
        expect(init).toMatchObject({method: 'POST', credentials: 'same-origin', cache: 'no-store'})
      }
      expect(fetch.mock.calls.map(([, init]) => JSON.parse(String(init.body)))).toEqual([
        {action: 'models', provider: 'openai', apiKey: settings.apiKey}, {...settings, action: 'start'},
        {action: 'models', provider: 'deepseek'}, {action: 'stop'},
      ])
      storage.getItem.mockReturnValue('STUDENT')
      await expect(configureAgent(settings)).rejects.toThrow('管理员')
      await expect(readAgentModels(undefined, 'deepseek')).rejects.toThrow('管理员')
      expect(fetch).toHaveBeenCalledTimes(4)
      expect(storage.setItem).not.toHaveBeenCalled()
    } finally {
      vi.unstubAllGlobals()
      vi.resetModules()
    }
  })

  it('优先定位多次不确定且可复核的位置，跳过无法标定和正常等待确认的座位', () => {
    const input = [
      { ...seat, id: 'one', uncertain: 1 }, { ...seat, id: 'blocked', canCheck: false },
      { ...seat, id: 'waiting', reason: 'AWAIT_CONFIRMATION' }, seat,
    ]
    expect(reviewQueue(input).map(s => s.id)).toEqual(['p', 'one'])
    expect(input[0]?.id).toBe('one')
    expect(position(seat)).toBe('第 3 排 · 第 2 列')
  })

  it('导出逐路结果并保留实际分析来源，缺测时不显示零耗时', () => {
    const text = exportText({
      total: 1, expected: 20, checked: 0, watch: 0, errors: 1, checkedAt: '2026-12-20T12:00:00Z',
      freeGiB: 10, mappedMissing: 0, capacity: 1,
      rooms: [{ ref: 'T01', room: 'TEST', samples: 0, capacity: 1, p95: null, version: 1,
        gaps: 20, slow: 0, level: 'error', issues: ['录像已不可读'], recurring: 0, mapping: 0 }],
    }, { source: 'rules', fallback: true, label: '检查取帧', model: '', finding: '缺帧', advice: '检查录像' })
    expect(text).toContain('本地规则')
    expect(text).toContain('0/20')
    expect(text).toContain('录像已不可读')
    expect(text).toContain('未读取')
    expect(text).not.toContain('0 ms')
  })
})
