#!/usr/bin/env node
// Two-instance smoke test (SPEC-0144 AC-4), against the running compose stack:
//   docker compose --profile two-instances up -d --build
//   node oms-core/scripts/two-instance-smoke-test.mjs
//
//   1. both instances are healthy (8090 and 8095);
//   2. exactly one of them is the outbox relay's leader;
//   3. each accepts a create over REST;
//   4. each holds at least one partition of the command topic;
//   5. both orders are FILLED, read through the query API of the other instance.
//
// Creates two orders on ACC-SMOKE. Exit 0 when every check passes, 1 otherwise. Needs Node 22 and docker.
// The token settings are those of OmsAuth.psm1.
import { execFileSync } from 'node:child_process';
import { randomUUID } from 'node:crypto';

const INSTANCES = [process.env.OMS_CORE_URL || 'http://localhost:8090', process.env.OMS_CORE_2_URL || 'http://localhost:8095'];
const TOKEN_URI = process.env.OMS_TOKEN_URI || 'http://localhost:8180/realms/oms/protocol/openid-connect/token';
const CLIENT = `${process.env.OMS_DEV_TOOLS_CLIENT_ID || 'oms-dev-tools'}:${process.env.OMS_DEV_TOOLS_CLIENT_SECRET || 'dev-tools-secret'}`;
const COMMAND_TOPIC = process.env.COMMAND_TOPIC || 'commands';
const GROUP = 'orders-group';

let failed = 0;
function result(name, pass, detail = '') {
  if (!pass) failed++;
  console.log(`[${pass ? 'PASS' : 'FAIL'}] ${name}${detail ? ` (${detail})` : ''}`);
}

/** Repeats `probe` until it returns something other than undefined; its last error, or a timeout, is thrown. */
async function until(seconds, probe) {
  const deadline = Date.now() + seconds * 1000;
  for (;;) {
    let error = new Error(`not within ${seconds} s`);
    try {
      const value = await probe();
      if (value !== undefined) return value;
    } catch (e) {
      error = e;
    }
    if (Date.now() >= deadline) throw error;
    await new Promise((r) => setTimeout(r, 2000));
  }
}

async function check(name, run) {
  try {
    const { pass = true, detail } = await run();
    result(name, pass, detail);
  } catch (e) {
    result(name, false, e.cause?.message ?? e.message);
  }
}

async function call(url, init = {}) {
  const res = await fetch(url, { ...init, signal: AbortSignal.timeout(10_000) });
  const text = await res.text();
  let body;
  try {
    body = JSON.parse(text);
  } catch {
    body = undefined;
  }
  return { status: res.status, body, text };
}

const token = () =>
  until(60, async () => {
    const { status, body } = await call(TOKEN_URI, {
      method: 'POST',
      headers: { authorization: `Basic ${Buffer.from(CLIENT).toString('base64')}`, 'content-type': 'application/x-www-form-urlencoded' },
      body: 'grant_type=client_credentials',
    });
    if (status !== 200) throw new Error(`the identity provider answered ${status}`);
    return body.access_token;
  });

console.log('SPEC-0144 two-instance smoke test');

for (const base of INSTANCES) {
  await check(`${base} is healthy`, () =>
    until(120, async () => ((await call(`${base}/actuator/health`)).body?.status === 'UP' ? {} : undefined)));
}

if (failed) {
  console.log('an instance is down: the other checks were not run');
  process.exit(1);
}

await check('exactly one instance is the outbox relay leader', () =>
  until(60, async () => {
    const roles = await Promise.all(INSTANCES.map(async (b) => (await call(`${b}/actuator/health/leadership`)).body?.components?.instanceRoles?.details));
    const leaders = INSTANCES.filter((_, i) => roles[i]?.outboxRelay === true);
    return leaders.length === 1 && roles.every(Boolean) ? { detail: leaders[0] } : undefined;
  }));

const orders = [];
for (const base of INSTANCES) {
  await check(`${base} accepts a create`, async () => {
    const { status, body, text } = await call(`${base}/api/command/execute`, {
      method: 'POST',
      headers: { authorization: `Bearer ${await token()}`, 'content-type': 'application/json' },
      body: JSON.stringify({
        type: 'OrderCreateCmd',
        apiVersion: '1.0.0',
        commandId: randomUUID(),
        order: {
          sessionId: 'SMOKE-TWO', clOrdId: `SMOKE-TWO-${randomUUID()}`, account: 'ACC-SMOKE', handlInst: 'AUTO',
          securityIdSource: 'ISIN', securityId: 'US0378331005', symbol: 'AAPL', side: 'BUY', ordType: 'MARKET',
          priceType: 'PER_UNIT', orderQty: 100, timeInForce: 'DAY', exDestination: 'XSIM', settlCurrency: 'USD',
        },
      }),
    });
    const pass = status === 201 && Boolean(body?.id);
    if (pass) orders.push({ id: body.id, createdOn: base });
    return { pass, detail: pass ? body.id : `HTTP ${status} ${text.slice(0, 200)}` };
  });
}

await check(`two hosts hold partitions of ${COMMAND_TOPIC}`, () =>
  until(60, async () => {
    const out = execFileSync('docker', ['exec', 'broker', 'kafka-consumer-groups', '--bootstrap-server', 'broker:29092', '--describe', '--group', GROUP, '--members', '--verbose'], { encoding: 'utf8' });
    const hosts = new Set();
    for (const line of out.split('\n')) {
      const host = line.split(/\s+/).find((c) => /^\/\d/.test(c));
      if (host && new RegExp(`\\b${COMMAND_TOPIC}\\(\\d`).test(line)) hosts.add(host);
    }
    return hosts.size === 2 ? { detail: [...hosts].join(', ') } : undefined;
  }));

for (const { id, createdOn } of orders) {
  const other = INSTANCES.find((b) => b !== createdOn);
  await check(`order ${id}, created on ${createdOn}, is FILLED on ${other}`, () =>
    until(60, async () => {
      const { status, body } = await call(`${other}/api/query/orders/${id}`, { headers: { authorization: `Bearer ${await token()}` } });
      if (status !== 200) throw new Error(`HTTP ${status}`);
      if (body.state !== 'FILLED') throw new Error(`state ${body.state}`);
      return {};
    }));
}
if (orders.length < INSTANCES.length) result('both orders are FILLED', false, 'not both were created');

console.log(failed ? `${failed} checks failed` : 'all checks passed');
process.exitCode = failed ? 1 : 0;
