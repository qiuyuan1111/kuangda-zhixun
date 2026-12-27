// TN-E-007 real restart drill for governance-service.
// Submits duplicate/unique feedbacks, restarts the service via configured hooks,
// then reconciles ticket counts and idempotent replay against MySQL.
//
// Environment:
// E007_BASE_URL (default http://127.0.0.1:28085)
// E007_ADMIN_TOKEN / E007_STUDENT_TOKEN / E007_CONTEXT_KEY_B64 (required)
// E007_STOP_CMD / E007_START_CMD (required; shell commands to stop/start the service)
// E007_OUTPUT_DIR (default target/nfr-evidence)
// MYSQL_HOST/MYSQL_PORT/MYSQL_USER/MYSQL_PWD/MYSQL_DB (optional direct MySQL reconciliation)
// MYSQL_BIN (default C:\Program Files\MySQL\MySQL Server 8.0\bin\mysql.exe)
import crypto from 'node:crypto';
import { execSync } from 'node:child_process';
import fs from 'node:fs';
import http from 'node:http';
import path from 'node:path';

const env = (k, d) => (process.env[k] && process.env[k].trim() ? process.env[k] : d);
const baseUrl = env('E007_BASE_URL', 'http://127.0.0.1:28085');
const adminToken = env('E007_ADMIN_TOKEN', '');
const studentToken = env('E007_STUDENT_TOKEN', '');
const contextKeyB64 = env('E007_CONTEXT_KEY_B64', '');
const stopCmd = env('E007_STOP_CMD', '');
const startCmd = env('E007_START_CMD', '');
const outputDir = env('E007_OUTPUT_DIR', 'target/nfr-evidence');
const uniqueCount = Number(env('E007_UNIQUE_COUNT', '20'));
const mysqlBin = env('MYSQL_BIN', 'C:\\Program Files\\MySQL\\MySQL Server 8.0\\bin\\mysql.exe');
if (!adminToken || !studentToken || !contextKeyB64) {
  console.error('E007_ADMIN_TOKEN/E007_STUDENT_TOKEN/E007_CONTEXT_KEY_B64 are required');
  process.exit(2);
}
const base = new URL(baseUrl);
const key = Buffer.from(contextKeyB64, 'base64');
const AAD = Buffer.from('campus-feedback-ctx/v1', 'utf8');
const agent = new http.Agent({ keepAlive: true, maxSockets: 20 });

const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

function request(method, urlPath, headers, body) {
  return new Promise((resolve) => {
    const req = http.request(
      { host: base.hostname, port: base.port || 80, path: urlPath, method, agent, headers },
      (res) => {
        let raw = '';
        res.setEncoding('utf8');
        res.on('data', (c) => (raw += c));
        res.on('end', () => {
          let json = null;
          try { json = JSON.parse(raw); } catch { /* ignore */ }
          resolve({ status: res.statusCode, body: raw, json });
        });
      },
    );
    req.on('error', (err) => resolve({ status: -1, body: '', error: String(err) }));
    req.setTimeout(15000, () => req.destroy(new Error('timeout')));
    if (body != null) req.setHeader('Content-Type', 'application/json');
    for (const [k, v] of Object.entries(headers || {})) req.setHeader(k, v);
    if (body != null) req.write(body);
    req.end();
  });
}

async function waitHealthy(wantUp) {
  for (let i = 0; i < 90; i++) {
    const r = await request('GET', '/actuator/health', {});
    const up = r.status === 200 && r.body.includes('"UP"');
    if (up === wantUp) return true;
    await sleep(1000);
  }
  return false;
}

