import assert from 'node:assert/strict'
import { randomBytes } from 'node:crypto'
import { once } from 'node:events'
import test, { after, before } from 'node:test'
import { createModelGateway } from '../server/model/gateway.ts'
import { ModelError } from '../server/model/errors.ts'

const secret = randomBytes(32).toString('hex')
const calls = []
const fake = {
  status: () => ({ configured: true }),
  testConnection: async () => ({ ok: true, durationMs: 1, kind: 'preference' }),
  parsePreference: async (_id, text) => {
    calls.push('preference')
    if (text === 'timeout') throw new ModelError('TIMEOUT')
    return { groupSize: 4, patch: {} }
  },
  parseRepair: async () => { calls.push('repair'); return { intent: 'NO_REPAIR' } },
}
const app = createModelGateway(fake, secret)
let base
before(async () => {
  app.listen(0, '127.0.0.1')
  await once(app, 'listening')
  base = 'http://127.0.0.1:' + app.address().port + '/api/local/model/'
})
after(() => app.close())
async function request(path, status, data) {
  const response = await fetch(base + path, {
    method: data === undefined ? 'GET' : 'POST',
    headers: { 'Content-Type': 'application/json', Authorization: 'Bearer ' + secret },
    body: JSON.stringify(data),
  })
  assert.equal(response.status, status)
  const body = await response.json()
  assert.equal(response.headers.get('cache-control'), 'no-store')
  assert.equal(response.headers.get('x-trace-id'), body.traceId)
  assert.ok(!JSON.stringify(body).includes(secret))
  return body
}
test('学生角色标头不能替代服务端转发授权', async () => {
  assert.equal((await fetch(base + 'status', { headers: { 'X-Demo-Role': 'STUDENT' } })).status, 403)
  assert.throws(() => createModelGateway(fake, ''))
})
test('状态和合成测试不发起业务操作', async () => {
  assert.equal((await request('status', 200)).data.configured, true)
  assert.equal((await request('test', 200, {})).data.ok, true)
})
test('不接受身份注入、未授权字段、非法路由或超长正文', async () => {
  const n = calls.length
  await request('parse', 400, { kind: 'repair', text: '椅背断裂', caller: 'other' })
  await request('parse', 400, { kind: 'repair', text: 'x'.repeat(9000) })
  await request('parse', 400, { kind: 'submit', text: '上报' })
  await request('parse', 405)
  await request('write', 404, {})
  assert.equal(calls.length, n)
})
test('两类解析均为建议，超时可回退', async () => {
  assert.equal((await request('parse', 200, { kind: 'preference', text: '四人' })).data.groupSize, 4)
  assert.equal((await request('parse', 200, { kind: 'repair', text: '不报修' })).data.intent, 'NO_REPAIR')
  assert.equal((await request('parse', 504, { kind: 'preference', text: 'timeout' })).code, 50401)
})
