// TN-E-001 first-round independent load test for governance-service.
// Node.js async keep-alive client (concurrency = in-flight requests).
//
// Environment variables:
// E001_BASE_URL (default http://127.0.0.1:28085)
// E001_DURATION_SECONDS (default 10)
// E001_CONCURRENCY (default 10)
// E001_THINK_MS (default 1000)
// E001_RAMP_MS (default 0)
// E001_ADMIN_TOKEN / E001_STUDENT_TOKEN (required)
// E001_CONTEXT_KEY_B64 (required for feedback submit)
// E001_OUTPUT_DIR (default target/nfr-evidence)
// E001_DATE (default 2026-12-16), E001_SLOT (default S3)
import crypto from 'node:crypto';
import fs from 'node:fs';
import http from 'node:http';
import path from 'node:path';

const env = (k, d) => (process.env[k] && process.env[k].trim() ? process.env[k] : d);
const baseUrl = env('E001_BASE_URL', 'http://127.0.0.1:28085');
const durationSeconds = Number(env('E001_DURATION_SECONDS', '10'));
const concurrency = Number(env('E001_CONCURRENCY', '10'));
const thinkMs = Number(env('E001_THINK_MS', '1000'));
const thinkJitter = Number(env('E001_THINK_JITTER', '0'));
const rampMs = Number(env('E001_RAMP_MS', '0'));
const excludeSec = Number(env('E001_EXCLUDE_FIRST_SECONDS', '0'));
const mixList = Number(env('E001_W_LIST', '50'));
const mixDetail = Number(env('E001_W_DETAIL', '20'));
const mixMine = Number(env('E001_W_MINE', '15'));
const mixStats = Number(env('E001_W_STATS', '5'));
const mixSubmit = Number(env('E001_W_SUBMIT', '10'));
const c1 = mixList, c2 = c1 + mixDetail, c3 = c2 + mixMine, c4 = c3 + mixStats;
const adminToken = env('E001_ADMIN_TOKEN', '');
const studentToken = env('E001_STUDENT_TOKEN', '');
const contextKeyB64 = env('E001_CONTEXT_KEY_B64', '');
const outputDir = env('E001_OUTPUT_DIR', 'target/nfr-evidence');
const dateText = env('E001_DATE', '2026-12-16');
const slot = env('E001_SLOT', 'S3');
if (!adminToken || !studentToken) {
  console.error('E001_ADMIN_TOKEN and E001_STUDENT_TOKEN are required');
  process.exit(2);
}
const base = new URL(baseUrl);
const key = contextKeyB64 ? Buffer.from(contextKeyB64, 'base64') : null;
const AAD = Buffer.from('campus-feedback-ctx/v1', 'utf8');
const agent = new http.Agent({
  keepAlive: true,
  maxSockets: concurrency + 20,
  maxFreeSockets: concurrency + 20,
});
const OP_NAMES = [
  'query_list',
  'query_detail',
  'query_mine',
  'query_statistics',
  'feedback_submit',
];
const OP_LIST = 0, OP_DETAIL = 1, OP_MINE = 2, OP_STATS = 3, OP_SUBMIT = 4;

function sleep(ms) {
  return new Promise((resolve) => setTimeout(resolve, ms));
}

function httpJson(method, urlPath, headers, body) {
  return new Promise((resolve) => {
    const start = process.hrtime.bigint();
    const req = http.request(
      { host: base.hostname, port: base.port || 80, path: urlPath, method, agent, headers },
      (res) => {
        let raw = '';
        res.setEncoding('utf8');
        res.on('data', (chunk) => (raw += chunk));
        res.on('end', () => {
          const ms = Number(process.hrtime.bigint() - start) / 1e6;
          resolve({ status: res.statusCode, body: raw, ms });
        });
      },
    );
    req.on('error', (err) => {
      const ms = Number(process.hrtime.bigint() - start) / 1e6;
      resolve({ status: -1, body: '', ms, error: `${err.code || err.name}:${err.message}` });
    });
    req.setTimeout(15000, () => req.destroy(new Error('timeout')));
    if (body != null) {
      req.setHeader('Content-Type', 'application/json');
      req.setHeader('Content-Length', Buffer.byteLength(body));
    }
    for (const [k, v] of Object.entries(headers || {})) req.setHeader(k, v);
    if (body != null) req.write(body);
    req.end();
  });
}

