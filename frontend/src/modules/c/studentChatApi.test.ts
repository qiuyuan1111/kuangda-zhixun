import { afterEach, describe, expect, it, vi } from 'vitest'
import {
  clearRemoteChatHistory,
  fetchRemoteChatHistory,
  saveRemoteChatHistory,
} from './studentChatApi'

function envelope(data: unknown) {
  return new Response(JSON.stringify({ code: 0, message: 'ok', traceId: 't-1', data }), { status: 200 })
}

afterEach(() => vi.unstubAllGlobals())

describe('学生服务端对话记录 API', () => {
  it('读取历史携带学生会话头并解析消息与匿名会话', async () => {
    const fetchMock = vi.fn().mockResolvedValue(envelope({
      messages: [{ id: 1, role: 'user', text: '明天10点博二有座吗' }],
      anonymousSessionId: 's-1',
    }))
    vi.stubGlobal('fetch', fetchMock)

    const result = await fetchRemoteChatHistory<{ id: number; role: string; text: string }>('token-1')

    expect(result.messages).toHaveLength(1)
    expect(result.anonymousSessionId).toBe('s-1')
    const [url, init] = fetchMock.mock.calls[0]!
    expect(url).toBe('/api/v1/search/student/chat-history')
    expect(init.method).toBe('GET')
    expect(new Headers(init.headers).get('X-Student-Session')).toBe('token-1')
    expect(new Headers(init.headers).get('X-Demo-Role')).toBe('STUDENT')
  })

  it('保存历史使用 PUT 并最多提交最近 80 条，清空调用 clear 接口', async () => {
    const fetchMock = vi.fn()
      .mockResolvedValueOnce(envelope({ messages: [], anonymousSessionId: 's-1' }))
      .mockResolvedValueOnce(envelope(null))
    vi.stubGlobal('fetch', fetchMock)
    const messages = Array.from({ length: 90 }, (_, index) => ({ id: index + 1, role: 'user', text: `q${index + 1}` }))

    await saveRemoteChatHistory('token-1', messages, 's-1')
    await clearRemoteChatHistory('token-1')

    const [, putInit] = fetchMock.mock.calls[0]!
    expect(putInit.method).toBe('PUT')
    expect(new Headers(putInit.headers).get('X-Student-Session')).toBe('token-1')
    const putBody = JSON.parse(putInit.body)
    expect(putBody.messages).toHaveLength(80)
    expect(putBody.messages[0].id).toBe(11)
    expect(putBody.anonymousSessionId).toBe('s-1')

    const [clearUrl, clearInit] = fetchMock.mock.calls[1]!
    expect(clearUrl).toBe('/api/v1/search/student/chat-history/clear')
    expect(clearInit.method).toBe('POST')
    expect(new Headers(clearInit.headers).get('X-Student-Session')).toBe('token-1')
  })

  it('匿名会话为空或仅空白时以 null 提交，非空时去除首尾空白并截断至 128 字符', async () => {
    const fetchMock = vi.fn().mockImplementation(async () => envelope({ messages: [], anonymousSessionId: '' }))
    vi.stubGlobal('fetch', fetchMock)
    const messages = [{ id: 1, role: 'user', text: '教一有空座吗' }]

    await saveRemoteChatHistory('token-1', messages, '   ')
    await saveRemoteChatHistory('token-1', messages, `  ${'s'.repeat(140)}  `)

    const firstBody = JSON.parse(fetchMock.mock.calls[0]![1].body)
    expect(firstBody.anonymousSessionId).toBeNull()
    const secondBody = JSON.parse(fetchMock.mock.calls[1]![1].body)
    expect(secondBody.anonymousSessionId).toBe('s'.repeat(128))
  })
})