import { describe, expect, it } from 'vitest'
import { ApiError, createIdempotencyKey, createTraceId, parseEnvelope } from './client'

describe('api client helpers', () => {
  it('parses a successful envelope', () => {
    const result = parseEnvelope<{ ticketNo: string }>(
      JSON.stringify({ code: 0, message: 'ok', traceId: 'trace-1', data: { ticketNo: 'FB-1' } }),
      200,
    )
    expect(result.data.ticketNo).toBe('FB-1')
    expect(result.traceId).toBe('trace-1')
  })

  it('throws ApiError carrying code and traceId for business errors', () => {
    expect(() =>
      parseEnvelope(
        JSON.stringify({ code: 40901, message: '状态冲突', traceId: 'trace-2', data: null }),
        409,
      ),
    ).toThrowError(ApiError)
    try {
      parseEnvelope(
        JSON.stringify({ code: 40901, message: '状态冲突', traceId: 'trace-2', data: null }),
        409,
      )
    } catch (error) {
      expect(error).toBeInstanceOf(ApiError)
      const apiError = error as ApiError
      expect(apiError.code).toBe(40901)
      expect(apiError.traceId).toBe('trace-2')
      expect(apiError.status).toBe(409)
    }
  })

  it('rejects non-JSON or malformed responses', () => {
    expect(() => parseEnvelope('<html>bad gateway</html>', 502, 'trace-3')).toThrowError(/响应格式错误/)
    expect(() => parseEnvelope(JSON.stringify({ code: 0 }), 200)).toThrowError(/响应格式错误/)
  })

  it('creates UUID trace ids and bounded idempotency keys', () => {
    const traceId = createTraceId()
    expect(traceId).toMatch(/[0-9a-f-]{20,}/)
    const key = createIdempotencyKey('accept-ticket')
    expect(key.startsWith('accept-ticket-')).toBe(true)
    expect(key.length).toBeLessThanOrEqual(128)
    expect(createIdempotencyKey('a'.repeat(120)).length).toBe(128)
  })
})