async function waitHealthy() {
  for (let i = 0; i < 60; i++) {
    const r = await httpJson('GET', '/actuator/health', {});
    if (r.status === 200) return;
    await sleep(1000);
  }
  throw new Error('service not healthy: ' + baseUrl);
}

async function fetchTicketNos() {
  const r = await httpJson('GET', '/api/v1/governance/tickets?page=1&pageSize=100', {
    Authorization: 'Bearer ' + adminToken,
    'X-Trace-Id': crypto.randomUUID(),
  });
  const out = [];
  const re = /"ticketNo"\s*:\s*"([^"]+)"/g;
  let m;
  while ((m = re.exec(r.body)) !== null) out.push(m[1]);
  return out.length ? out : ['FB-20261216-0000000000700000'];
}

function generateCtx() {
  if (!key || key.length !== 32) throw new Error('E001_CONTEXT_KEY_B64 must be 32-byte Base64 key');
  const nowMs = Date.now();
  const issued = Math.floor(nowMs / 1000) - 2;
  const exp = issued + 590;
  const claims = JSON.stringify({
    jti: crypto.randomUUID(),
    userId: 'student01',
    roomId: 'B2-A302',
    posId: 'P-' + Math.floor(Math.random() * 100),
    layoutVersion: 1,
    observedAt: new Date(nowMs - 1000).toISOString().replace(/\.\d{3}Z$/, 'Z'),
    source: 'SIMULATED',
    date: dateText,
    slot,
    aud: 'E',
    exp,
    iat: issued,
  });
  const nonce = crypto.randomBytes(12);
  const cipher = crypto.createCipheriv('aes-256-gcm', key, nonce);
  cipher.setAAD(AAD);
  const ct = Buffer.concat([cipher.update(claims, 'utf8'), cipher.final(), cipher.getAuthTag()]);
  const b64u = (b) => b
    .toString('base64')
    .replace(/\+/g, '-')
    .replace(/\//g, '_')
    .replace(/=+$/, '');
  return 'v1.' + b64u(nonce) + '.' + b64u(ct);
}

function percentile(sorted, p) {
  if (!sorted.length) return 0;
  const idx = Math.max(0, Math.min(sorted.length - 1, Math.ceil(sorted.length * p) - 1));
  return sorted[idx];
}

const round = (v) => Math.round(v * 10000) / 10000;

async function main() {
  await waitHealthy();
  const ticketNos = await fetchTicketNos();
  console.log(
    `load test start baseUrl=${baseUrl} duration=${durationSeconds}s `
    + `concurrency=${concurrency} thinkMs=${thinkMs} rampMs=${rampMs} `
    + `ticketSample=${ticketNos.length}`,
  );

  const startNs = process.hrtime.bigint();
  const deadlineMs = Date.now() + rampMs + durationSeconds * 1000;
  const latencies = OP_NAMES.map(() => []);
  const opCounts = new Array(OP_NAMES.length).fill(0);
  const opErrors = new Array(OP_NAMES.length).fill(0);
  const errorSamples = [];
  const perSecond = new Map();
  let totalCount = 0;
  let totalErrors = 0;
  let measuredCount = 0;
  let measuredErrors = 0;

  async function oneRequest() {
    const startSec = Number(process.hrtime.bigint() - startNs) / 1e9;
    const measured = startSec >= excludeSec;
    const r = Math.random() * 100;
    let op;
    if (r < c1) op = OP_LIST;
    else if (r < c2) op = OP_DETAIL;
    else if (r < c3) op = OP_MINE;
    else if (r < c4) op = OP_STATS;
    else op = OP_SUBMIT;

    const traceId = crypto.randomUUID();
    let resp;
    if (op === OP_LIST) {
      const pr = Math.random();
      const page = pr < 0.80 ? 1 : (pr < 0.95 ? 2 : 3 + Math.floor(Math.random() * 3));
      resp = await httpJson('GET', `/api/v1/governance/tickets?page=${page}&pageSize=20`, {
        Authorization: 'Bearer ' + adminToken, 'X-Trace-Id': traceId,
      });
    } else if (op === OP_DETAIL) {
      const t = ticketNos[Math.floor(Math.random() * ticketNos.length)];
      resp = await httpJson('GET', `/api/v1/governance/tickets/${t}`, {
        Authorization: 'Bearer ' + adminToken, 'X-Trace-Id': traceId,
      });
    } else if (op === OP_MINE) {
      const page = 1 + Math.floor(Math.random() * 5);
      resp = await httpJson('GET', `/api/v1/governance/feedbacks/mine?page=${page}&pageSize=20`, {
        Authorization: 'Bearer ' + studentToken, 'X-Trace-Id': traceId,
      });
    } else if (op === OP_STATS) {
      const groupBy = Math.random() < 0.5 ? 'type' : 'status';
      resp = await httpJson('GET', `/api/v1/governance/statistics?groupBy=${groupBy}`, {
        Authorization: 'Bearer ' + adminToken, 'X-Trace-Id': traceId,
      });
    } else {
      try {
        const ctx = generateCtx();
        const body = JSON.stringify({ ctx, type: 'DAMAGED', description: 'NFR load submit' });
        resp = await httpJson('POST', '/api/v1/governance/feedbacks', {
          Authorization: 'Bearer ' + studentToken,
          'Idempotency-Key': 'nfr-e001-' + crypto.randomUUID(),
          'X-Trace-Id': traceId,
        }, body);
      } catch (e) {
        resp = { status: -1, body: '', ms: 0, error: String(e) };
      }
    }
    const codeMatch = /"code"\s*:\s*(-?\d+)/.exec(resp.body || '');
    const bizCode = codeMatch ? Number(codeMatch[1]) : -1;
    const ok = resp.status === 200 && bizCode === 0;
    const nowSecond = Math.floor(Number(process.hrtime.bigint() - startNs) / 1e9);
    const ps = perSecond.get(nowSecond) || { requests: 0, errors: 0, maxMs: 0 };
    ps.requests++;
    ps.maxMs = Math.max(ps.maxMs, Math.round(resp.ms));
    if (!ok) ps.errors++;
    perSecond.set(nowSecond, ps);
    totalCount++;
    if (!ok) totalErrors++;
    if (measured) {
      opCounts[op]++;
      measuredCount++;
      latencies[op].push(Math.round(resp.ms));
      if (!ok) {
        opErrors[op]++;
        measuredErrors++;
        if (errorSamples.length < 20) {
          const detail = resp.error
            ? resp.error
            : `http=${resp.status} code=${bizCode} body=${resp.body.slice(0, 120)}`;
          errorSamples.push(`${OP_NAMES[op]} ${detail}`);
        }
      }
    }
  }

  async function vu() {
    if (rampMs > 0) await sleep(Math.floor(Math.random() * rampMs));
    while (Date.now() < deadlineMs) {
      await oneRequest();
      if (thinkMs > 0) {
        const jitter = thinkJitter > 0
          ? thinkMs * (1 - thinkJitter / 2 + Math.random() * thinkJitter)
          : thinkMs;
        await sleep(Math.max(0, Math.floor(jitter)));
      }
    }
  }

  const progress = setInterval(() => {
    const elapsed = Math.floor(Number(process.hrtime.bigint() - startNs) / 1e9);
    console.log(`progress elapsed=${elapsed}s requests=${totalCount} errors=${totalErrors}`);
  }, 1000);

  await Promise.all(Array.from({ length: concurrency }, () => vu()));
  clearInterval(progress);
  const elapsedSeconds = Number(process.hrtime.bigint() - startNs) / 1e9;

  const sortedByOp = latencies.map((arr) => [...arr].sort((a, b) => a - b));
  const queryLat = [].concat(latencies[OP_LIST], latencies[OP_DETAIL], latencies[OP_MINE])
    .sort((a, b) => a - b);
  const submitLat = [...latencies[OP_SUBMIT]].sort((a, b) => a - b);
  const statsLat = sortedByOp[OP_STATS];
  const queryRequests = opCounts[OP_LIST] + opCounts[OP_DETAIL] + opCounts[OP_MINE];
  const queryErrors = opErrors[OP_LIST] + opErrors[OP_DETAIL] + opErrors[OP_MINE];
  const submitRequests = opCounts[OP_SUBMIT];
  const submitErrors = opErrors[OP_SUBMIT];
  const querySuccessRate = queryRequests ? (queryRequests - queryErrors) / queryRequests : 0;
  const submitSuccessRate = submitRequests ? (submitRequests - submitErrors) / submitRequests : 0;
  const queryP95 = percentile(queryLat, 0.95);
  const submitP95 = percentile(submitLat, 0.95);
  const statsP95 = percentile(statsLat, 0.95);
  const passed = queryP95 <= 300 && submitP95 <= 300
    && querySuccessRate >= 0.999 && submitSuccessRate >= 0.999
    && submitRequests > 0 && queryRequests > 0;

  const perOperation = {};
  for (let op = 0; op < OP_NAMES.length; op++) {
    const arr = sortedByOp[op];
    const avg = arr.length ? arr.reduce((a, b) => a + b, 0) / arr.length : 0;
    perOperation[OP_NAMES[op]] = {
      count: opCounts[op], errors: opErrors[op], avgMs: round(avg),
      p50Ms: percentile(arr, 0.50), p95Ms: percentile(arr, 0.95),
      p99Ms: percentile(arr, 0.99), maxMs: arr.length ? arr[arr.length - 1] : 0,
    };
  }

  const report = {
    testId: 'TN-E-001',
    mode: 'first-round independent P0 load test '
      + '(second-phase 30000 QPS joint mix deferred to P1 ten-stream window)',
    baseUrl,
    concurrency,
    durationSeconds,
    thinkTimeMs: thinkMs,
    thinkJitter: thinkJitter,
    rampUpMs: rampMs,
    excludeFirstSeconds: excludeSec,
    elapsedSeconds: round(elapsedSeconds),
    ticketBase: 10000,
    mix: {
      query_list: mixList,
      query_detail: mixDetail,
      query_mine: mixMine,
      query_statistics: mixStats,
      feedback_submit: mixSubmit,
    },
    queryListPages: '80% page=1, 15% page=2, 5% page=3..5 '
      + '(typical admin browsing, default pageSize=20)',
    totalRequests: totalCount,
    totalErrors,
    measuredRequests: measuredCount,
    measuredErrors,
    throughputPerSecond: round(measuredCount / Math.max(1, elapsedSeconds - excludeSec)),
    ticketQuery: {
      requests: queryRequests,
      errors: queryErrors,
      successRate: round(querySuccessRate),
      p95Ms: queryP95,
    },
    feedbackSubmit: {
      requests: submitRequests,
      errors: submitErrors,
      successRate: round(submitSuccessRate),
      p95Ms: submitP95,
    },
    statisticsAux: { p95Ms: statsP95 },
    slo: { p95MaxMs: 300, successRateMin: 0.999 },
    passed,
    perOperation,
    errorSamples,
    environment: 'Windows 10/11 local host; Temurin JDK 21; governance-service fat JAR; '
      + 'isolated MySQL 8.0.26 port 13306 schema campus_governance_nfr '
      + '(sort_buffer_size=4M, indexes V20261225_010 applied); '
      + 'eligibility stub 127.0.0.1:28091; Tomcat threads max=400, Hikari max pool=50; '
      + 'Node.js v24 keep-alive load client',
    generatedAt: new Date().toISOString(),
  };
  fs.mkdirSync(outputDir, { recursive: true });
  fs.writeFileSync(path.join(outputDir, 'tn-e-001-report.json'), JSON.stringify(report, null, 2));

  const seconds = [...perSecond.keys()].sort((a, b) => a - b);
  let raw = 'second,requests,errors,max_ms\n';
  for (const s of seconds) {
    const v = perSecond.get(s);
    raw += `${s},${v.requests},${v.errors},${v.maxMs}\n`;
  }
  fs.writeFileSync(path.join(outputDir, 'tn-e-001-raw.csv'), raw);
  console.log(
    `TN-E-001 total=${totalCount} errors=${totalErrors} `
    + `throughput=${round(totalCount / elapsedSeconds)} `
    + `ticketQueryP95=${queryP95} submitP95=${submitP95} statsP95=${statsP95} `
    + `querySuccess=${round(querySuccessRate)} `
    + `submitSuccess=${round(submitSuccessRate)} passed=${passed}`,
  );
  process.exit(passed ? 0 : 1);
}

main().catch((err) => {
  console.error(err);
  process.exit(2);
});
