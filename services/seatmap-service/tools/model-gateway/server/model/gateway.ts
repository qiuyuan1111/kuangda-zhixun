import { randomUUID, timingSafeEqual } from 'node:crypto'
import { createServer, type IncomingMessage, type ServerResponse } from 'node:http'
import { pathToFileURL } from 'node:url'
import { defaultModelConfigPath } from './config.ts'
import { ModelError } from './errors.ts'
import { createModelServiceFromConfigPath, type ModelServiceLike } from './service.ts'

// 只供已鉴权的学生网关在本机调用。它不能读取座位、模拟身份、签发凭证或创建工单。
const API = '/api/local/model/'
const MAX_BYTES = 8192
const BUCKET = 'student-gateway'

function respond(res: ServerResponse, status: number, code: number, message: string, data: unknown = null) {
  if (res.destroyed || res.writableEnded) return
  const traceId = randomUUID()
  res.writeHead(status, {
    'Content-Type': 'application/json; charset=utf-8',
    'Cache-Control': 'no-store',
    'X-Content-Type-Options': 'nosniff',
    'X-Trace-Id': traceId,
  })
  res.end(JSON.stringify({ code, message, data, traceId }))
}

async function input(req: IncomingMessage): Promise<Record<string, unknown>> {
  if (req.headers['content-type']?.split(';')[0]?.trim().toLowerCase() !== 'application/json' ||
      Number(req.headers['content-length'] ?? 0) > MAX_BYTES) throw new ModelError('BAD_REQUEST')
  let size = 0
  const parts: Buffer[] = []
  for await (const chunk of req.iterator({ destroyOnReturn: false })) {
    size += chunk.length
    if (size > MAX_BYTES) throw new ModelError('BAD_REQUEST')
    parts.push(chunk)
  }
  let value: unknown
  try {
    value = JSON.parse(Buffer.concat(parts).toString('utf8'))
  } catch {
    throw new ModelError('BAD_REQUEST')
  }
  if (!value || typeof value !== 'object' || Array.isArray(value)) throw new ModelError('BAD_REQUEST')
  return value as Record<string, unknown>
}

export function createModelGateway(model: ModelServiceLike, token: string) {
  if (!/^[a-zA-Z0-9_=-]{32,256}$/.test(token)) throw new Error('请单独设置 SEAT_MODEL_PROXY_TOKEN，长度 32–256 位')
  const expected = Buffer.from('Bearer ' + token)
  return createServer({ requestTimeout: 6000, headersTimeout: 5000 }, async (req, res) => {
    const supplied = Buffer.from(req.headers.authorization ?? '')
    if (supplied.length !== expected.length || !timingSafeEqual(expected, supplied)) {
      return respond(res, 403, 40301, '仅允许学生网关访问')
    }
    const task = req.url?.startsWith(API) ? req.url.slice(API.length) : ''
    if (!['status', 'test', 'parse'].includes(task)) return respond(res, 404, 40401, '接口不存在')
    if (req.method !== (task === 'status' ? 'GET' : 'POST')) return respond(res, 405, 40001, '请求方法不支持')
    if (task === 'status') return respond(res, 200, 0, 'ok', model.status())
    const ctrl = new AbortController()
    res.once('close', () => ctrl.abort())
    try {
      const body = await input(req)
      if (task === 'test' && Object.keys(body).length === 0) {
        return respond(res, 200, 0, 'ok', await model.testConnection(BUCKET, ctrl.signal))
      }
      if (task !== 'parse' || Object.keys(body).length !== 2 || typeof body.text !== 'string' ||
          (body.kind !== 'preference' && body.kind !== 'repair')) throw new ModelError('BAD_REQUEST')
      const result = body.kind === 'preference'
        ? await model.parsePreference(BUCKET, body.text, ctrl.signal)
        : await model.parseRepair(BUCKET, body.text, ctrl.signal)
      respond(res, 200, 0, 'ok', result)
    } catch (err) {
      if (err instanceof ModelError) respond(res, err.status, err.code, err.message)
      else respond(res, 500, 50001, '模型服务暂不可用')
    }
  })
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  const port = Number(process.env.SEAT_MODEL_PORT ?? 18788)
  if (!Number.isInteger(port) || port < 1 || port > 65535) throw new Error('SEAT_MODEL_PORT 无效')
  const model = createModelServiceFromConfigPath(defaultModelConfigPath())
  const server = createModelGateway(model, process.env.SEAT_MODEL_PROXY_TOKEN ?? '')
  server.listen(port, '127.0.0.1', () => {
    console.log('D 模型适配已启动，仅限本机端口', port, model.status().configured ? '已配置，尚未调用' : '未配置，使用本地规则')
  })
}