function generateCtx() {
  const nowMs = Date.now();
  const issued = Math.floor(nowMs / 1000) - 2;
  const claims = JSON.stringify({
    jti: crypto.randomUUID(),
    userId: 'student01',
    roomId: 'B2-A302',
    posId: 'P-' + Math.floor(Math.random() * 100),
    layoutVersion: 1,
    observedAt: new Date(nowMs - 1000).toISOString().replace(/\.\d{3}Z$/, 'Z'),
    source: 'SIMULATED',
    date: '2026-12-16',
    slot: 'S3',
    aud: 'E',
    exp: issued + 590,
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

async function submit(ctx, idemKey, description) {
  const body = JSON.stringify({ ctx, type: 'DAMAGED', description });
  const r = await request('POST', '/api/v1/governance/feedbacks', {
    Authorization: 'Bearer ' + studentToken,
    'Idempotency-Key': idemKey,
    'X-Trace-Id': crypto.randomUUID(),
  }, body);
  if (r.status !== 200 || !r.json || r.json.code !== 0) {
    throw new Error(`submit failed status=${r.status} body=${r.body.slice(0, 200)}`);
  }
  return r.json.data.ticketNo;
}

function mysqlQuery(sql) {
  if (!process.env.MYSQL_PWD) return null;
  const args = [
    `-h${env('MYSQL_HOST', '127.0.0.1')}`,
    `-P${env('MYSQL_PORT', '13306')}`,
    `-u${env('MYSQL_USER', 'svc_governance_app')}`,
    '--default-character-set=utf8mb4',
    '-N', '-B',
    '-e', sql,
    env('MYSQL_DB', 'campus_governance_nfr'),
  ];
  const quotedArgs = args.map((a) => `"${a.replace(/"/g, '\\"')}"`).join(' ');
  const out = execSync(`"${mysqlBin}" ${quotedArgs}`, {
    env: { ...process.env },
    encoding: 'utf8',
  }).trim();
  return out;
}

async function main() {
  if (!(await waitHealthy(true))) throw new Error('service not healthy before drill');
  const baselineCount = mysqlQuery('SELECT COUNT(*) FROM feedback_ticket');
  const ctx = generateCtx();
  const sameKey = 'nfr7-same-' + crypto.randomUUID();
  const firstTicket = await submit(ctx, sameKey, 'NFR7 restart drill duplicate');
  const replayBefore = await submit(ctx, sameKey, 'NFR7 restart drill duplicate');
  if (replayBefore !== firstTicket) {
    throw new Error('same-key replay before restart returned different ticket');
  }

  const created = [];
  for (let i = 0; i < uniqueCount; i++) {
    created.push(await submit(
      generateCtx(),
      `nfr7-unique-${i}-${crypto.randomUUID()}`,
      'NFR7 restart drill unique ' + i,
    ));
  }
  const preCount = mysqlQuery('SELECT COUNT(*) FROM feedback_ticket');
  const preDistinct = mysqlQuery('SELECT COUNT(DISTINCT ticket_no) FROM feedback_ticket');

  const expectedAdded = 1 + uniqueCount;
  if (!stopCmd || !startCmd) throw new Error('E007_STOP_CMD and E007_START_CMD are required');
  execSync(stopCmd, { stdio: 'inherit', shell: true });
  const down = await waitHealthy(false);
  await sleep(1000);
  execSync(startCmd, { stdio: 'inherit', shell: true });
  const up = await waitHealthy(true);
  if (!down || !up) throw new Error(`restart failed down=${down} up=${up}`);

  const postCount = mysqlQuery('SELECT COUNT(*) FROM feedback_ticket');
  const postDistinct = mysqlQuery('SELECT COUNT(DISTINCT ticket_no) FROM feedback_ticket');
  const replayAfter = await submit(ctx, sameKey, 'NFR7 restart drill duplicate');
  const countAfterReplay = mysqlQuery('SELECT COUNT(*) FROM feedback_ticket');

  const allTickets = [firstTicket, ...created];
  let lost = [];
  for (const t of allTickets) {
    const r = await request('GET', `/api/v1/governance/tickets/${t}`, {
      Authorization: 'Bearer ' + adminToken, 'X-Trace-Id': crypto.randomUUID(),
    });
    const detailTicketNo = r.json?.data?.ticket?.ticketNo;
    if (r.status !== 200 || !r.json || r.json.code !== 0 || detailTicketNo !== t) lost.push(t);
  }
  const listResp = await request('GET', '/api/v1/governance/tickets?page=1&pageSize=1', {
    Authorization: 'Bearer ' + adminToken, 'X-Trace-Id': crypto.randomUUID(),
  });
  const apiTotal = listResp.json?.data?.total;
  const sameTicketAfterRestart = replayAfter === firstTicket;
  const addedExactly = baselineCount == null
    ? true
    : Number(preCount) === Number(baselineCount) + expectedAdded;
  const noDirtyDuplicates = preCount === preDistinct && postCount === postDistinct
    && postCount === preCount && addedExactly;
  const passed = sameTicketAfterRestart && lost.length === 0 && noDirtyDuplicates
    && countAfterReplay === postCount && Number(apiTotal) === Number(postCount);

  const report = {
    testId: 'TN-E-007',
    mode: 'real restart drill against isolated MySQL + governance-service JAR',
    sameKeyReplayBeforeRestart: replayBefore === firstTicket,
    sameKeyReplayAfterRestart: sameTicketAfterRestart,
    duplicateTicketNo: firstTicket,
    uniqueSubmissions: uniqueCount,
    createdTickets: allTickets.length,
    baselineTickets: baselineCount == null ? null : Number(baselineCount),
    expectedAddedTickets: expectedAdded,
    preRestartTickets: Number(preCount),
    preRestartDistinct: Number(preDistinct),
    postRestartTickets: Number(postCount),
    postRestartDistinct: Number(postDistinct),
    countAfterReplay: Number(countAfterReplay),
    apiTotalAfterRestart: apiTotal,
    lostConfirmedTickets: lost,
    noDirtyDuplicates,
    restartDetectedDown: down,
    restartHealthy: up,
    passed,
    generatedAt: new Date().toISOString(),
  };
  fs.mkdirSync(outputDir, { recursive: true });
  fs.writeFileSync(path.join(outputDir, 'tn-e-007-restart.json'), JSON.stringify(report, null, 2));
  console.log(
    `TN-E-007 restart drill pre=${preCount}/${preDistinct} `
    + `post=${postCount}/${postDistinct} lost=${lost.length} `
    + `sameTicket=${sameTicketAfterRestart} `
    + `duplicatesFree=${noDirtyDuplicates} passed=${passed}`,
  );
  process.exit(passed ? 0 : 1);
}

main().catch((err) => {
  console.error(err);
  process.exit(2);
});
