#!/usr/bin/env node
// SPEC-0095 acceptance checks. Run from the repository root:
//   node specs/changes/SPEC-0095-commit-and-archive-spec-0087-to-spec-009/check-archive.mjs
// Prints one PASS/FAIL line per AC and exits 1 if any fails. Node standard library and git only.
import { execFileSync, spawnSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import fs from 'node:fs';
import path from 'node:path';

const IDS = ['0087', '0088', '0089', '0090', '0091', '0092', '0093', '0094'].map((n) => `SPEC-${n}`);
const BASE = '8738b3f';
const SHIPPED = ['1368243', '0ece945', '8738b3f'];
const DOCS = ['proposal.md', 'design.md', 'tasks.md', 'verification.md', 'ticket.md', 'evidence/last-run.json'];
const KB_PAGES = [
  'domain/model/execution.md',
  'domain/model/order.md',
  'architecture/concepts/state-store.md',
  'domain/interfaces/message-api.md',
  'domain/model/glossary.md',
  'capabilities/order-expiry-and-close.md',
  'domain/concepts/order-lifecycle.md',
  'domain/model/domain-model.md',
  'ui/order-entry.md',
  'delivery/testing.md',
  'architecture/context/streaming-service.md',
  'capabilities/real-time-streaming.md',
  'capabilities/functional-requirements/FR-012-expose-reject-reason.md',
];
const LATER = /SPEC-0(09[5-9]|10\d|11[01])/;

const git = (...args) => execFileSync('git', args, { encoding: 'utf8' }).trim();
const spec = (...args) => spawnSync(process.execPath, ['specs/tools/spec.mjs', ...args], { encoding: 'utf8' });

/** The eight archive commits since BASE, keyed by ticket id, with subject, body and paths. */
function archiveCommits() {
  const shas = git('rev-list', '--reverse', `${BASE}..HEAD`).split('\n').filter(Boolean);
  return shas.map((sha) => ({
    sha,
    subject: git('log', '-1', '--format=%s', sha),
    body: git('log', '-1', '--format=%b', sha),
    files: git('show', '--name-only', '--format=', sha).split('\n').filter(Boolean),
  }));
}

function checkArchived() {
  const problems = [];
  const list = JSON.parse(spec('list', '--all', '--json').stdout);
  for (const id of IDS) {
    const t = list.tickets.find((x) => x.id === id);
    if (!t) { problems.push(`${id} not listed`); continue; }
    if (!t.archived) problems.push(`${id} not archived`);
    const dir = fs.readdirSync('specs/archive').find((d) => d.startsWith(id + '-'));
    if (!dir) { problems.push(`${id} has no specs/archive folder`); continue; }
    for (const doc of DOCS) {
      if (!fs.existsSync(path.join('specs/archive', dir, doc))) problems.push(`${id} archive lacks ${doc}`);
    }
  }
  for (const d of fs.readdirSync('specs/changes')) {
    if (IDS.some((id) => d.startsWith(id + '-'))) problems.push(`specs/changes/${d} still exists`);
  }
  return problems;
}

function checkCommitSubjects() {
  const problems = [];
  const commits = archiveCommits();
  const re = /^chore\(specs\): archive (SPEC-00(8[7-9]|9[0-4])) /;
  const seen = commits.map((c) => (c.subject.match(re) || [])[1]).filter(Boolean);
  if (commits.length !== 8) problems.push(`${commits.length} commits since ${BASE}, expected 8`);
  for (const id of IDS) {
    const n = seen.filter((s) => s === id).length;
    if (n !== 1) problems.push(`${n} archive commits for ${id}`);
  }
  for (const c of commits) {
    for (const f of c.files) {
      if (!f.startsWith('specs/') && !f.startsWith('oms-knowledge-base/')) problems.push(`${c.sha.slice(0, 7)} touches ${f}`);
      if (LATER.test(f)) problems.push(`${c.sha.slice(0, 7)} touches later ticket ${f}`);
    }
  }
  return problems;
}

function checkCommitBodies() {
  const problems = [];
  const archived = fs.existsSync('specs/archive') ? fs.readdirSync('specs/archive') : [];
  for (const id of IDS) {
    const c = archiveCommits().find((x) => x.subject.includes(`archive ${id} `));
    if (!c) { problems.push(`no commit for ${id}`); continue; }
    const dir = archived.find((d) => d.startsWith(id + '-'));
    if (!/^Goal: \S/m.test(c.body)) problems.push(`${id} body has no Goal:`);
    if (!SHIPPED.some((s) => c.body.includes(s))) problems.push(`${id} body names no shipped commit`);
    if (!dir || !c.body.includes(`specs/archive/${dir}`)) problems.push(`${id} body does not link its archive folder`);
  }
  return problems;
}

function checkHistory() {
  const problems = [];
  if (spawnSync('git', ['merge-base', '--is-ancestor', BASE, 'HEAD']).status !== 0) problems.push(`${BASE} is not an ancestor of HEAD`);
  if (git('rev-parse', 'origin/main') !== git('rev-parse', BASE)) problems.push(`origin/main moved off ${BASE}: something was pushed`);
  const ahead = Number(git('rev-list', '--count', 'origin/main..HEAD'));
  if (ahead !== 8) problems.push(`HEAD is ${ahead} ahead of origin/main, expected 8`);
  const outside = archiveCommits().filter((c) => !/^chore\(specs\): archive SPEC-00(8[7-9]|9[0-4]) /.test(c.subject));
  for (const c of outside) problems.push(`non-archive commit ${c.sha.slice(0, 7)} ${c.subject}`);
  return problems;
}

function checkKnowledgeBase() {
  const problems = [];
  const r = spawnSync(process.execPath, ['tools/okf-check/okf-check.mjs', 'oms-knowledge-base'], { encoding: 'utf8' });
  const out = r.stdout + r.stderr;
  const errors = out.split('\n').filter((l) => /^\s*ERROR\b/.test(l));
  if (errors.length) problems.push(`${errors.length} okf-check errors`);
  for (const page of KB_PAGES) {
    if (!fs.existsSync(path.join('oms-knowledge-base', page))) problems.push(`${page} missing`);
    for (const l of out.split('\n')) {
      if (l.includes('[OMS-DRIFT]') && l.includes(` ${page} `)) problems.push(`drift: ${l.trim()}`);
    }
  }
  return problems;
}

function hashDir(dir) {
  const h = createHash('sha256');
  const walk = (d) => {
    for (const e of fs.readdirSync(d, { withFileTypes: true }).sort((a, b) => a.name.localeCompare(b.name))) {
      const p = path.join(d, e.name);
      if (e.isDirectory()) walk(p); else h.update(p).update(fs.readFileSync(p));
    }
  };
  walk(dir);
  return h.digest('hex');
}

function checkRefusesUndone() {
  const problems = [];
  const dir = fs.readdirSync('specs/changes').find((d) => d.startsWith('SPEC-0096-'));
  if (!dir) return ['SPEC-0096 is not in specs/changes'];
  const full = path.join('specs/changes', dir);
  const before = hashDir(full);
  const r = spec('archive', 'SPEC-0096');
  if (r.status === 0) problems.push('spec archive SPEC-0096 succeeded');
  if (!(r.stdout + r.stderr).includes('only done tickets can be archived')) problems.push('refusal message missing');
  if (!fs.existsSync(full)) problems.push('SPEC-0096 folder moved');
  else if (hashDir(full) !== before) problems.push('SPEC-0096 folder changed');
  return problems;
}

const checks = [
  ['AC-1', checkArchived],
  ['AC-2', checkCommitSubjects],
  ['AC-3', checkCommitBodies],
  ['AC-4', checkHistory],
  ['AC-5', checkKnowledgeBase],
  ['AC-6', checkRefusesUndone],
];
let failed = 0;
for (const [ac, fn] of checks) {
  let problems;
  try { problems = fn(); } catch (e) { problems = [`threw: ${e.message}`]; }
  if (problems.length) failed++;
  console.log(`${problems.length ? 'FAIL' : 'PASS'} ${ac} ${fn.name}${problems.length ? '\n  - ' + problems.join('\n  - ') : ''}`);
}
process.exit(failed ? 1 : 0);
