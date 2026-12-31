#!/usr/bin/env node
// The stepped load run (SPEC-0144): one run per rate of a preset through a running Mission Control
// server, stopping after the first step that is not sustained.
import { readFileSync } from 'node:fs';
import { pathToFileURL } from 'node:url';

const USAGE = `Usage: node scripts/target-run.mjs <preset.json> [--rates 50,100] [--duration 120] [--mc http://127.0.0.1:8099]

Starts one run per rate, waits for the run and its stack figures, and prints one row per step.
Stops after the first step that is not sustained.

  --rates     replaces the preset's rates
  --duration  replaces the preset's seconds per step

Exit 0 when at least one step was sustained, 1 when none was, 2 when a run was refused.`;

/** The share of the configured rate that must be reached. */
const REACHED = 0.95;

/**
 * Whether a finished step held its rate: not generator-limited, the rate reached, every order created and
 * FILLED, and the executions applied at 95% of the configured rate times the fills per order.
 */
export function judge(s, expectedFillsPerOrder) {
  if (s.generatorLimited) return { verdict: 'generator-limited', reasons: [`achieved ${s.achievedRate}/s, p99 lateness ${s.p99LatenessMs} ms`] };
  const reasons = [];
  if (s.status !== 'COMPLETED') reasons.push(`run ${s.status}`);
  if ((s.achievedRate ?? 0) < REACHED * s.targetRate) reasons.push(`achieved ${s.achievedRate}/s`);
  if (s.createErrors.length) reasons.push(`${s.createErrors.length} create errors`);
  const filled = s.stateCounts.FILLED ?? 0;
  if (filled !== s.sent) reasons.push(`${filled} of ${s.sent} orders FILLED`);
  const applied = s.stack?.executionsAppliedRate ?? null;
  if (applied === null) reasons.push('executions applied: no data');
  else if (applied < REACHED * s.targetRate * expectedFillsPerOrder) reasons.push(`${applied.toFixed(1)} of ${s.targetRate * expectedFillsPerOrder} executions/s applied`);
  return { verdict: reasons.length ? 'not sustained' : 'sustained', reasons };
}

const COLUMNS = ['rate', 'orders/s', 'exec/s', 'relay/s', 'commits/s', 'lock p50/p99 ms', 'dwell p99 ms', 'lag', 'ack p99 ms', 'verdict', 'run'];

function row(s, verdict) {
  const n = (v, digits = 1) => (v === null || v === undefined ? 'no data' : v.toFixed(digits));
  const k = s.stack;
  const dwell = k?.outboxDwellMs ? Object.entries(k.outboxDwellMs).map(([t, q]) => `${t} ${n(q.p99, 0)}`).join(', ') : 'no data';
  return [s.targetRate, n(s.achievedRate), n(k?.executionsAppliedRate), n(k?.relayPublishRate), n(k?.dbCommitRate), `${n(k?.accountLockMs.p50)}/${n(k?.accountLockMs.p99)}`, dwell, n(k?.commandLagMax, 0), n(s.figures.toOmsAck.p99, 0), verdict, s.runId];
}

function parse(argv) {
  const opts = { mc: 'http://127.0.0.1:8099' };
  for (let i = 0; i < argv.length; i++) {
    if (!argv[i].startsWith('--')) opts.preset = argv[i];
    else if (['--rates', '--duration', '--mc'].includes(argv[i]) && argv[i + 1]) opts[argv[i].slice(2)] = argv[++i];
    else throw new Error(`unknown or incomplete option ${argv[i]}`);
  }
  if (!opts.preset) throw new Error('no preset given');
  return opts;
}

async function main(argv) {
  if (argv.includes('--help')) return console.log(USAGE), 0;
  let opts;
  try {
    opts = parse(argv);
  } catch (e) {
    console.error(`${e.message}\n\n${USAGE}`);
    return 2;
  }
  const preset = JSON.parse(readFileSync(opts.preset, 'utf8'));
  const rates = opts.rates ? opts.rates.split(',').map(Number) : preset.rates;
  const rows = [];
  let sustained = 0;
  for (const rate of rates) {
    const body = { ...preset.run, rate, label: `target shape ${rate}/s`, ...(opts.duration && { durationSec: Number(opts.duration) }) };
    const res = await fetch(`${opts.mc}/mc/runs`, { method: 'POST', headers: { 'content-type': 'application/json' }, body: JSON.stringify(body) });
    const started = await res.json();
    if (res.status !== 201) {
      console.error(`${rate}/s refused:`, JSON.stringify(started));
      return 2;
    }
    console.log(`${rate}/s: run ${started.runId}`);
    // The run stays active until its stack figures are stored.
    do await new Promise((r) => setTimeout(r, 2000));
    while ((await (await fetch(`${opts.mc}/mc/health`)).json()).activeRun === started.runId);
    const detail = await fetch(`${opts.mc}/mc/runs/${started.runId}`);
    if (!detail.ok) throw new Error(`run ${started.runId} was not stored (${detail.status})`);
    const { summary } = await detail.json();
    // A fault of Mission Control says nothing about the rate that the OMS can hold.
    if (summary.status === 'FAILED') throw new Error(`run ${started.runId} failed: ${summary.failure}`);
    const { verdict, reasons } = judge(summary, preset.expectedFillsPerOrder);
    console.log(`${rate}/s: ${verdict}${reasons.length ? ` (${reasons.join('; ')})` : ''}`);
    rows.push(row(summary, verdict));
    if (verdict !== 'sustained') break;
    sustained = rate;
  }
  console.log(`\n| ${COLUMNS.join(' | ')} |\n|${COLUMNS.map(() => '---').join('|')}|`);
  for (const r of rows) console.log(`| ${r.join(' | ')} |`);
  console.log(`\nHighest sustained rate: ${sustained} orders/s`);
  return sustained ? 0 : 1;
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) process.exitCode = await main(process.argv.slice(2));
