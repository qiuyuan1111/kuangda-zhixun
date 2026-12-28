import { afterEach, describe, expect, it, vi } from 'vitest'
import { confirmCopilotProposal, listCopilotSessions, runCopilotSession } from './copilotApi'

describe('copilotApi', () => {
  afterEach(() => {
    vi.restoreAllMocks()
  })

  it('forwards runtime LLM headers only when provided', async () => {
    const fetchMock = vi.fn().mockResolvedValue(
      new Response(
        JSON.stringify({
          code: 0,
          message: 'ok',
          traceId: '550e8400-e29b-41d4-a716-446655440000',
          data: { sessionId: 'AG-1', state: 'COMPLETED' },
        }),
        { status: 200, headers: { 'Content-Type': 'application/json' } },
      ),
    )
    vi.stubGlobal('fetch', fetchMock)

    await runCopilotSession(
      { mode: 'PATROL', plannerPreference: 'LLM' },
      { apiKey: 'sk-test-only', baseUrl: 'https://api.openai.com/v1', model: 'gpt-4o-mini' },
    )

    const [, init] = fetchMock.mock.calls[0]
    const headers = new Headers(init.headers)
    expect(headers.get('X-Agent-Llm-Key')).toBe('sk-test-only')
    expect(headers.get('X-Agent-Llm-Base-Url')).toBe('https://api.openai.com/v1')
    expect(headers.get('X-Agent-Llm-Model')).toBe('gpt-4o-mini')
  })

  it('attaches Idempotency-Key when confirming a proposal', async () => {
    const fetchMock = vi.fn().mockResolvedValue(
      new Response(
        JSON.stringify({
          code: 0,
          message: 'ok',
          traceId: '550e8400-e29b-41d4-a716-446655440000',
          data: { sessionId: 'AG-1', state: 'COMPLETED' },
        }),
        { status: 200, headers: { 'Content-Type': 'application/json' } },
      ),
    )
    vi.stubGlobal('fetch', fetchMock)

    await confirmCopilotProposal('AG-1', 'PROP-1', '人工核验确认')
    const [url, init] = fetchMock.mock.calls[0]
    const headers = new Headers(init.headers)
    expect(String(url)).toContain('/api/v1/resource/copilot/sessions/AG-1/proposals/PROP-1/confirm')
    expect(headers.get('Idempotency-Key')).toMatch(/^copilot-confirm-/)
  })

  it('passes limit query param when listing copilot sessions', async () => {
    const fetchMock = vi.fn().mockResolvedValue(
      new Response(
        JSON.stringify({
          code: 0,
          message: 'ok',
          traceId: '550e8400-e29b-41d4-a716-446655440000',
          data: { items: [], total: 0 },
        }),
        { status: 200, headers: { 'Content-Type': 'application/json' } },
      ),
    )
    vi.stubGlobal('fetch', fetchMock)

    await listCopilotSessions(15)
    const [url] = fetchMock.mock.calls[0]
    expect(String(url)).toBe('/api/v1/resource/copilot/sessions?limit=15')
  })
})
