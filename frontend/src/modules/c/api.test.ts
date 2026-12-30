import { afterEach, describe, expect, it, vi } from 'vitest'
import { listBuildings, parseSseBuffer, streamAgentChat, transcribeAudio, type AgentChatEvent } from './api'

afterEach(() => vi.unstubAllGlobals())

describe('C Agent SSE 与独立 API', () => {
  it('按空行分帧、拼接多行 data 并保留残余', () => {
    const parsed = parseSseBuffer(
      'event: delta\ndata: {"text":"你"\n\n' +
      'event: delta\r\ndata: {"text":"好\r\ndata: ！"}\r\n\r\n' +
      'event: done\ndata: {"sessionId":"s1"}',
    )
    expect(parsed.records).toEqual([
      { event: 'delta', data: '{"text":"你"' },
      { event: 'delta', data: '{"text":"好\n！"}' },
    ])
    expect(parsed.rest).toBe('event: done\ndata: {"sessionId":"s1"}')
  })

  it('读取分块 SSE，请求体和请求头符合契约', async () => {
    const encoder = new TextEncoder()
    const body = new ReadableStream<Uint8Array>({
      start(controller) {
        controller.enqueue(encoder.encode('event: session\ndata: {"anonymousSessionId":"s-1","traceId":"t-1"}\n\n'))
        controller.enqueue(encoder.encode('event: delta\ndata: {"text":"你好"}\n\n'))
        controller.enqueue(encoder.encode('event: candidates\ndata: {"items":[{"roomId":"B2-203","building":"B2","floor":2,"roomNo":"203","eligibility":"AVAILABLE","noticeSlot":"S3","recommendableFree":6,"latestCaptureTime":"2026-12-27T10:00:00+08:00","stale":"FRESH","sortRule":"FREE_SEAT_DESC"}],"sortRule":"FREE_SEAT_DESC","unavailableScopes":[],"generatedAt":"2026-12-27T10:00:00+08:00"}\n\n'))
        controller.enqueue(encoder.encode('event: done\ndata: {"anonymousSessionId":"s-1","traceId":"t-1"}\n\n'))
        controller.close()
      },
    })
    const fetchMock = vi.fn().mockResolvedValue(new Response(body, { status: 200 }))
    vi.stubGlobal('fetch', fetchMock)
    const events: AgentChatEvent[] = []

    await streamAgentChat('附近', 's-0', (event) => events.push(event), undefined, 'student-session-1')

    expect(events.map((event) => event.event)).toEqual(['session', 'delta', 'candidates', 'done'])
    const session = events[0]!
    expect(session.event === 'session' && session.data.anonymousSessionId).toBe('s-1')
    const candidates = events[2]!
    expect(candidates.event === 'candidates' && candidates.data.items[0]?.roomNo).toBe('203')
    expect(candidates.event === 'candidates' && candidates.data.sortRule).toBe('FREE_SEAT_DESC')
    const [url, init] = fetchMock.mock.calls[0]!
    expect(url).toBe('/api/v1/search/agent/chat')
    expect(JSON.parse(init.body)).toEqual({ message: '附近', anonymousSessionId: 's-0' })
    const headers = new Headers(init.headers)
    expect(headers.get('Accept')).toBe('text/event-stream, application/json')
    expect(headers.get('X-Demo-Role')).toBe('STUDENT')
    expect(headers.get('X-Student-Session')).toBe('student-session-1')
    expect(headers.get('Idempotency-Key')).toBeTruthy()
    expect(headers.get('X-Trace-Id')).toBeTruthy()
  })

  it('ASR 仅提交 audio 且不手动设置 multipart Content-Type', async () => {
    const fetchMock = vi.fn().mockResolvedValue(new Response(JSON.stringify({
      code: 0, message: 'OK', traceId: 't-1',
      data: { text: '找教室', durationMs: 2000, confidence: null, truncated: false },
    }), { status: 200 }))
    vi.stubGlobal('fetch', fetchMock)

    const result = await transcribeAudio(new Blob(['wav'], { type: 'audio/wav' }))

    expect(result.text).toBe('找教室')
    const [url, init] = fetchMock.mock.calls[0]!
    expect(url).toBe('/api/v1/search/asr')
    const headers = new Headers(init.headers)
    expect(headers.get('Content-Type')).toBeNull()
    expect(headers.get('X-Demo-Role')).toBe('STUDENT')
    expect(headers.get('Idempotency-Key')).toBeTruthy()
    expect(init.body).toBeInstanceOf(FormData)
    expect([...init.body.keys()]).toEqual(['audio'])
  })

  it('楼栋请求不传 includeDisabled；SSE 非 2xx 返回可读服务错误', async () => {
    const fetchMock = vi.fn()
      .mockResolvedValueOnce(new Response(JSON.stringify({
        code: 0, message: 'OK', traceId: 't-1', data: { items: [] },
      }), { status: 200 }))
      .mockResolvedValueOnce(new Response(JSON.stringify({
        code: 50301, message: 'Agent 暂不可用', traceId: 't-2', data: null,
      }), { status: 503 }))
    vi.stubGlobal('fetch', fetchMock)

    expect(await listBuildings()).toEqual([])
    expect(fetchMock.mock.calls[0]![0]).toBe('/api/v1/resource/buildings')
    expect(new Headers(fetchMock.mock.calls[0]![1].headers).get('X-Demo-Role')).toBe('RESOURCE_ADMIN')
    await expect(streamAgentChat('附近', '', () => undefined)).rejects.toMatchObject({
      code: 50301,
      message: 'Agent 暂不可用',
    })
    expect(JSON.parse(fetchMock.mock.calls[1]![1].body)).toEqual({ message: '附近' })
  })
})
