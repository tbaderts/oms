#!/usr/bin/env node
// Zero-dependency CLI behind the spec-driven workflow: ticket scaffolding, stage gates,
// approvals, policy checks, verification evidence, CI and the Claude Code hooks.
// Project-specific settings live in specs/config.json (project, idPrefix, modules, hooks); the engine
// is installed into other repositories with `spec install` (SPEC-0086).
// See specs/README.md for the process. Run `node specs/tools/spec.mjs help` for usage.
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import crypto from 'node:crypto';
import { spawn, spawnSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';

const SPECS = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const ROOT = path.dirname(SPECS);
const CHANGES = path.join(SPECS, 'changes');
const ARCHIVE = path.join(SPECS, 'archive');
const TEMPLATES = path.join(SPECS, 'templates');
const POLICIES_MD = path.join(SPECS, 'policies', 'architecture-policies.md');
const RULES_JSON = path.join(SPECS, 'policies', 'rules.json');
const CONFIG = readJson(path.join(SPECS, 'config.json'));
const CLI = 'node specs/tools/spec.mjs';
/** Ticket ids are `<PREFIX>-nnnn`; `SPEC` unless the repository's config names another (SPEC-0086). */
const PREFIX = CONFIG.idPrefix ?? 'SPEC';
if (!/^[A-Z][A-Z0-9]{0,7}$/.test(PREFIX)) {
  console.error(`specs/config.json: idPrefix must be 1–8 capital letters or digits, starting with a letter (found "${PREFIX}")`);
  process.exit(1);
}
const ID_DIR = new RegExp(`^${PREFIX}-\\d{4}`);
const ID_REF = new RegExp(`^(?:${PREFIX}-)?(\\d+)$`, 'i');
const idNumber = (id) => parseInt(String(id).slice(PREFIX.length + 1), 10);

const STAGES = ['proposal', 'design', 'plan', 'implement', 'verify', 'done'];
const DOCS = { proposal: 'proposal.md', design: 'design.md', plan: 'tasks.md', verify: 'verification.md' };
const TEMPLATE_FILES = ['ticket.md', 'proposal.md', 'design.md', 'tasks.md', 'verification.md'];
const PLACEHOLDER = /<!--\s*FILL|\{\{[A-Z_]+\}\}/;
const SETTABLE = ['title', 'type', 'modules', 'owner'];
const PROPOSAL_SECTIONS = ['Why', 'What Changes', 'Scope', 'Acceptance Criteria', 'Impact', 'Open Questions'];
const DESIGN_SECTIONS = ['Context', 'Approach', 'Contract Changes', 'Data & Persistence', 'Events & Messaging',
  'Domain, State & Orchestration', 'Alternatives & Decisions', 'Risks & Mitigations', 'Test Strategy',
  'Policy Compliance', 'Knowledge Base Updates'];
const VERIFY_SECTIONS = ['Acceptance Criteria Results', 'Goal Assessment', 'Policy Review', 'Reviews',
  'Automated Evidence', 'Verdict'];
// The reviews that run on the finished diff before the full verify run (SPEC-0156).
const REVIEWS = ['code-review', 'security-review', 'acceptance-review'];

const NEXT = {
  proposal: 'Fill proposal.md (skill: spec-propose), then `spec advance`.',
  design: 'Fill design.md (skill: spec-design), then `spec advance`.',
  plan: 'Fill tasks.md (skill: spec-plan), then `spec advance`.',
  implement: 'Work through tasks.md (skill: spec-implement), then `spec advance`.',
  verify: 'Review the diff, run `spec verify`, complete verification.md (skill: spec-verify), then `spec advance`.',
  done: 'Archive with `spec archive` (skill: spec-archive).',
  blocked: 'Blocked. A human resolves the reason and runs `spec unblock`.',
  withdrawn: 'Withdrawn; nothing further to do.',
};

// ---------------------------------------------------------------------------------------------
// Utilities

function readJson(file) { return JSON.parse(fs.readFileSync(file, 'utf8')); }
function readJsonSafe(file) { try { return readJson(file); } catch { return null; } }
function read(file) { return fs.existsSync(file) ? fs.readFileSync(file, 'utf8') : null; }
function today() { return new Date().toISOString().slice(0, 10); }
function now() { return new Date().toISOString().slice(0, 16).replace('T', ' '); }
function nonEmptyLines(s) { return s ? s.split(/\r?\n/).filter(Boolean) : []; }
/** The names in `git … -z` output, which git neither quotes nor escapes. */
function nulSeparated(s) { return s ? s.split('\0').filter(Boolean) : []; }
function unique(xs) { return [...new Set(xs)]; }
function sha(...parts) { const h = crypto.createHash('sha256'); parts.forEach(p => h.update(p)); return h.digest('hex').slice(0, 16); }
function clean(cell) { return (cell || '').replace(/[*`_]/g, '').trim(); }

function fail(msg, code = 1) {
  console.error(msg);
  process.exit(code);
}

function git(args, { allowFail = false } = {}) {
  const r = spawnSync('git', args, { cwd: ROOT, encoding: 'utf8', maxBuffer: 512 * 1024 * 1024 });
  if (r.status !== 0) {
    if (allowFail) return null;
    throw new Error(`git ${args.join(' ')} failed: ${r.stderr || r.error}`);
  }
  return r.stdout;
}

function gitUser() { return (git(['config', 'user.name'], { allowFail: true }) || '').trim(); }

const globCache = new Map();
function globToRegex(glob) {
  let re = '';
  for (let i = 0; i < glob.length; i++) {
    const c = glob[i];
    if (c === '*') {
      if (glob[i + 1] === '*') {
        i++;
        if (glob[i + 1] === '/') { i++; re += '(?:.*/)?'; } else re += '.*';
      } else re += '[^/]*';
    } else if (c === '?') re += '[^/]';
    else if (c === '{') {
      const end = glob.indexOf('}', i);
      re += '(?:' + glob.slice(i + 1, end).split(',').map(escapeRe).join('|') + ')';
      i = end;
    } else if (c === '[') {
      const end = glob.indexOf(']', i);
      re += glob.slice(i, end + 1);
      i = end;
    } else re += escapeRe(c);
  }
  return new RegExp('^' + re + '$');
}
function escapeRe(s) { return s.replace(/[.+^${}()|[\]\\*?]/g, '\\$&'); }
function matchAny(globs, file) {
  return globs.some(g => {
    if (!globCache.has(g)) globCache.set(g, globToRegex(g));
    return globCache.get(g).test(file);
  });
}

/** Commands that end in free text, with the options each one reads itself. In these, a `--word`
 *  that is not one of the command's options is part of the text (SPEC-0166). */
const TEXT_COMMANDS = new Map([
  ['request-changes', ['by']], ['reopen', []], ['block', []], ['withdraw', []],
  ['set', []], ['note', []], ['step', []],
]);

/** `declared`: the only options to recognise; without it every `--word` is an option. */
function parseArgs(argv, declared) {
  const args = [], opts = {};
  for (let i = 0; i < argv.length; i++) {
    const a = argv[i];
    if (!a.startsWith('--') || (declared && !declared.includes(a.slice(2)))) { args.push(a); continue; }
    const key = a.slice(2);
    if (i + 1 < argv.length && !argv[i + 1].startsWith('--')) opts[key] = argv[++i];
    else opts[key] = true;
  }
  return { args, opts };
}

// ---------------------------------------------------------------------------------------------
// Frontmatter and markdown

function parseFrontmatter(text) {
  const m = text.match(/^---\r?\n([\s\S]*?)\r?\n---\r?\n/);
  if (!m) return { meta: {}, body: text };
  const meta = {};
  for (const line of m[1].split(/\r?\n/)) {
    const kv = line.match(/^([\w-]+):\s*(.*?)\s*$/);
    if (kv) meta[kv[1]] = parseValue(kv[2]);
  }
  return { meta, body: text.slice(m[0].length) };
}

function parseValue(v) {
  if (/^\[.*\]$/.test(v)) return v.slice(1, -1).split(',').map(s => s.trim()).filter(Boolean);
  if (v === 'true' || v === 'false') return v === 'true';
  return v;
}

function formatFrontmatter(meta) {
  const body = Object.entries(meta)
    .map(([k, v]) => `${k}: ${Array.isArray(v) ? `[${v.join(', ')}]` : (v ?? '')}`.trimEnd())
    .join('\n');
  return `---\n${body}\n---\n`;
}

function stripComments(s) { return (s || '').replace(/<!--[\s\S]*?-->/g, ''); }

function sections(md) {
  const out = new Map();
  let cur = null;
  for (const line of md.split(/\r?\n/)) {
    const h = line.match(/^##\s+(.+?)\s*$/);
    if (h) { cur = h[1]; out.set(cur, []); } else if (cur) out.get(cur).push(line);
  }
  return new Map([...out].map(([k, v]) => [k, v.join('\n')]));
}

function section(md, name) {
  for (const [k, v] of sections(md || '')) if (k.toLowerCase().startsWith(name.toLowerCase())) return v;
  return null;
}

function tableRows(text, keyRe) {
  return (text || '').split(/\r?\n/)
    .map(l => l.trim())
    .filter(l => l.startsWith('|'))
    // `\|` is Markdown's escape for a pipe inside a cell.
    .map(l => l.replace(/^\|/, '').replace(/(?<!\\)\|$/, '').split(/(?<!\\)\|/).map(c => c.replaceAll('\\|', '|').trim()))
    .filter(cells => keyRe.test(clean(cells[0])));
}

/** Splits text into blocks that each start at a line matching `re`; headings end a block. */
function blocks(text, re) {
  const out = [];
  let cur = null;
  for (const line of text.split(/\r?\n/)) {
    const m = line.match(re);
    if (m) { cur = [m[1], line]; out.push(cur); } else if (/^#/.test(line)) cur = null;
    else if (cur) cur[1] += '\n' + line;
  }
  return out;
}

function placeholderLines(md) {
  return md.split(/\r?\n/).map((l, i) => (PLACEHOLDER.test(l) ? i + 1 : 0)).filter(Boolean);
}

// ---------------------------------------------------------------------------------------------
// Tickets

function ticketDirs(includeArchive) {
  return (includeArchive ? [CHANGES, ARCHIVE] : [CHANGES])
    .filter(d => fs.existsSync(d))
    .flatMap(d => fs.readdirSync(d).filter(n => ID_DIR.test(n)).map(n => path.join(d, n)));
}

function loadTicket(dir) {
  const file = path.join(dir, 'ticket.md');
  const { meta, body } = parseFrontmatter(fs.readFileSync(file, 'utf8'));
  if (!Array.isArray(meta.modules)) meta.modules = meta.modules ? [meta.modules] : [];
  if (!Array.isArray(meta.approvals)) meta.approvals = meta.approvals ? [meta.approvals] : [];
  return { dir, file, meta, body, id: meta.id, archived: path.dirname(dir) === ARCHIVE };
}

/** loadTicket that reports a broken folder instead of throwing, so one bad folder cannot break the rest. */
function tryLoadTicket(dir) {
  if (!fs.existsSync(path.join(dir, 'ticket.md'))) return { error: 'ticket.md is missing' };
  try {
    const t = loadTicket(dir);
    return t.id ? { ticket: t } : { error: 'ticket.md has no front-matter or no id' };
  } catch (e) {
    return { error: e.message };
  }
}

function relDir(dir) { return path.relative(ROOT, dir).replace(/\\/g, '/'); }

function ticketJson(t) {
  const tasks = parseTasks(doc(t, 'plan'));
  return {
    id: t.id,
    dir: relDir(t.dir),
    archived: t.archived,
    meta: t.meta,
    tasks: { done: tasks.filter(x => x.done).length, total: tasks.length },
    acs: acceptanceCriteria(t),
    changesRequested: changesRequested(t),
    autopilotSession: ownerSession(t) || null,
    verify: verifyProgress(t),
  };
}

function saveTicket(t) { fs.writeFileSync(t.file, formatFrontmatter(t.meta) + t.body); }
function logTo(t, msg) { t.body = t.body.replace(/\s*$/, '\n') + `- ${now()} — ${msg}\n`; }
/** Front-matter values come back as arrays or booleans when they look like one; feedback is text. */
const asText = v => (Array.isArray(v) ? `[${v.join(', ')}]` : String(v ?? ''));
/** Feedback a requester gave with `request-changes` that the stage has not been resubmitted for (SPEC-0153). */
function changesRequested(t) {
  const stage = asText(t.meta.changes_requested_stage);
  return stage ? { stage, feedback: asText(t.meta.changes_requested), by: asText(t.meta.changes_requested_by) } : null;
}
function clearChangesRequested(t) {
  for (const k of ['changes_requested', 'changes_requested_stage', 'changes_requested_by']) delete t.meta[k];
}
/** What the author revises at a stage: its document, or the work itself where the stage has none (implement). */
const stageWork = stage => DOCS[stage] ?? `the ${stage} work`;
// The Stop hook's state for an autopilot ticket, local to this checkout: { strikes, lastFp, session, claim }.
// `session` is the Claude Code session that drives the ticket (SPEC-0157); `claim` is { session, at }
// for the session whose `autopilot <id> on` the PreToolUse hook has just seen, until that command runs.
const autopilotFile = t => path.join(t.dir, '.autopilot.json');
const autopilotState = t => readJsonSafe(autopilotFile(t)) || {};
// The command runs right after its hook. An older claim is from a command that never ran, or from
// text that only mentioned it; it must not bind that session to the ticket later.
const CLAIM_TTL_MS = 2 * 60 * 1000;
function claimedSession(t) {
  const claim = autopilotState(t).claim;
  const age = Date.now() - Number(claim?.at);
  return claim && age >= 0 && age <= CLAIM_TTL_MS ? asText(claim.session) : '';
}
/** The session that drives an autopilot ticket; '' when there is none, autopilot is off or the ticket is done. */
function ownerSession(t) {
  return t.meta.autopilot && t.meta.status !== 'done' ? asText(autopilotState(t).session) : '';
}
/** Do the autopilot hooks act on this session for this ticket? Yes without an owner or a session id, as before SPEC-0157. */
const holds = (t, sessionId) => { const owner = ownerSession(t); return !owner || !sessionId || owner === sessionId; };
const shortSession = id => id.slice(0, 8);

// Live progress of a verification (SPEC-0154): evidence/progress.json, local and written only by the
// engine. `spec verify` writes its plan and position when they change; readers derive the elapsed
// time from the start times, and whether the run is alive from its process id.
const VERIFY_STEPS = [...REVIEWS, 'evidence', 'trace', 'policy', 'write-up'];   // 'evidence' is the run itself
const RUN_INDEX = VERIFY_STEPS.indexOf('evidence') + 1;
const STEP_LABELS = {
  'code-review': 'code review', 'security-review': 'security review', 'acceptance-review': 'acceptance review',
  trace: 'acceptance criteria', policy: 'policy review', 'write-up': 'write-up',
};
/** `review` is the acceptance review's name from before SPEC-0156: old skill texts and progress files use it. */
const stepName = s => (s === 'review' ? 'acceptance-review' : s);
/** One of the agent's verify steps; own keys only, so `constructor` or `__proto__` is not a step. */
const isAgentStep = s => typeof s === 'string' && Object.hasOwn(STEP_LABELS, s);
const progressFile = t => path.join(t.dir, 'evidence', 'progress.json');
function readProgress(t) {
  const p = readJsonSafe(progressFile(t));     // null when absent or half-written
  return p && typeof p === 'object' && !Array.isArray(p) ? p : null;
}
/** Best effort: showing progress must never fail the run (a reader may hold the file open on Windows). */
function writeProgress(t, p) {
  try {
    fs.mkdirSync(path.dirname(progressFile(t)), { recursive: true });
    fs.writeFileSync(progressFile(t), JSON.stringify(p, null, 2) + '\n');
  } catch { /* not shown; the run goes on */ }
}
/** Ends an announced verify step: the ticket left the verify stage. */
function clearAgentStep(t) {
  const p = readProgress(t);
  if (p?.agentStep) { delete p.agentStep; writeProgress(t, p); }
}
function alive(pid) {
  if (!Number.isInteger(pid) || pid <= 0) return false;
  try { process.kill(pid, 0); return true; } catch (e) { return e.code === 'EPERM'; }
}
function median(xs) {
  if (!xs?.length) return null;
  const s = [...xs].sort((a, b) => a - b), mid = Math.floor(s.length / 2);
  return s.length % 2 ? s[mid] : Math.round((s[mid - 1] + s[mid]) / 2);
}
/** A folder that every checkout of this repository shares and git does not see. */
function sharedDir(name) {
  const common = (git(['rev-parse', '--git-common-dir'], { allowFail: true }) || '').trim();
  return common ? path.join(path.resolve(ROOT, common), name) : path.join(os.tmpdir(), `${name}-${sha(ROOT)}`);
}
// How long each verify command took (SPEC-0164): a folder per command, a file per execution, so that two
// runs never write the same file. The names sort by end time.
const HISTORY_KEEP = 50;
const HISTORY_USED = 5;
const historyDir = (module, command) => path.join(sharedDir('spec-verify-durations'), sha(`${module}\0${command}`));
const historyFiles = dir => fs.readdirSync(dir).filter(f => f.endsWith('.json')).sort().reverse();   // newest first
/** Best effort, like the progress: the history must never fail a verification. */
function recordDuration({ module, command, seconds, exitCode }) {
  try {
    const dir = historyDir(module, command), at = new Date();
    fs.mkdirSync(dir, { recursive: true });
    const name = `${at.getTime()}-${process.pid}-${crypto.randomBytes(4).toString('hex')}.json`;
    fs.writeFileSync(path.join(dir, name), JSON.stringify({ module, command, seconds, exitCode, endedAt: at.toISOString() }) + '\n');
    for (const f of historyFiles(dir).slice(HISTORY_KEEP)) fs.rmSync(path.join(dir, f), { recursive: true, force: true });
  } catch { /* no estimate from this run */ }
}
/** Did this recorded execution pass, with a time that can be used? */
const isSample = c => c && typeof c === 'object' && c.exitCode === 0 && Number.isFinite(c.seconds) && c.seconds >= 0;
/** Seconds of the latest successful executions of a command, newest first. */
function latestDurations(module, command) {
  const found = [];
  try {
    const dir = historyDir(module, command);
    for (const f of historyFiles(dir)) {
      const e = readJsonSafe(path.join(dir, f));
      if (isSample(e) && found.push(e.seconds) === HISTORY_USED) break;
    }
  } catch { /* no history */ }
  return found;
}
/** The same from the tickets' last-run.json files, for a command without history. A reused entry repeats an earlier run. */
function ticketDurations() {
  const runs = ticketDirs(true).map(d => readJsonSafe(path.join(d, 'evidence', 'last-run.json'))).filter(r => r && Array.isArray(r.commands))
    .sort((a, b) => String(b.ranAt).localeCompare(String(a.ranAt)));
  const samples = new Map();   // "module\0command" → seconds, newest first
  for (const run of runs) {
    for (const c of run.commands) {
      if (!isSample(c) || c.reused === true) continue;
      const key = `${c.module}\0${c.command}`;
      if (!samples.has(key)) samples.set(key, []);
      if (samples.get(key).length < 20) samples.get(key).push(c.seconds);
    }
  }
  return (module, command) => samples.get(`${module}\0${command}`);
}
/** How long a command is expected to take: the median of its latest successful executions, or null. */
function expectedDurations() {
  let fromTickets;
  return (module, command) => {
    const latest = latestDurations(module, command);
    return median(latest.length ? latest : (fromTickets ??= ticketDurations())(module, command));
  };
}
function fmtDuration(s) {
  if (!Number.isFinite(s)) return '?';
  if (s < 60) return `${s}s`;
  if (s < 3600) return `${Math.floor(s / 60)}m${String(s % 60).padStart(2, '0')}s`;
  return `${Math.floor(s / 3600)}h${String(Math.floor(s / 60) % 60).padStart(2, '0')}m`;
}
/** The `verify` field of status and list: where a verification is, or null without a progress file. */
function verifyProgress(t) {
  const p = readProgress(t);
  if (!p) return null;
  const nowMs = Date.now();
  const since = iso => (iso && Number.isFinite(Date.parse(iso)) ? Math.max(0, Math.round((nowMs - Date.parse(iso)) / 1000)) : null);
  let state = ['queued', 'running', 'passed', 'failed'].includes(p.state) ? p.state : 'none';
  const inQueue = state === 'queued';   // also when the waiting run was interrupted
  if (['queued', 'running'].includes(state) && !alive(p.pid)) state = 'interrupted';
  const inRun = !inQueue && ['running', 'interrupted'].includes(state);
  const commands = (Array.isArray(p.commands) ? p.commands : []).map(c => ({
    index: c.index, module: c.module, command: c.command, log: c.log,
    expectedSeconds: c.expectedSeconds ?? null, exitCode: c.exitCode ?? null, seconds: c.seconds ?? null, startedAt: c.startedAt ?? null,
  }));
  // Several commands can run at once (SPEC-0155); a progress file from before that knows only `current`.
  const runningIdx = Array.isArray(p.running) ? p.running : p.current != null ? [p.current] : [];
  const runningCmds = inRun ? runningIdx.map(i => commands.find(c => c.index === i)).filter(Boolean).sort((a, b) => a.index - b.index) : [];
  const cur = runningCmds[0] ?? null;
  const runningJson = c => ({
    index: c.index, total: commands.length, module: c.module, command: c.command, startedAt: c.startedAt,
    elapsedSeconds: state === 'running' ? since(c.startedAt) : null, expectedSeconds: c.expectedSeconds, log: c.log,
  });
  const agent = !inRun && !inQueue && t.meta.status === 'verify' && isAgentStep(stepName(p.agentStep?.step)) ? p.agentStep : null;
  const step = inRun ? (p.phase === 'commands' ? 'commands' : 'policy-check') : agent ? stepName(agent.step) : null;
  const stepStartedAt = inRun ? p.startedAt ?? null : agent ? agent.startedAt ?? null : null;
  return {
    state,
    startedAt: p.startedAt ?? null,
    endedAt: p.endedAt ?? null,
    queue: inQueue ? { behind: asText(p.queue?.behind), module: asText(p.queue?.module) } : null,
    waitedSeconds: state === 'queued' ? since(p.queuedAt) : null,
    step,
    stepIndex: step ? (inRun ? RUN_INDEX : VERIFY_STEPS.indexOf(step) + 1) : null,
    stepTotal: step ? VERIFY_STEPS.length : null,
    stepStartedAt,
    stepElapsedSeconds: step ? since(stepStartedAt) : null,
    note: agent ? asText(agent.note) : '',
    command: cur ? runningJson(cur) : null,
    running: runningCmds.map(runningJson),
    reusedModules: Array.isArray(p.reusedModules) ? p.reusedModules.filter(m => typeof m === 'string') : [],
    commands: commands.map(({ startedAt, ...c }) => c),
  };
}
/** The `verify:` line of `spec status`, or '' when there is nothing in progress to show. */
function verifyLine(v) {
  if (!v) return '';
  const what = c => `command ${c.index} of ${c.total}: [${c.module}] ${c.command}`;
  const utc = iso => (iso ? `${iso.slice(11, 16)} UTC` : 'at an unknown time');
  const running = v.running?.length ? v.running : v.command ? [v.command] : [];
  // "commands 1 and 3 of 6", "commands 1, 2 and 3 of 6"
  const several = cs => `commands ${cs.length > 2 ? `${cs.slice(0, -1).map(c => c.index).join(', ')} and ${cs.at(-1).index}` : cs.map(c => c.index).join(' and ')} of ${cs[0].total}: `;
  const estimate = c => (c.expectedSeconds == null ? ', no earlier run to estimate from' : ` of about ${fmtDuration(c.expectedSeconds)}`);
  if (v.queue) {
    const behind = `queued behind ${v.queue.behind} (${v.queue.module})`;
    return v.state === 'interrupted' ? `interrupted while ${behind}; the run's process is gone` : `${behind}, ${fmtDuration(v.waitedSeconds)}`;
  }
  if (v.state === 'interrupted') {
    if (running.length > 1) {
      return `interrupted at ${several(running)}${running.map(c => `[${c.module}] ${c.command}, started ${utc(c.startedAt)}`).join('; ')}; the run's process is gone`;
    }
    return `interrupted at ${running[0] ? `${what(running[0])}, started ${utc(running[0].startedAt)}` : `the policy check, started ${utc(v.startedAt)}`}; the run's process is gone`;
  }
  if (v.state === 'running') {
    if (!running.length) return `running, step ${v.stepIndex} of ${v.stepTotal} — policy check, ${fmtDuration(v.stepElapsedSeconds)}`;
    if (running.length > 1) {
      return `running, step ${v.stepIndex} of ${v.stepTotal} — ${several(running)}`
        + running.map(c => `[${c.module}] ${c.command}, ${fmtDuration(c.elapsedSeconds)}${estimate(c)} (${c.log})`).join('; ');
    }
    const c = running[0];
    return `running, step ${v.stepIndex} of ${v.stepTotal} — ${what(c)}, ${fmtDuration(c.elapsedSeconds)}${estimate(c)} (${c.log})`;
  }
  if (!v.step) return '';
  return `step ${v.stepIndex} of ${v.stepTotal} — ${STEP_LABELS[v.step]}${v.note ? `: ${v.note}` : ''}, ${fmtDuration(v.stepElapsedSeconds)}`
    + (['passed', 'failed'].includes(v.state) ? ` (run ${v.state})` : '');
}
function activeTickets() { return ticketDirs(false).map(tryLoadTicket).filter(r => r.ticket).map(r => r.ticket); }
// `gate --draft <file>`: that document's content comes from stdin instead of disk; nothing is written.
let DRAFT = null;
function doc(t, stage) {
  if (DRAFT && DOCS[stage] === DRAFT.file) return DRAFT.content;
  return read(path.join(t.dir, DOCS[stage]));
}

/** The tickets a reference names: by id number, or by a part of the folder name. */
function findTickets(ref, all) {
  const num = String(ref).match(ID_REF);
  return num
    ? all.filter(t => idNumber(t.id) === parseInt(num[1], 10))
    : all.filter(t => path.basename(t.dir).toLowerCase().includes(String(ref).toLowerCase()));
}

function resolveTicket(ref, { includeArchive = false } = {}) {
  const all = ticketDirs(includeArchive).map(tryLoadTicket).filter(r => r.ticket).map(r => r.ticket);
  if (!ref) {
    const active = all.filter(t => !t.archived && t.meta.status !== 'done');
    if (active.length === 1) return active[0];
    fail(active.length ? `Several active tickets, name one: ${active.map(t => t.id).join(', ')}` : 'No active ticket.');
  }
  const hits = findTickets(ref, all);
  if (hits.length !== 1) fail(hits.length ? `"${ref}" matches several tickets: ${hits.map(t => t.id).join(', ')}` : `No ticket matches "${ref}".`);
  return hits[0];
}

function acceptanceCriteria(t) {
  const ac = stripComments(section(doc(t, 'proposal'), 'Acceptance Criteria'));
  return [...ac.matchAll(/\*\*(AC-\d+)\*\*/g)].map(m => m[1]);
}

function policies() {
  return [...fs.readFileSync(POLICIES_MD, 'utf8').matchAll(/^###\s+(P-\d+)\s+[—–-]\s+(.+?)\s*$/gm)]
    .map(m => ({ id: m[1], title: m[2] }));
}

function parseTasks(md) {
  return blocks(stripComments(md || ''), /^\s*-\s*\[[ xX]\]\s*\*\*(T-\d+)\*\*/).map(([id, text]) => ({
    id,
    text,
    done: /^\s*-\s*\[[xX]\]/.test(text),
    acs: unique(text.match(/AC-\d+/g) || []),
  }));
}

function designPolicyRows(t) {
  return new Map(tableRows(section(stripComments(doc(t, 'design')), 'Policy Compliance'), /^P-\d+$/)
    .map(c => [clean(c[0]), c]));
}

function designExceptions(t) {
  return [...designPolicyRows(t)].filter(([, c]) => clean(c[2]).toLowerCase() === 'exception').map(([id]) => id);
}

function verifyModules(t) {
  return unique(t.meta.modules.flatMap(m => [m, ...(CONFIG.modules[m]?.impacts || [])]));
}

function unknownModules(mods) { return mods.filter(m => !CONFIG.modules[m]); }

// Evidence per module (SPEC-0155): last-run.json keeps, for each module, the fingerprint of its own
// files and the commands it ran, so a re-run can reuse the modules that did not change.
const moduleCommands = m => CONFIG.modules[m]?.verify || [];
const sameList = (a, b) => Array.isArray(a) && Array.isArray(b) && a.length === b.length && a.every((x, i) => x === b[i]);
/** The modules of this run whose `impacts` name m: they run, and end, before m. */
const producersIn = (mods, m) => mods.filter(p => p !== m && (CONFIG.modules[p]?.impacts || []).includes(m));
/** How many modules may run at once: `verify.concurrency`, 2 when unset, 1 when not a whole number ≥ 1. */
function verifyConcurrency() {
  const n = CONFIG.verify?.concurrency;
  if (n === undefined) return 2;
  return Number.isInteger(n) && n >= 1 ? n : 1;
}
/** A last-run.json with per-module records; one without them was written before SPEC-0155. */
const perModuleEvidence = ev => Boolean(ev && ev.moduleRuns && typeof ev.moduleRuns === 'object' && !Array.isArray(ev.moduleRuns));
/** Whether evidence still matches the code: per module, or as one fingerprint for a legacy file. */
function evidenceFreshness(ev) {
  const mods = Array.isArray(ev?.modules) ? ev.modules : [];
  if (!perModuleEvidence(ev)) {
    const fresh = ev?.fingerprint === fingerprint(mods);
    return { fresh, staleModules: fresh ? [] : [...mods], legacy: true };
  }
  const staleModules = mods.filter(m => {
    const r = ev.moduleRuns[m];
    return !r || r.fingerprint !== fingerprint([m]) || !sameList(r.commands, moduleCommands(m));
  });
  return { fresh: staleModules.length === 0, staleModules, legacy: false };
}

/** A module's folders, repository-relative with `/`: its own name plus its `cwd` when configured
 *  (oms-ui → oms-ui, oms-ui/frontend; spec-tooling → spec-tooling, specs/tools). A folder outside the
 *  repository starts with `..`. Used by the evidence fingerprint and the early hook rules (SPEC-0112). */
function moduleFolders(m) {
  return unique([m, CONFIG.modules[m]?.cwd ?? m].map(d => path.relative(ROOT, path.resolve(ROOT, d)).replace(/\\/g, '/')));
}

/** Why an entry of a module's `inputs` is not usable, or null. */
function inputError(entry) {
  if (typeof entry !== 'string' || !entry.trim()) return 'is not a path';
  if (path.isAbsolute(entry)) return 'is not relative to the repository';
  const rel = path.relative(ROOT, path.resolve(ROOT, entry));
  return rel === '..' || rel.startsWith(`..${path.sep}`) || path.isAbsolute(rel) ? 'is outside the repository' : null;
}

/** The files and folders outside its own folders that a module's commands read (SPEC-0163),
 *  repository-relative with `/`. Unusable entries are left out; `spec verify` reports them. */
function moduleInputs(m) {
  const inputs = CONFIG.modules[m]?.inputs;
  return (Array.isArray(inputs) ? inputs : []).filter(e => !inputError(e))
    .map(e => path.relative(ROOT, path.resolve(ROOT, e)).replace(/\\/g, '/') || '.');
}

/** Fails on the first unusable `inputs` setting of the given modules. */
function checkInputs(mods) {
  for (const m of mods) {
    const inputs = CONFIG.modules[m]?.inputs;
    if (inputs === undefined) continue;
    const where = `(specs/config.json → modules.${m}.inputs)`;
    if (!Array.isArray(inputs)) fail(`module ${m}: inputs ${JSON.stringify(inputs)} is not a list of paths ${where}`);
    for (const e of inputs) {
      const why = inputError(e);
      if (why) fail(`module ${m}: input ${JSON.stringify(e)} ${why} ${where}`);
    }
  }
}

/** Content hash of every tracked or untracked (non-ignored) file in the given modules and their inputs.
 *  Independent of commits and line endings, so evidence stays valid across `git commit`. */
function fingerprint(mods) {
  // Each module's folder: its `cwd` when configured, else its name (SPEC-0086 review). A folder
  // outside this repository (e.g. `../developer-cockpit`) is listed by its own git.
  // Ticket folders (documents, evidence) are never part of a module's code: a module at the
  // repository root would otherwise go stale the moment verify writes its own evidence.
  const notTickets = [':(exclude)specs/changes', ':(exclude)specs/archive'];
  const h = crypto.createHash('sha256');
  for (const m of unique(mods).sort()) {
    // The module's own folder when the repository has one (oms-ui: frontend and Java backend), plus
    // its cwd (spec-tooling → specs/tools, a sibling checkout, '.').
    const dirs = moduleFolders(m).map(d => path.resolve(ROOT, d))
      .filter(d => fs.existsSync(d) && fs.statSync(d).isDirectory());
    const files = new Map(); // shown path → absolute path, so overlapping folders count each file once
    for (const dir of dirs) {
      const rel = path.relative(ROOT, dir).replace(/\\/g, '/');
      const inside = !rel.startsWith('..') && !path.isAbsolute(rel);
      const listed = inside
        ? git(['ls-files', '-z', '-co', '--exclude-standard', '--', rel || '.', ...notTickets], { allowFail: true })
        : spawnSync('git', ['-C', dir, 'ls-files', '-z', '-co', '--exclude-standard', '--', '.', ...notTickets], { encoding: 'utf8', maxBuffer: 512 * 1024 * 1024 }).stdout;
      for (const f of nulSeparated(listed)) files.set(inside ? f : `${rel}/${f}`, path.join(inside ? ROOT : dir, f));
    }
    const inputs = moduleInputs(m);
    if (inputs.length) {
      const listed = git(['ls-files', '-z', '-co', '--exclude-standard', '--', ...inputs.map(p => `:(literal)${p}`), ...notTickets], { allowFail: true });
      for (const f of nulSeparated(listed)) files.set(f, path.join(ROOT, f));
    }
    h.update(`module ${m}\0`);
    for (const [shown, p] of [...files].sort(([a], [b]) => (a < b ? -1 : a > b ? 1 : 0))) {
      if (!fs.existsSync(p) || !fs.statSync(p).isFile()) continue;
      h.update(shown + '\0');
      h.update(fs.readFileSync(p).toString('latin1').replace(/\r/g, ''));
      h.update('\0');
    }
  }
  return h.digest('hex').slice(0, 16);
}

// ---------------------------------------------------------------------------------------------
// Gates

function checkDoc(r, t, stage, required) {
  const md = doc(t, stage);
  if (md == null) { r.errors.push(`${DOCS[stage]} is missing`); return null; }
  const ph = placeholderLines(md);
  if (ph.length) {
    const inSections = [...sections(md)].filter(([, text]) => PLACEHOLDER.test(text)).map(([name]) => `## ${name}`);
    r.errors.push(`${DOCS[stage]}: template placeholders left on line(s) ${ph.slice(0, 8).join(', ')}${ph.length > 8 ? ', …' : ''}`
      + (inSections.length ? ` (${inSections.join(', ')})` : ''));
  }
  for (const name of required) {
    const s = section(md, name);
    if (s == null) r.errors.push(`${DOCS[stage]}: section "## ${name}" is missing`);
    else if (!stripComments(s).trim()) r.errors.push(`${DOCS[stage]}: section "## ${name}" is empty`);
  }
  return md;
}

/**
 * Why the diff needs a security review: it touches a path of `reviews.securityPaths` (config.json), or it
 * cannot be read. Null when it needs none. Both names of a moved file count.
 */
function securityReviewReason(base = CONFIG.baseBranch) {
  const globs = CONFIG.reviews?.securityPaths ?? [];
  if (!globs.length) return null;
  const mb = (git(['merge-base', base, 'HEAD'], { allowFail: true }) || '').trim();
  if (!mb) return `the changes since "${base}" cannot be read`;
  const touched = changedFiles(mb).flatMap(f => [f.path, f.from]).find(p => p && matchAny(globs, p));
  return touched ? `${touched} is security-relevant` : null;
}

/** The record of the reviews in verification.md (SPEC-0156). It checks what is written, not that a review ran. */
function checkReviews(r, body, { base, recheck }) {
  const text = section(body, 'Reviews');
  if (!text?.trim()) return;   // checkDoc has reported it
  const error = msg => r.errors.push(`verification.md: ${msg}`);
  // Every table row that is not a header, a separator or a review counts as a finding, so that one with a
  // mistyped id is refused instead of ignored.
  const table = tableRows(text, /^(?!(review|finding|:?-+:?)$)/i).filter(c => c.some(clean));
  const isReview = c => REVIEWS.includes(clean(c[0]));
  const findings = table.filter(c => !isReview(c))
    .map(c => ({ id: clean(c[0]), source: clean(c[1]), resolution: clean(c[3]).toLowerCase(), notes: clean(c[4]) }));
  // A finding written as a bullet or a heading, or in a second section, would otherwise go unseen.
  if ((body.match(/^##\s+Reviews\b/gim) ?? []).length > 1) error('more than one "## Reviews" section; record every round in one');
  unique(text.match(/\bF-\d+\b/g) ?? []).filter(id => !findings.some(f => f.id === id)).forEach(id => error(`${id} is mentioned but has no row in the findings table`));
  dupes(findings.map(f => f.id).filter(id => /^F-\d+$/.test(id))).forEach(id => error(`${id} is listed more than once`));
  for (const f of findings) {
    if (!/^F-\d+$/.test(f.id)) { error(`finding "${f.id}" needs an id of the form F-1`); continue; }
    if (!REVIEWS.includes(f.source)) error(`${f.id} has no valid source (${REVIEWS.join(', ')})`);
    if (!['fixed', 'rejected'].includes(f.resolution)) error(`${f.id} has no resolution (fixed or rejected)`);
    else if (f.resolution === 'rejected' && !/[\p{L}\p{N}]/u.test(f.notes)) error(`${f.id} is rejected without a reason`);
  }
  for (const name of REVIEWS) {
    const [row, ...more] = table.filter(c => clean(c[0]) === name);
    if (more.length) { error(`${name} has more than one row`); continue; }
    const ran = row && /^yes(\s*\(.+\))?$/i.test(clean(row[1]));
    const reason = name === 'security-review' && !ran && !recheck ? securityReviewReason(base) : null;
    if (reason) { error(`security-review is required: ${reason}`); continue; }
    if (!row) { error(`Reviews has no row for ${name}`); continue; }
    if (name !== 'security-review') {
      if (!ran) error(`${name} did not run (Ran must be yes, or yes with a remark in brackets)`);
    } else if (!ran) {
      if (!/^n\/a\b.*[\p{L}\p{N}]/iu.test(clean(row[1]))) error('security-review must be yes or n/a with a reason');
    }
    const listed = findings.filter(f => f.source === name && /^F-\d+$/.test(f.id)).length;
    const stated = clean(row[2]);
    if (!/^\d+$/.test(stated)) error(`${name} states no number of findings`);
    else if (Number(stated) !== listed) error(`${name} states ${stated} finding(s) but ${listed} are listed`);
  }
}

function dupes(xs) { return unique(xs.filter((x, i) => xs.indexOf(x) !== i)); }

const GATES = {
  proposal(t, r) {
    const goal = section(t.body, 'Goal');
    if (!goal || PLACEHOLDER.test(goal) || !stripComments(goal).trim()) {
      r.errors.push('ticket.md: the Goal is empty. The requester states it; the agent cannot invent it.');
    }
    const md = checkDoc(r, t, 'proposal', PROPOSAL_SECTIONS);
    if (!md) return;
    const ids = acceptanceCriteria(t);
    if (!ids.length) r.errors.push('proposal.md: no acceptance criteria (format: - **AC-1** — Given …, when …, then …)');
    dupes(ids).forEach(id => r.errors.push(`proposal.md: ${id} is defined more than once`));
    for (const [id, text] of blocks(stripComments(section(md, 'Acceptance Criteria')), /\*\*(AC-\d+)\*\*/)) {
      if (!(/\bgiven\b/i.test(text) && /\bwhen\b/i.test(text) && /\bthen\b/i.test(text))) {
        r.warnings.push(`${id} is not in Given/When/Then form; make sure it is objectively testable`);
      }
    }
    for (const q of stripComments(section(md, 'Open Questions')).match(/^\s*[-*]\s*\[open\].*$/gim) || []) {
      r.errors.push(`proposal.md: unresolved question: ${q.trim()}`);
    }
    if (!t.meta.modules.length) r.errors.push(`ticket has no modules: run \`${CLI} set ${t.id} modules ${Object.keys(CONFIG.modules)[0] ?? '<module>'},…\``);
    unknownModules(t.meta.modules).forEach(m => r.errors.push(`unknown module "${m}" (see specs/config.json)`));
  },

  design(t, r) {
    const md = checkDoc(r, t, 'design', DESIGN_SECTIONS);
    if (!md) return;
    const testStrategy = stripComments(section(md, 'Test Strategy'));
    for (const id of acceptanceCriteria(t)) {
      if (!new RegExp(`\\b${id}\\b`).test(testStrategy)) r.errors.push(`design.md: ${id} has no entry in Test Strategy`);
    }
    const rows = designPolicyRows(t);
    for (const p of policies()) {
      const row = rows.get(p.id);
      if (!row) { r.errors.push(`design.md: Policy Compliance has no row for ${p.id} (${p.title})`); continue; }
      const status = clean(row[2]).toLowerCase();
      const note = clean(row[3]);
      if (!['comply', 'n/a', 'exception'].includes(status)) {
        r.errors.push(`design.md: ${p.id} status must be comply, n/a or exception (found "${clean(row[2])}")`);
      } else if (status !== 'comply' && !note) {
        r.errors.push(`design.md: ${p.id} is ${status} without a justification`);
      }
      if (status === 'exception') r.exceptions.push(p.id);
    }
    if (r.exceptions.length) r.warnings.push(`policy exceptions declared (${r.exceptions.join(', ')}): human approval required`);
  },

  plan(t, r) {
    const md = checkDoc(r, t, 'plan', ['Tasks']);
    if (!md) return;
    const tasks = parseTasks(md);
    if (!tasks.length) r.errors.push('tasks.md: no tasks (format: - [ ] **T-1** summary (AC-1))');
    dupes(tasks.map(x => x.id)).forEach(id => r.errors.push(`tasks.md: ${id} is defined more than once`));
    for (const task of tasks) {
      if (!/^\s*-\s*verify:/im.test(task.text)) r.errors.push(`tasks.md: ${task.id} has no "verify:" line`);
      if (!task.acs.length) r.warnings.push(`${task.id} traces to no acceptance criterion`);
    }
    const covered = new Set(tasks.flatMap(x => x.acs));
    for (const id of acceptanceCriteria(t)) if (!covered.has(id)) r.errors.push(`tasks.md: no task covers ${id}`);
  },

  implement(t, r, opts) {
    const tasks = parseTasks(doc(t, 'plan'));
    if (!tasks.length) r.errors.push('tasks.md has no tasks');
    tasks.filter(x => !x.done).forEach(x => r.errors.push(`tasks.md: ${x.id} is not done`));
    if (opts.skipPolicy) return;
    const pc = policyCheck({ base: opts.base });
    pc.errors.forEach(e => r.errors.push(`policy ${e}`));
    pc.warnings.forEach(w => r.warnings.push(`policy ${w}`));
  },

  verify(t, r, opts) {
    // A ticket that passed this gate before SPEC-0156 has `## Independent Review`; `spec ci` still accepts it.
    const written = doc(t, 'verify') ?? '';
    const oldForm = opts.recheck && section(written, 'Reviews') == null && section(written, 'Independent Review') != null;
    const md = checkDoc(r, t, 'verify', oldForm ? VERIFY_SECTIONS.map(s => (s === 'Reviews' ? 'Independent Review' : s)) : VERIFY_SECTIONS);
    if (!md) return;
    const body = stripComments(md);
    if (!oldForm) checkReviews(r, body, opts);
    const acRows = new Map(tableRows(section(body, 'Acceptance Criteria Results'), /AC-\d+/)
      .map(c => [clean(c[0]).match(/AC-\d+/)[0], c]));
    for (const id of acceptanceCriteria(t)) {
      const row = acRows.get(id);
      if (!row) { r.errors.push(`verification.md: no result row for ${id}`); continue; }
      const result = clean(row[row.length - 1]).toUpperCase();
      if (result !== 'PASS') r.errors.push(`verification.md: ${id} is ${result || 'not assessed'}`);
      if (row.length < 3 || !clean(row[2])) r.errors.push(`verification.md: ${id} has no evidence`);
    }
    const declared = new Set(designExceptions(t));
    const pRows = new Map(tableRows(section(body, 'Policy Review'), /^P-\d+$/).map(c => [clean(c[0]), c]));
    for (const p of policies()) {
      const row = pRows.get(p.id);
      if (!row) { r.errors.push(`verification.md: Policy Review has no row for ${p.id}`); continue; }
      const result = clean(row[2]).toUpperCase();
      if (!['PASS', 'N/A', 'EXCEPTION'].includes(result)) r.errors.push(`verification.md: ${p.id} result must be PASS, N/A or EXCEPTION (found "${clean(row[2])}")`);
      else if (result !== 'PASS' && !clean(row[3])) r.errors.push(`verification.md: ${p.id} is ${result} without notes`);
      if (result === 'EXCEPTION' && !declared.has(p.id)) r.errors.push(`verification.md: ${p.id} exception was not declared and approved in the design`);
    }
    const verdict = (section(body, 'Verdict') || '').match(/Verdict:\s*\**\s*(GOAL\s+(?:NOT\s+)?MET)/i);
    if (!verdict) r.errors.push('verification.md: missing "Verdict: GOAL MET"');
    else if (/NOT/i.test(verdict[1])) r.errors.push('verification.md: verdict is GOAL NOT MET');
    const ev = readJsonSafe(path.join(t.dir, 'evidence', 'last-run.json'));
    if (!ev) r.errors.push(`no automated evidence: run \`${CLI} verify ${t.id}\``);
    else {
      if (ev.result !== 'pass') r.errors.push(`latest \`spec verify\` failed (${ev.ranAt})`);
      const missing = verifyModules(t).filter(m => !(ev.modules || []).includes(m));
      if (missing.length) r.errors.push(`evidence does not cover module(s) ${missing.join(', ')}: re-run \`spec verify\``);
      else if (opts.freshness !== false) {
        const f = evidenceFreshness(ev);
        if (!f.fresh) {
          r.errors.push(f.legacy
            ? 'evidence is stale: code changed after the last `spec verify`; re-run it'
            : `evidence is stale for module(s) ${f.staleModules.join(', ')}: they changed after the last \`spec verify\`; re-run it`);
        }
      }
    }
  },
};

function runGate(t, stage, opts = {}) {
  const r = { errors: [], warnings: [], exceptions: [] };
  if (GATES[stage]) GATES[stage](t, r, opts);
  return r;
}

function printGate(t, stage, r) {
  console.log(`${t.id} gate "${stage}": ${r.errors.length ? 'FAIL' : 'PASS'}`);
  r.errors.forEach(e => console.log(`  ERROR ${e}`));
  r.warnings.forEach(w => console.log(`  WARN  ${w}`));
}

function approvalRequired(stage, r) {
  return CONFIG.approvals?.[stage] === true || (stage === 'design' && r.exceptions.length > 0);
}

// ---------------------------------------------------------------------------------------------
// Policy check

function changedFiles(base) {
  const out = new Map();
  for (const l of nonEmptyLines(git(['-c', 'core.quotepath=off', 'diff', '--name-status', '-M', base]))) {
    const parts = l.split('\t');
    const p = parts[parts.length - 1];
    out.set(p, { path: p, status: parts[0][0], ...(parts.length > 2 && { from: parts[1] }) });
  }
  for (const p of nonEmptyLines(git(['-c', 'core.quotepath=off', 'ls-files', '--others', '--exclude-standard']))) {
    out.set(p, { path: p, status: '?' });
  }
  return [...out.values()];
}

function parseAddedLines(diff) {
  const out = [];
  let n = 0;
  for (const l of diff.split(/\r?\n/)) {
    const h = l.match(/^@@ -\d+(?:,\d+)? \+(\d+)(?:,\d+)? @@/);
    if (h) { n = Number(h[1]); continue; }
    if (l.startsWith('+') && !l.startsWith('+++')) out.push([n++, l.slice(1)]);
  }
  return out;
}

/** One `git diff -U0` for the whole tree, split per file: a git process per changed file costs
 *  ~80 ms each on Windows, which made `status` of an implement/verify ticket take seconds.
 *  No rename detection, so a renamed file counts as all-new, as a per-path diff would see it. */
const diffCache = new Map();
function diffsByFile(base) {
  if (diffCache.has(base)) return diffCache.get(base);
  const byFile = new Map();
  const text = git(['-c', 'core.quotepath=off', 'diff', '-U0', '--no-color', '--no-ext-diff', base], { allowFail: true }) || '';
  for (const section of text.split(/^(?=diff --git )/m)) {
    const target = section.match(/^\+\+\+ b\/(.*?)\r?$/m);
    if (target) byFile.set(target[1], section);
  }
  diffCache.set(base, byFile);
  return byFile;
}

function addedLines(base, f) {
  if (!base || f.status === '?' || f.status === 'A') {
    const txt = read(path.join(ROOT, f.path));
    return txt == null ? [] : txt.split(/\r?\n/).map((l, i) => [i + 1, l]);
  }
  const section = diffsByFile(base).get(f.path);
  // Not in the combined diff (binary, mode-only, or a path git quoted): ask git for that file alone.
  return parseAddedLines(section ?? (git(['diff', '-U0', base, '--', f.path], { allowFail: true }) || ''));
}

function policyCheck({ base = CONFIG.baseBranch, all = false }) {
  const rules = readJson(RULES_JSON).rules;
  const res = { errors: [], warnings: [], scope: '' };
  let files, mb = null;
  if (all) {
    files = nonEmptyLines(git(['-c', 'core.quotepath=off', 'ls-files', '-co', '--exclude-standard'])).map(p => ({ path: p, status: 'A' }));
    res.scope = 'all files';
  } else {
    mb = (git(['merge-base', base, 'HEAD'], { allowFail: true }) || '').trim() || base;
    files = changedFiles(mb);
    res.scope = `changes since ${base} (merge-base ${mb.slice(0, 8)})`;
  }
  files = files.filter(f => !f.path.startsWith('specs/'));
  const present = files.filter(f => f.status !== 'D');
  const cache = new Map();
  const added = f => { if (!cache.has(f.path)) cache.set(f.path, addedLines(mb, f)); return cache.get(f.path); };

  for (const rule of rules) {
    const inScope = f => matchAny(rule.paths || [], f.path) && !matchAny(rule.allow || [], f.path);
    const sink = rule.severity === 'warn' ? res.warnings : res.errors;
    const report = (where, detail = '') => sink.push(`[${rule.id} ${rule.policy}] ${where}: ${rule.message}${detail}`);
    switch (rule.type) {
      case 'forbid-path':
        present.filter(inScope).forEach(f => report(f.path));
        break;
      case 'forbid-pattern': {
        const re = new RegExp(rule.pattern, rule.flags || '');
        for (const f of present.filter(inScope)) {
          for (const [n, text] of added(f)) if (re.test(text)) report(`${f.path}:${n}`, ` → ${text.trim().slice(0, 120)}`);
        }
        break;
      }
      case 'immutable':
        if (!all) files.filter(f => 'MDR'.includes(f.status) && inScope(f)).forEach(f => report(f.path));
        break;
      case 'warn-on-change':
        if (!all) files.filter(inScope).forEach(f => report(f.path));
        break;
      case 'require-change':
        if (!all) {
          for (const m of unique(present.filter(inScope).map(f => f.path.split('/')[0]))) {
            const want = (rule.then || []).map(g => g.replaceAll('{module}', m));
            if (!files.some(f => matchAny(want, f.path))) report(m);
          }
        }
        break;
      default:
        res.errors.push(`unknown rule type "${rule.type}" in ${rule.id}`);
    }
  }
  return res;
}

function printPolicy(pc) {
  console.log(`Policy check (${pc.scope}): ${pc.errors.length ? 'FAIL' : 'PASS'}`);
  pc.errors.forEach(e => console.log(`  ERROR ${e}`));
  pc.warnings.forEach(w => console.log(`  WARN  ${w}`));
}

// ---------------------------------------------------------------------------------------------
// Commands

function cmdNew(args, opts) {
  const title = args.join(' ').trim();
  if (!title) fail(`usage: ${CLI} new "<title>" [--type feature] [--goal "<goal>"] [--modules a,b] [--slug s]`);
  const type = opts.type || 'feature';
  if (!CONFIG.types.includes(type)) fail(`type must be one of ${CONFIG.types.join(', ')}`);
  const modules = typeof opts.modules === 'string' ? opts.modules.split(',').map(s => s.trim()).filter(Boolean) : [];
  if (unknownModules(modules).length) fail(`unknown module(s) ${unknownModules(modules).join(', ')}; see specs/config.json`);

  const max = Math.max(0, ...ticketDirs(true).map(d => idNumber(path.basename(d).slice(0, PREFIX.length + 5))));
  const id = `${PREFIX}-${String(max + 1).padStart(4, '0')}`;
  const slug = String(opts.slug || title).toLowerCase().replace(/[^a-z0-9]+/g, '-').replace(/^-+|-+$/g, '').slice(0, 40).replace(/-+$/, '');
  const dir = path.join(CHANGES, `${id}-${slug}`);
  const ps = policies();
  const vars = {
    ID: id,
    TITLE: title.replace(/\r?\n/g, ' '),
    TYPE: type,
    DATE: today(),
    MODULES: modules.join(', '),
    OWNER: opts.owner || gitUser(),
    GOAL: typeof opts.goal === 'string' && opts.goal.trim()
      ? opts.goal.trim()
      : '<!-- FILL (requester): what you want achieved and how you will judge that it is done. -->',
    POLICY_ROWS: ps.map(p => `| ${p.id} | ${p.title} | <!-- FILL --> | |`).join('\n'),
    POLICY_REVIEW_ROWS: ps.map(p => `| ${p.id} | ${p.title} | <!-- FILL --> | |`).join('\n'),
  };
  fs.mkdirSync(dir, { recursive: true });
  for (const f of TEMPLATE_FILES) {
    const text = fs.readFileSync(path.join(TEMPLATES, f), 'utf8').replace(/\{\{([A-Z_]+)\}\}/g, (m, k) => vars[k] ?? m);
    fs.writeFileSync(path.join(dir, f), text);
  }
  console.log(`Created ${id} in ${path.relative(ROOT, dir).replace(/\\/g, '/')}`);
  console.log(`Next: ${NEXT.proposal}`);
}

function progress(t) {
  const tasks = parseTasks(doc(t, 'plan'));
  return tasks.length ? `${tasks.filter(x => x.done).length}/${tasks.length}` : '-';
}

function cmdList(opts) {
  if (opts.json) {
    const tickets = [], errors = [];
    for (const dir of ticketDirs(Boolean(opts.all))) {
      const r = tryLoadTicket(dir);
      if (r.ticket) tickets.push(ticketJson(r.ticket));
      else errors.push({ dir: relDir(dir), error: r.error });
    }
    return console.log(JSON.stringify({ user: gitUser(), types: CONFIG.types, tickets, errors }));
  }
  const ts = [];
  for (const dir of ticketDirs(Boolean(opts.all))) {
    const r = tryLoadTicket(dir);
    if (r.ticket) ts.push(r.ticket);
    else console.error(`${relDir(dir)}: ${r.error}`);
  }
  if (!ts.length) return console.log('No tickets.');
  const rows = ts.map(t => [t.id,
    t.archived ? (t.meta.status === 'withdrawn' ? 'withdrawn' : 'archived') : t.meta.status + (t.meta.awaiting ? ' (awaiting approval)' : '') + (changesRequested(t) ? ' (changes requested)' : ''),
    t.meta.autopilot ? 'auto' : '', progress(t), t.meta.title]);
  const w = [0, 1, 2, 3].map(i => Math.max(...rows.map(r => r[i].length)));
  rows.forEach(r => console.log(r.map((c, i) => (i < 4 ? c.padEnd(w[i]) : c)).join('  ')));
}

// ---------------------------------------------------------------------------------------------
// Process metrics (SPEC-0160): `spec stats` reads the ticket logs and evidence files, and writes nothing.

// The pattern that matches earliest in the reason names the class; without one it is `other`.
const BLOCK_CLASSES = [
  ['review', /\breview\b/i],
  ['session', /\bsession\b|\bhook (denies|blocks)\b|quiet window/i],
  ['environment', /\b(disk|free space|docker|port|testcontainers|network)\b/i],
  ['decision', /\bdecision|\bplease\b/i],
];
const PEOPLE = /\b(requester|maintainer|human)\b/i;   // a decision only when no class matches: "ready for human review"
const REVIEW_REOPEN = /\breview|spec-reviewer/i;
const REOPEN_CAUSES = ['review', 'failed-verify', 'requested-changes', 'other'];
// What `logTo` writes, by message. `clock`: the line starts or stops a clock, so it needs a time.
const LOG_LINES = [
  ['gate', /^(\w+) gate passed; awaiting human approval/, 'clock'],
  ['approved', /^(\w+) approved by /, 'clock'],
  ['changes', /^changes requested on (\w+) by /, 'clock'],
  ['unblocked', /^unblocked → (\w+)$/, 'clock'],   // before `moved`, which it matches too
  ['moved', new RegExp(`^(${STAGES.join('|')}) → (${STAGES.join('|')})$`), 'clock'],
  ['reopened', /^reopened at (\w+): (.*)$/, 'clock'],
  ['blocked', /^blocked: (.*)$/, 'clock'],
  ['withdrawn', /^withdrawn: /, 'clock'],
  ['verify', /^verify run: (pass|fail)$/],
  ['stalled', /^autopilot switched off: no progress .* at stage (\w+)$/],
];
const WORK_STAGES = STAGES.filter(s => s !== 'done');
const zeros = keys => Object.fromEntries(keys.map(k => [k, 0]));
const sumOf = o => Object.values(o).reduce((a, b) => a + b, 0);

/** The lines of a ticket's log: `at` in minutes (UTC) or null, `kind` (`note` for any other line) and what its pattern captured. */
function parseLog(body) {
  // To the end of the file: the reason of a block or a reopen can have line breaks, also with a heading or a list.
  const entries = [];
  for (const line of (body.split(/^## Log[ \t]*$/m).slice(1).join('\n')).split(/\r?\n/)) {
    const m = line.match(/^- (\d{4}-\d\d-\d\d)(?: (\d\d:\d\d))?(?: —)? ?(.*)$/);
    if (m) entries.push({ date: m[1], time: m[2], text: m[3].trim(), more: '' });
    else if (entries.length && line.trim()) entries.at(-1).more += ` ${line.trim()}`;
  }
  return entries.map(({ date, time, text, more }) => {
    const ms = time ? Date.parse(`${date}T${time}Z`) : NaN;
    const at = Number.isNaN(ms) ? null : ms / 60000;
    for (const [kind, re, clock] of LOG_LINES) {
      const hit = (kind === 'blocked' || kind === 'reopened' ? text + more : text).match(re);
      if (hit) return { at, kind, clock: Boolean(clock), a: hit[1], b: hit[2] };
    }
    return { at, kind: 'note', clock: false };
  });
}
function blockClass(reason) {
  const found = BLOCK_CLASSES.map(([name, re]) => ({ name, at: reason.search(re) })).filter(c => c.at >= 0);
  return found.sort((a, b) => a.at - b.at)[0]?.name ?? (PEOPLE.test(reason) ? 'decision' : 'other');
}

/** One ticket's figures. Exactly one clock runs at a time: work in a stage, awaiting approval, or blocked. */
function ticketStats(t, log, evidence) {
  const stages = Object.fromEntries(WORK_STAGES.map(s => [s, { entries: 0, minutes: 0 }]));
  const waits = {}, blocks = [], reopens = zeros(REOPEN_CAUSES), stalls = {}, left = new Set();
  let verifyRuns = 0, failed = 0, changes = 0, outcome = 'open', blockedMinutes = 0;
  let lastRun = null;    // since the last reopen
  let asked = false;     // changes were requested since the stage was last entered
  let awaited = null;    // the stage that awaits approval, also while the ticket is blocked
  let blocked = false;
  const start = log.find(e => e.at !== null)?.at ?? null;
  let timed = start !== null, last = start;
  // The running clock: since when, and where its minutes go.
  let since = start, add = null;
  const run = (at, next) => { add?.(at - since); add = next; since = at; };
  const work = (at, s) => run(at, m => { if (stages[s]) stages[s].minutes += m; });
  const wait = (at, s) => { awaited = s; waits[s] ??= 0; run(at, m => { waits[s] += m; }); };
  const enter = (at, s) => { work(at, s); if (stages[s]) stages[s].entries++; asked = false; awaited = null; blocked = false; };
  enter(start, 'proposal');
  for (const { at, kind, clock: moves, a, b } of log) {
    if (kind === 'note') continue;
    if (moves && at === null) timed = false;
    if (at !== null) { if (at < last) timed = false; last = at; }
    if (kind === 'gate') wait(at, a);
    else if (kind === 'approved' || kind === 'changes') {
      if (kind === 'changes') { changes++; asked = true; }
      if (awaited === a) { awaited = null; if (!blocked) work(at, a); }   // else it answers no wait: no clock moves
    } else if (kind === 'moved') {
      left.add(a);
      if (b === 'done') { run(at, null); outcome = 'done'; } else enter(at, b);
    } else if (kind === 'reopened') {
      reopens[REVIEW_REOPEN.test(b) ? 'review' : lastRun === 'fail' ? 'failed-verify' : asked ? 'requested-changes' : 'other']++;
      outcome = 'open';
      lastRun = null;
      enter(at, a);
    } else if (kind === 'blocked') {
      const block = { class: blockClass(a), minutes: null, reason: a };
      blocks.push(block);
      blocked = true;
      run(at, m => { block.minutes = m; blockedMinutes += m; });
    } else if (kind === 'unblocked') { blocked = false; if (awaited === a) wait(at, a); else work(at, a); }
    else if (kind === 'withdrawn') { run(at, null); outcome = 'withdrawn'; }
    else if (kind === 'verify') { verifyRuns++; lastRun = a; if (a === 'fail') failed++; }
    else if (kind === 'stalled') stalls[a] = (stalls[a] ?? 0) + 1;
  }
  const time = v => (timed ? v : null);
  const total = Object.values(stages).reduce((n, s) => n + s.minutes, 0) + sumOf(waits) + blockedMinutes;   // no clock runs at done
  const nulled = o => Object.fromEntries(Object.entries(o).map(([k, v]) => [k, time(v)]));
  const row = {
    id: t.id, title: t.meta.title, type: t.meta.type, created: t.meta.created || null, outcome, timed,
    leadMinutes: outcome === 'done' ? time(total) : null,
    stages: Object.fromEntries(Object.entries(stages).map(([s, v]) => [s, { entries: v.entries, minutes: time(v.minutes) }])),
    waitMinutes: time(sumOf(waits)), waits: nulled(waits),
    blockedMinutes: time(blockedMinutes), blocks: blocks.map(b => ({ ...b, minutes: time(b.minutes) })),
    verifyRuns, failedVerifyRuns: failed, reopens, reopenCount: sumOf(reopens), changesRequested: changes, autopilotStalls: stalls,
    evidence: Array.isArray(evidence?.commands),
  };
  return { row, left, commands: row.evidence ? evidence.commands : [] };
}

/** Nearest-rank: the value at position ceil(p × n) of the sorted values. */
function rank(xs, p) { return xs.length ? [...xs].sort((a, b) => a - b)[Math.max(Math.ceil(p * xs.length), 1) - 1] : null; }

function totalStats(all, unreadable) {
  const rows = all.map(x => x.row), timed = all.filter(x => x.row.timed);
  const count = f => rows.filter(f).length;
  const percent = f => (rows.length ? Math.round(100 * count(f) / rows.length) : 0);
  const sum = f => rows.reduce((a, r) => a + f(r), 0);
  const figure = values => ({ count: values.length, medianMinutes: rank(values, 0.5), p90Minutes: rank(values, 0.9), leftOut: rows.length - timed.length });
  const blocks = { ...zeros([...BLOCK_CLASSES.map(c => c[0]), 'other']) }, stalls = {}, commands = new Map();
  for (const r of rows) {
    for (const b of r.blocks) blocks[b.class]++;
    for (const [s, n] of Object.entries(r.autopilotStalls)) stalls[s] = (stalls[s] ?? 0) + n;
  }
  for (const c of all.flatMap(x => x.commands)) {
    if (!c || c.reused || typeof c.seconds !== 'number') continue;
    const key = JSON.stringify([c.module, c.command]);
    commands.set(key, [...(commands.get(key) ?? []), c.seconds]);
  }
  const reopens = Object.fromEntries(REOPEN_CAUSES.map(c => [c, sum(r => r.reopens[c])]));
  return {
    tickets: rows.length, done: count(r => r.outcome === 'done'), withdrawn: count(r => r.outcome === 'withdrawn'), open: count(r => r.outcome === 'open'),
    times: {
      lead: figure(timed.filter(x => x.row.leadMinutes !== null).map(x => x.row.leadMinutes)),
      ...Object.fromEntries(WORK_STAGES.map(s => [s, figure(timed.filter(x => x.left.has(s)).map(x => x.row.stages[s].minutes))])),
      wait: figure(timed.map(x => x.row.waitMinutes)),
      blocked: figure(timed.map(x => x.row.blockedMinutes)),
    },
    verifyRuns: sum(r => r.verifyRuns), failedVerifyRuns: sum(r => r.failedVerifyRuns), withFailedVerifyPercent: percent(r => r.failedVerifyRuns > 0),
    reopens, reopenCount: sumOf(reopens), withReopenPercent: percent(r => r.reopenCount > 0),
    changesRequested: sum(r => r.changesRequested),
    blocks, blockCount: sumOf(blocks),
    autopilotStalls: stalls, autopilotStallCount: sumOf(stalls),
    commands: [...commands].map(([key, seconds]) => {
      const [module, command] = JSON.parse(key);
      return { module, command, runs: seconds.length, medianSeconds: rank(seconds, 0.5), maxSeconds: Math.max(...seconds) };
    }).sort((a, b) => (`${a.module}\0${a.command}` < `${b.module}\0${b.command}` ? -1 : 1)),
    withoutEvidence: count(r => !r.evidence), unreadable,
  };
}

/** Columns: the first `texts` left-aligned, the numbers after them right-aligned; null shows as `-`. */
function statsTable(head, rows, texts) {
  const cells = [head, ...rows].map(r => r.map(c => (c === null ? '-' : String(c))));
  const w = head.map((_, i) => Math.max(...cells.map(r => r[i].length)));
  return cells.map(r => `  ${r.map((c, i) => (i < texts ? c.padEnd(w[i]) : c.padStart(w[i]))).join('  ')}`.trimEnd());
}

function statsText({ tickets, totals: s }, perTicket) {
  const list = o => Object.entries(o).map(([k, n]) => `${k} ${n}`).join(', ');
  const labels = { lead: 'ticket lead time', wait: 'awaiting approval' };
  const lines = [`spec stats: ${s.tickets} ticket${s.tickets === 1 ? '' : 's'} (${s.done} done, ${s.withdrawn} withdrawn, ${s.open} open)`, '',
    ...statsTable(['Times (minutes)', 'tickets', 'median', 'p90', 'left out'],
      Object.entries(s.times).map(([k, f]) => [labels[k] ?? k, f.count, f.medianMinutes, f.p90Minutes, f.leftOut]), 1), '',
    `Verify runs: ${s.verifyRuns}, failed ${s.failedVerifyRuns}. Tickets with a failed run: ${s.withFailedVerifyPercent}%`,
    `Reopens: ${s.reopenCount}. Tickets with a reopen: ${s.withReopenPercent}%`, `  ${list(s.reopens)}`,
    `Changes requested: ${s.changesRequested}`,
    `Blocks: ${s.blockCount}`, `  ${list(s.blocks)}`,
    `Autopilot switched off for no progress: ${s.autopilotStallCount}`, ...(s.autopilotStallCount ? [`  ${list(s.autopilotStalls)}`] : [])];
  if (s.commands.length) {
    lines.push('', ...statsTable(['Verify commands (seconds)', '', 'runs', 'median', 'longest'],
      s.commands.map(c => [c.module, c.command, c.runs, c.medianSeconds, c.maxSeconds]), 2));
  }
  lines.push(`Tickets without evidence: ${s.withoutEvidence}`);
  if (s.unreadable) lines.push(`Ticket folders that cannot be read: ${s.unreadable}`);
  if (perTicket) {
    lines.push('', ...statsTable(['Per ticket (minutes)', 'outcome', 'lead', ...WORK_STAGES, 'approval', 'blocked', 'runs', 'failed', 'reopens'],
      tickets.map(t => [t.id, t.outcome, t.leadMinutes, ...WORK_STAGES.map(x => t.stages[x].minutes), t.waitMinutes, t.blockedMinutes,
        t.verifyRuns, t.failedVerifyRuns, t.reopenCount]), 2));
  }
  return lines.join('\n');
}

function cmdStats(args, opts) {
  const usage = `usage: ${CLI} stats [id…] [--since YYYY-MM-DD] [--until YYYY-MM-DD] [--tickets] [--json]`;
  for (const o of ['since', 'until']) {
    const v = opts[o];
    if (v === undefined) continue;
    const ms = /^\d{4}-\d\d-\d\d$/.test(v) ? Date.parse(v) : NaN;
    if (Number.isNaN(ms) || new Date(ms).toISOString().slice(0, 10) !== v) fail(`--${o} takes a date, YYYY-MM-DD\n${usage}`);
  }
  const read = ticketDirs(true).map(tryLoadTicket), known = read.filter(r => r.ticket).map(r => r.ticket);
  const named = new Set(args.flatMap(ref => {
    const hits = findTickets(ref, known);
    if (!hits.length) fail(`No ticket matches "${ref}".\n${usage}`);
    return hits;
  }));
  const created = t => String(t.meta.created ?? '');
  const chosen = known.filter(t => (!args.length || named.has(t))
    && (!opts.since || created(t) >= opts.since)
    && (!opts.until || (created(t) !== '' && created(t) <= opts.until)))
    .sort((a, b) => idNumber(a.id) - idNumber(b.id));
  const all = chosen.map(t => ticketStats(t, parseLog(t.body), readJsonSafe(path.join(t.dir, 'evidence', 'last-run.json'))));
  const result = {
    filter: { since: opts.since ?? null, until: opts.until ?? null, ids: [...named].map(t => t.id) },
    tickets: all.map(x => x.row), totals: totalStats(all, read.length - known.length),
  };
  console.log(opts.json ? JSON.stringify(result, null, 2) : statsText(result, args.length > 0 || Boolean(opts.tickets)));
}

function gateJson(stage, r) {
  return { stage, pass: !r.errors.length, errors: r.errors, warnings: r.warnings, exceptions: r.exceptions };
}

function nextStep(t) {
  if (t.meta.awaiting) return `waiting for a human to run \`${CLI} approve ${t.id}\` in their own terminal.`;
  const cr = changesRequested(t);
  if (cr && cr.stage === t.meta.status) {
    return `Changes were requested on ${cr.stage} by ${cr.by}: ${cr.feedback} Revise ${stageWork(cr.stage)}, then \`spec advance\`.`;
  }
  return NEXT[t.meta.status];
}

function statusJson(t) {
  const ev = readJsonSafe(path.join(t.dir, 'evidence', 'last-run.json'));
  const evModules = ev ? ev.modules || [] : [];
  const freshness = ev && evidenceFreshness(ev);
  return {
    ...ticketJson(t),
    goal: stripComments(section(t.body, 'Goal')).trim(),
    log: nonEmptyLines(section(t.body, 'Log')).filter(l => l.startsWith('- ')).map(l => l.slice(2)),
    taskList: parseTasks(doc(t, 'plan')).map(x => ({
      id: x.id,
      done: x.done,
      acs: x.acs,
      summary: x.text.split(/\r?\n/)[0].replace(/^\s*-\s*\[[ xX]\]\s*\*\*T-\d+\*\*\s*/, '').trim(),
    })),
    gate: GATES[t.meta.status] ? gateJson(t.meta.status, runGate(t, t.meta.status)) : null,
    evidence: ev && {
      result: ev.result,
      ranAt: ev.ranAt,
      modules: evModules,
      fresh: freshness.fresh,
      coversModules: verifyModules(t).every(m => evModules.includes(m)),
      staleModules: freshness.staleModules,
      moduleRuns: perModuleEvidence(ev)
        ? evModules.filter(m => ev.moduleRuns[m]).map(m => ({
          module: m, result: ev.moduleRuns[m].result ?? null, ranAt: ev.moduleRuns[m].ranAt ?? null, reused: ev.moduleRuns[m].reused === true,
        }))
        : [],
    },
    next: nextStep(t),
  };
}

function cmdStatus(t, opts = {}) {
  if (opts.json) return console.log(JSON.stringify(statusJson(t)));
  const m = t.meta;
  console.log(`${t.id} — ${m.title}`);
  console.log(`  dir:       ${path.relative(ROOT, t.dir).replace(/\\/g, '/')}`);
  console.log(`  status:    ${m.status}${m.awaiting ? ` (awaiting human approval of ${m.awaiting})` : ''}${changesRequested(t) ? ' (changes requested)' : ''}${m.status === 'blocked' ? ` — ${m.blocked_reason}` : ''}${m.status === 'withdrawn' ? ` — withdrawn from ${m.withdrawn_from}: ${m.withdrawn_reason}` : ''}`);
  const owner = ownerSession(t);
  const bound = m.status === 'done' ? '' : owner ? ` (session ${shortSession(owner)})` : ' (no session bound; the hooks hold every session)';
  console.log(`  autopilot: ${m.autopilot ? `on${bound}` : 'off'}`);
  console.log(`  modules:   ${m.modules.join(', ') || '(none)'}${verifyModules(t).length > m.modules.length ? `  → verified with ${verifyModules(t).join(', ')}` : ''}`);
  console.log(`  approvals: ${m.approvals.join(', ') || '(none)'}`);
  console.log(`  tasks:     ${progress(t)}`);
  const ev = readJsonSafe(path.join(t.dir, 'evidence', 'last-run.json'));
  if (ev) {
    const f = evidenceFreshness(ev);
    const when = typeof ev.ranAt === 'string' ? `${ev.ranAt.slice(0, 10)} ${ev.ranAt.slice(11, 16)} UTC` : 'at an unknown time';
    console.log(`  evidence:  ${ev.result || '?'}, ${when}${f.fresh ? '' : `, stale: ${f.staleModules.join(', ')}`}`);
  }
  const verifying = verifyLine(verifyProgress(t));
  if (verifying) console.log(`  verify:    ${verifying}`);
  if (GATES[m.status]) { console.log(''); printGate(t, m.status, runGate(t, m.status)); }
  console.log(`\nNext: ${nextStep(t)}`);
}

async function cmdGate(t, stage, opts = {}) {
  stage = stage || t.meta.status;
  if (!GATES[stage]) fail(`no gate for stage "${stage}"; gates: ${Object.keys(GATES).join(', ')}`);
  if (opts.draft !== undefined) {
    const files = Object.values(DOCS);
    if (!files.includes(opts.draft)) fail(`--draft must be one of ${files.join(', ')}`);
    DRAFT = { file: opts.draft, content: await stdinText() };
  }
  const r = runGate(t, stage, { base: opts.base });
  if (opts.json) console.log(JSON.stringify(gateJson(stage, r)));
  else printGate(t, stage, r);
  process.exit(r.errors.length ? 1 : 0);
}

function cmdAdvance(t) {
  const stage = t.meta.status;
  if (stage === 'blocked') fail(`${t.id} is blocked: ${t.meta.blocked_reason}`);
  if (stage === 'done') fail(`${t.id} is done; archive it with \`${CLI} archive ${t.id}\``);
  const r = runGate(t, stage);
  printGate(t, stage, r);
  if (r.errors.length) process.exit(1);
  // The gate passed: the stage is submitted (again), so feedback from `request-changes` is answered.
  const answered = Boolean(changesRequested(t));
  clearChangesRequested(t);
  if (approvalRequired(stage, r) && !t.meta.approvals.includes(stage)) {
    if (t.meta.awaiting !== stage) {
      t.meta.awaiting = stage;
      logTo(t, `${stage} gate passed; awaiting human approval${r.exceptions.length ? ` (policy exceptions: ${r.exceptions.join(', ')})` : ''}`);
      saveTicket(t);
    } else if (answered) saveTicket(t);
    console.log(`\n${t.id}: ${stage} needs human approval. The requester reviews it and runs: ${CLI} approve ${t.id}`);
    process.exit(3);
  }
  const next = STAGES[STAGES.indexOf(stage) + 1];
  t.meta.status = next;
  t.meta.awaiting = '';
  logTo(t, `${stage} → ${next}`);
  saveTicket(t);
  if (stage === 'verify') clearAgentStep(t);
  console.log(`\n${t.id}: ${stage} → ${next}. Next: ${NEXT[next]}`);
}

function cmdApprove(t, stage, opts) {
  stage = stage || t.meta.awaiting || t.meta.status;
  if (!GATES[stage]) fail(`cannot approve stage "${stage}"`);
  if (!t.meta.approvals.includes(stage)) t.meta.approvals.push(stage);
  if (t.meta.awaiting === stage) t.meta.awaiting = '';
  logTo(t, `${stage} approved by ${opts.by || gitUser() || 'unknown'}`);
  saveTicket(t);
  console.log(`${t.id}: ${stage} approved.`);
  if (t.meta.status === stage) cmdAdvance(loadTicket(t.dir));
}

/**
 * Sends a stage that awaits approval back to its author with feedback (SPEC-0153). The ticket stays
 * at the stage, not approved; a running `spec wait` returns with the log line. The PreToolUse hook
 * reserves this for humans, like approve. Every refusal comes before anything is written.
 */
function cmdRequestChanges(t, feedback, opts) {
  // One line: any line break (also a lone CR or a Unicode line separator) would cut the front-matter value.
  const text = feedback.replace(/[\r\n\u2028\u2029]+/g, ' ').trim();
  if (!text) fail(`usage: ${CLI} request-changes <id> "<feedback>"`);
  if (t.meta.status === 'blocked') fail(`${t.id} is blocked; unblock it first (\`${CLI} unblock ${t.id}\`)`);
  const stage = t.meta.awaiting;
  if (!stage) {
    fail(`${t.id} is not awaiting approval (status ${t.meta.status}). Changes are requested on a stage that awaits approval; `
      + `to go back to an earlier stage use \`${CLI} reopen ${t.id} <stage> "<reason>"\``);
  }
  const by = (typeof opts.by === 'string' && opts.by) || gitUser() || 'unknown';
  Object.assign(t.meta, { awaiting: '', changes_requested: text, changes_requested_stage: stage, changes_requested_by: by });
  logTo(t, `changes requested on ${stage} by ${by}: ${text}`);
  saveTicket(t);
  console.log(`${t.id}: changes requested on ${stage}. The author revises ${stageWork(stage)} and runs \`${CLI} advance ${t.id}\`.`);
}

function cmdReopen(t, stage, reason) {
  const from = t.meta.status === 'blocked' ? t.meta.blocked_from : t.meta.status;
  if (!STAGES.includes(stage) || STAGES.indexOf(stage) >= STAGES.indexOf(from)) fail('reopen moves a ticket back to an earlier stage');
  if (!reason) fail(`usage: ${CLI} reopen <id> <stage> "<reason>"`);
  const idx = STAGES.indexOf(stage);
  t.meta.approvals = t.meta.approvals.filter(s => STAGES.indexOf(s) < idx);
  Object.assign(t.meta, { status: stage, awaiting: '', blocked_from: '', blocked_reason: '' });
  clearChangesRequested(t);
  logTo(t, `reopened at ${stage}: ${reason}`);
  saveTicket(t);
  clearAgentStep(t);
  console.log(`${t.id}: back to ${stage}. Approvals from ${stage} on were cleared.`);
}

function cmdBlock(t, reason) {
  if (!reason) fail(`usage: ${CLI} block <id> "<reason>"`);
  if (t.meta.status === 'blocked') fail(`${t.id} is already blocked`);
  Object.assign(t.meta, { blocked_from: t.meta.status, status: 'blocked', blocked_reason: reason.replace(/\r?\n/g, ' ') });
  logTo(t, `blocked: ${reason}`);
  saveTicket(t);
  console.log(`${t.id} blocked. A human resolves it and runs \`${CLI} unblock ${t.id}\`.`);
}

function cmdUnblock(t) {
  if (t.meta.status !== 'blocked') fail(`${t.id} is not blocked`);
  Object.assign(t.meta, { status: t.meta.blocked_from || 'proposal', blocked_from: '', blocked_reason: '' });
  logTo(t, `unblocked → ${t.meta.status}`);
  saveTicket(t);
  console.log(`${t.id} unblocked, back at ${t.meta.status}.`);
}

/**
 * Polls until a human approves, unblocks, reopens or archives the ticket, then prints the new state
 * and the log lines written meanwhile. An agent runs this in the background after stopping at an
 * approval gate or a block, so the session resumes by itself once the cockpit (or a terminal) acts.
 */
async function cmdWait(t, opts) {
  const intervalMs = Math.max(1, Number(opts.interval) || 5) * 1000;
  const waiting = x => Boolean(x.meta.awaiting) || x.meta.status === 'blocked';
  const logLines = x => nonEmptyLines(section(x.body, 'Log')).filter(l => l.startsWith('- '));
  const describe = x => `${x.meta.status}${x.meta.awaiting ? ` (awaiting approval of ${x.meta.awaiting})` : ''}${changesRequested(x) ? ' (changes requested)' : ''}`;
  const seen = logLines(t).length;
  if (waiting(t)) {
    console.log(`${t.id}: waiting for a human (${describe(t)})…`);
    let cur = t;
    while (waiting(cur)) {
      await new Promise(r => setTimeout(r, intervalMs));
      const r = tryLoadTicket(t.dir);
      if (!r.ticket) return console.log(`${t.id}: ticket folder moved or unreadable (${r.error}); run \`${CLI} status ${t.id}\`.`);
      cur = r.ticket;
    }
    t = cur;
  }
  console.log(`${t.id}: now ${describe(t)}.`);
  const fresh = logLines(t).slice(seen);
  if (fresh.length) console.log(`Log since waiting:\n${fresh.join('\n')}`);
}

/** The agent announces which verify step it is on, so that status can show it (SPEC-0154). */
function cmdStep(t, step, note) {
  step = stepName(step);
  if (!isAgentStep(step)) fail(`usage: ${CLI} step <id> <${Object.keys(STEP_LABELS).join('|')}> ["note"]`);
  if (t.meta.status !== 'verify') fail(`${t.id} is at ${t.meta.status}; verify steps are announced at the verify stage`);
  const p = readProgress(t) || {};
  if (p.state === 'running' || p.state === 'queued') {
    if (alive(p.pid)) fail(`${t.id}: a verify run is in progress; announce the step when it has finished`);
    // An interrupted run is shown instead of any step. The reviews come before the next run, so they end it.
    if (REVIEWS.includes(step)) { p.state = 'none'; p.interrupted = true; }
  }
  // The steps after a run need one that finished; a new run starts a new progress file.
  if (p.state === 'running' || p.state === 'queued' || (p.interrupted && !REVIEWS.includes(step))) {
    fail(`${t.id}: the last verify run was interrupted; run \`${CLI} verify ${t.id}\` again before the next step`);
  }
  p.agentStep = { step, note: note.replace(/[\r\n\u2028\u2029]+/g, ' ').trim(), startedAt: new Date().toISOString() };
  writeProgress(t, p);
  console.log(`${t.id}: verify step ${VERIFY_STEPS.indexOf(step) + 1} of ${VERIFY_STEPS.length} — ${STEP_LABELS[step]}.`);
  if (step === 'security-review') {
    const reason = securityReviewReason();
    console.log(reason ? `required: ${reason}` : 'not required: no security-relevant path is changed');
  }
}

function cmdAutopilot(t, mode) {
  if (!['on', 'off'].includes(mode)) fail(`usage: ${CLI} autopilot <id> on|off`);
  // A claim comes from the PreToolUse hook of the session whose agent runs this command; that session
  // becomes the owner (SPEC-0157). Without one, a ticket that is already on keeps its owner, and a
  // ticket switched on from a terminal or the cockpit has none.
  const session = mode === 'on' ? claimedSession(t) || ownerSession(t) : '';
  t.meta.autopilot = mode === 'on';
  fs.rmSync(autopilotFile(t), { force: true });
  if (session) fs.writeFileSync(autopilotFile(t), JSON.stringify({ strikes: 0, session }));
  const bound = session ? ` (session ${shortSession(session)})` : '';
  logTo(t, `autopilot ${mode}${bound}`);
  saveTicket(t);
  console.log(`${t.id}: autopilot ${mode}${bound}.`);
}

function cmdSet(t, key, value) {
  if (!SETTABLE.includes(key)) fail(`settable keys: ${SETTABLE.join(', ')}`);
  if (value == null) fail(`usage: ${CLI} set <id> ${key} <value>`);
  if (key === 'modules') {
    const mods = value.split(',').map(s => s.trim()).filter(Boolean);
    if (unknownModules(mods).length) fail(`unknown module(s) ${unknownModules(mods).join(', ')}; see specs/config.json`);
    t.meta.modules = mods;
  } else if (key === 'type' && !CONFIG.types.includes(value)) fail(`type must be one of ${CONFIG.types.join(', ')}`);
  else t.meta[key] = value.replace(/\r?\n/g, ' ');
  logTo(t, `set ${key} = ${Array.isArray(t.meta[key]) ? t.meta[key].join(', ') : t.meta[key]}`);
  saveTicket(t);
  console.log(`${t.id}: ${key} updated.`);
}

function cmdNote(t, text) {
  if (!text) fail(`usage: ${CLI} note <id> "<text>"`);
  logTo(t, text.replace(/\r?\n/g, ' '));
  saveTicket(t);
}

function cmdCheck(opts) {
  const pc = policyCheck({ base: opts.base || CONFIG.baseBranch, all: Boolean(opts.all) });
  printPolicy(pc);
  process.exit(pc.errors.length ? 1 : 0);
}

/** The modules whose commands run again (SPEC-0155): with `--all` every one; otherwise each module
 *  without a passing record of its current files and commands, and every consumer of one that runs. */
function modulesToRun(mods, prev, all) {
  const rerun = new Set();
  for (const m of mods) {
    const r = prev?.moduleRuns?.[m];
    // The earlier command entries are what a reused module copies, so they must match its record.
    const entries = (Array.isArray(prev?.commands) ? prev.commands : []).filter(c => c && c.module === m).map(c => c.command);
    if (all || !r || r.result !== 'pass' || !sameList(r.commands, moduleCommands(m)) || !sameList(entries, r.commands)
      || r.fingerprint !== fingerprint([m])) rerun.add(m);
  }
  for (let grew = true; grew;) {   // to a fixpoint, so that chains of `impacts` propagate
    grew = false;
    for (const m of mods) {
      if (!rerun.has(m) && producersIn(mods, m).some(p => rerun.has(p))) { rerun.add(m); grew = true; }
    }
  }
  return rerun;
}

// The queue of verify runs (SPEC-0158). A run holds its resources from just before its first command until
// its last one has ended. Each waiting or running run has one entry file in a folder that every worktree
// of the repository shares. The order is a ticket number each run takes for itself (Lamport's bakery), so
// there is no lock file that a crashed process could leave behind.
const QUEUE_POLL_MS = 1000;
const BEAT_MS = 5000;
const BEAT_LIMIT_MS = 2 * 60 * 1000;             // a living process that is not beating is another program with its id
const ORPHAN_LIMIT_MS = 60 * 60 * 1000;          // a silent run whose command is still going, or whose command's id was reused
const STOP_MS = 6000;                            // what a killed run's build gets to stop: Gradle's daemon outlives its client
const NO_WAIT_MS = 3000;                         // how long `--no-wait` looks at an entry it cannot judge yet
const EXIT_WOULD_WAIT = 4;

/** One spelling per checkout: Windows starts processes in `c:\…` and `C:\…` alike. */
function checkoutRoot() {
  const root = fs.realpathSync.native(ROOT);
  return process.platform === 'win32' ? root.toLowerCase() : root;
}
/** What running module `m` holds: its lock (or itself) in this checkout, and itself everywhere when it is heavy. */
function moduleResources(m) {
  const { lock, heavy } = CONFIG.modules[m] ?? {};
  return [`checkout:${checkoutRoot()}:${typeof lock === 'string' ? lock : m}`, ...(heavy === true ? [`heavy:${m}`] : [])];
}

/** Written whole, so a reader never sees half an entry. It throws while a reader holds the file open on Windows. */
function writeEntry(q) {
  const tmp = `${q.file}.tmp`;
  fs.writeFileSync(tmp, JSON.stringify({ ...q.entry, beat: new Date().toISOString() }));
  fs.renameSync(tmp, q.file);
}
/** For the writes the order depends on: tried again for a few seconds. */
async function writeEntrySurely(q) {
  for (let tries = 1; ; tries++) {
    try { writeEntry(q); return; } catch (e) {
      if (tries >= 50 || !['EPERM', 'EACCES', 'EBUSY'].includes(e.code)) throw e;
    }
    await new Promise(r => setTimeout(r, 100));
  }
}
function updateEntry(q, fields) {
  Object.assign(q.entry, fields);
  // A run that others have given up on must not come back by itself: it lost its place (`waitForTurn`, `runCommand`).
  if (q.left || (!q.entry.choosing && !fs.existsSync(q.file))) return;
  clearTimeout(q.again);
  try { writeEntry(q); } catch { q.again = setTimeout(() => updateEntry(q, {}), 100).unref(); }
}
/** Best effort: whoever polls next removes what is left of a process that has gone. */
function removeEntry(file) {
  for (const f of [file, `${file}.tmp`]) try { fs.rmSync(f, { force: true }); } catch { /* held open on Windows */ }
}
/** The other entries, sorted by file name. One that cannot be read counts as still choosing its number. */
function readQueue(q) {
  return fs.readdirSync(q.dir).filter(f => f.endsWith('.json') && f !== path.basename(q.file)).sort().map(name => {
    const file = path.join(q.dir, name);
    const e = readJsonSafe(file);
    if (e?.pid === process.pid) { removeEntry(file); return null; }   // this run's own, from before it queued again
    if (e && Number.isInteger(e.pid) && Array.isArray(e.resources)) return { ...e, name, file, beatAt: Date.parse(e.beat) || 0 };
    let beatAt;
    try { beatAt = fs.statSync(file).mtimeMs; } catch { return null; }   // it has just left
    return { name, file, choosing: true, unreadable: true, beatAt };
  }).filter(Boolean);
}
/**
 * Does an entry still stand for a run? The age of a beat says so only while `judgeAge`. `seen` is what this
 * process has observed of the entry: for how long the beat has not changed, and since when the run is gone.
 */
function entryCounts(e, judgeAge, seen) {
  const age = Date.now() - e.beatAt, present = e.unreadable || alive(e.pid);
  if (present && (!judgeAge || age < BEAT_LIMIT_MS)) return true;
  if (judgeAge && age > os.uptime() * 1000 + BEAT_MS) return false;   // from before the machine started: every id is another program's
  const children = Array.isArray(e.children) ? e.children : [];
  if (children.some(alive)) { seen.child = true; return seen.quietMs < ORPHAN_LIMIT_MS; }
  if (present || !children.length || (!seen.child && age > STOP_MS + 2 * BEAT_MS)) return false;
  seen.goneAt ??= Date.now();   // it died in the middle of a command
  return Date.now() - seen.goneAt < STOP_MS;
}
/** Takes the number after the highest one, once every entry could be read. */
async function takeNumber(q) {
  Object.assign(q.entry, { choosing: true });
  await writeEntrySurely(q);
  let others;
  while ((others = readQueue(q)).some(e => e.unreadable && Date.now() - e.beatAt < BEAT_LIMIT_MS) && Date.now() < q.patientUntil) {
    await new Promise(r => setTimeout(r, QUEUE_POLL_MS / 10));
  }
  q.entry.seq = Math.max(0, ...others.map(e => e.seq).filter(Number.isInteger)) + 1;
  q.entry.choosing = false;
  await writeEntrySurely(q);
}
async function enqueue(t, modules, noWait) {
  const dir = sharedDir('spec-verify-queue');
  fs.mkdirSync(dir, { recursive: true });
  const at = new Date();
  const q = {
    dir, file: path.join(dir, `${at.getTime()}-${process.pid}-${crypto.randomBytes(4).toString('hex')}.json`), left: false,
    patientUntil: noWait ? at.getTime() + NO_WAIT_MS : Infinity,
    entry: {
      choosing: true, pid: process.pid, ticket: t.id, root: checkoutRoot(), modules, resources: unique(modules.flatMap(moduleResources)),
      state: 'waiting', enqueuedAt: at.toISOString(), children: [],
    },
  };
  q.leave = () => leaveQueue(q);
  process.on('exit', q.leave);
  q.beat = setInterval(() => updateEntry(q, {}), BEAT_MS);
  q.beat.unref();
  await takeNumber(q);
  return q;
}
/** Deletes the entry, unless a command was still going: then it stays until that has stopped (`entryCounts`). */
function leaveQueue(q) {
  if (q.left) return;
  q.left = true;
  clearInterval(q.beat);
  process.off('exit', q.leave);
  if (!q.entry.children.length) removeEntry(q.file);
}
/** The runs that hold something this one needs, whatever their number, or wait for it ahead of this one. */
function blockersOf(q, others) {
  const name = path.basename(q.file);
  return others.filter(e => !e.choosing && e.resources.some(r => q.entry.resources.includes(r))
    && (e.state === 'running' || e.seq < q.entry.seq || (e.seq === q.entry.seq && e.name < name)))
    .sort((a, b) => a.seq - b.seq || (a.name < b.name ? -1 : 1));
}
/** Waits until nothing is ahead. Returns the first blocker instead when `noWait` and there is one. */
async function waitForTurn(q, { noWait, onBlocked }) {
  let polledAt = 0, steadySince = 0;
  const seen = new Map();
  for (;;) {
    // The others gave up on this run while it was stopped: it has lost its place.
    if (!fs.existsSync(q.file)) await takeNumber(q);
    // After a sleep of the machine every beat looks old until its run has woken up too, so ages are
    // judged only once this process has polled without a gap for longer than a beat takes.
    const nowMs = Date.now();
    if (nowMs - polledAt > 2 * BEAT_MS) steadySince = nowMs;
    const step = Math.min(nowMs - polledAt, 2 * BEAT_MS);   // a sleep is not time in which a command went on
    polledAt = nowMs;
    const judgeAge = nowMs - steadySince > BEAT_MS + QUEUE_POLL_MS;
    const others = readQueue(q).filter(e => {
      const s = seen.get(e.name);
      if (s?.beatAt === e.beatAt) s.quietMs += step;
      else seen.set(e.name, { beatAt: e.beatAt, quietMs: 0 });
      if (entryCounts(e, judgeAge, seen.get(e.name))) return true;
      removeEntry(e.file);
      return false;
    });
    const choosing = others.some(e => e.choosing);
    const blockers = choosing ? [] : blockersOf(q, others);
    if (!choosing && !blockers.length) { updateEntry(q, { state: 'running' }); return null; }
    // In doubt: it stands only because ages are not judged yet.
    const inDoubt = e => !judgeAge && !entryCounts(e, true, seen.get(e.name));
    const joining = nowMs > q.patientUntil && others.find(e => e.choosing && !inDoubt(e));
    if (joining) return joining;
    if (blockers.length) {
      if (noWait && !inDoubt(blockers[0])) return blockers[0];
      if (!noWait) onBlocked(blockers[0], others);
    }
    await new Promise(r => setTimeout(r, choosing ? QUEUE_POLL_MS / 10 : QUEUE_POLL_MS));
  }
}

/** What a verify run of a ticket has to do now: its modules, and those whose earlier result does not hold. */
function planModules(t, opts) {
  const mods = verifyModules(t);
  if (!mods.length) fail(`${t.id} has no modules`);
  checkInputs(mods);
  const prevRaw = readJsonSafe(path.join(t.dir, 'evidence', 'last-run.json'));
  const prev = perModuleEvidence(prevRaw) ? prevRaw : null;   // a legacy file: every module runs
  return { mods, prev, rerun: modulesToRun(mods, prev, opts.all === true) };
}

/** Plans the run and waits for its turn. The files may change during the wait, so it is planned again after it. */
async function queueForVerify(t, opts) {
  const since = Date.now();
  let shown = null;
  // Its folder can be archived or moved during the wait; the entry goes with the process.
  const current = () => tryLoadTicket(t.dir).ticket
    ?? fail(`${t.id}: the ticket is no longer in ${path.relative(ROOT, t.dir).replace(/\\/g, '/')}; not verified`);
  for (;;) {
    const first = planModules(t, opts);
    if (!first.rerun.size) return { ...first, t, queue: null, queuedSeconds: 0 };   // every result is reused
    const q = await enqueue(t, [...first.rerun], opts['no-wait'] === true);
    const moduleOf = e => q.entry.modules.find(m => moduleResources(m).some(r => e.resources.includes(r)));
    const blocker = await waitForTurn(q, {
      noWait: opts['no-wait'] === true,
      onBlocked: (e, others) => {
        const module = moduleOf(e), now = `${e.name}\0${module}`;
        if (shown !== now) { current(); console.log(`${t.id}: waiting behind ${e.ticket} (${module})`); }
        // Another run of this same ticket owns the progress file.
        if (shown !== now && !others.some(o => o.ticket === t.id && o.root === q.entry.root && o.state === 'running')) {
          writeProgress(t, { pid: process.pid, state: 'queued', queuedAt: new Date(since).toISOString(), queue: { behind: e.ticket, module } });
        }
        shown = now;
      },
    });
    if (blocker) {
      leaveQueue(q);
      const behind = blocker.choosing ? 'a run that is joining the queue' : `${blocker.ticket} (${moduleOf(blocker)})`;
      fail(`${t.id}: verify would wait behind ${behind}; not started (--no-wait)`, EXIT_WOULD_WAIT);
    }
    t = current();
    const plan = planModules(t, opts);
    if ([...plan.rerun].flatMap(moduleResources).every(r => q.entry.resources.includes(r))) {
      const queuedSeconds = shown ? Math.round((Date.now() - since) / 1000) : 0;
      if (shown) console.log(`${t.id}: started after waiting ${fmtDuration(queuedSeconds)}`);
      return { ...plan, t, queue: q, queuedSeconds };
    }
    leaveQueue(q);   // it needs more than it holds: back into the queue
  }
}

async function cmdVerify(ticket, opts) {
  // Ctrl-C and a plain kill leave the queue too, through the exit handler of the entry.
  process.on('SIGINT', () => process.exit(130));
  process.on('SIGTERM', () => process.exit(143));
  const { t, mods, prev, rerun, queue, queuedSeconds } = await queueForVerify(ticket, opts);
  const evDir = path.join(t.dir, 'evidence');
  fs.mkdirSync(evDir, { recursive: true });
  const reused = mods.filter(m => !rerun.has(m));
  // The whole run is planned first, so that its progress can name every command (SPEC-0154).
  const plan = [];
  for (const m of mods.filter(x => rerun.has(x))) {
    const mc = CONFIG.modules[m];
    const cwd = path.join(ROOT, mc.cwd || m);
    (mc.verify || []).forEach((cmd, i) => {
      const shellCmd = process.platform === 'win32' ? cmd.replace(/^\.\/gradlew\b/, '.\\gradlew.bat') : cmd;
      plan.push({ module: m, command: cmd, cwd, shellCmd, logFile: path.join(evDir, `${m}-${i + 1}.log`) });
    });
  }
  const expected = expectedDurations();
  const progress = {
    pid: process.pid, state: 'running', startedAt: new Date().toISOString(), endedAt: null, phase: 'policy-check', current: null,
    running: [], reusedModules: reused,
    commands: plan.map((c, i) => ({
      index: i + 1, module: c.module, command: c.command, log: path.relative(t.dir, c.logFile).replace(/\\/g, '/'),
      expectedSeconds: expected(c.module, c.command), startedAt: null, exitCode: null, seconds: null,
    })),
  };
  writeProgress(t, progress);   // a new run also ends a verify step the agent announced earlier
  const policy = policyCheck({ base: opts.base || CONFIG.baseBranch });
  printPolicy(policy);
  for (const m of reused) {
    const r = prev.moduleRuns[m];
    const when = typeof r.ranAt === 'string' ? `${r.ranAt.slice(0, 10)} ${r.ranAt.slice(11, 16)} UTC` : 'earlier';
    console.log(`\n[${m}] reused: passed at ${when}, unchanged`);
  }

  // One command: its progress, its log, and its result line when it ends.
  const moduleRanAt = new Map();
  const ran = new Map(plan.map((c, i) => [i, null]));
  const setRunning = () => {
    progress.running.sort((a, b) => a - b);
    progress.current = progress.running.length ? progress.running[0] : null;
    writeProgress(t, progress);
  };
  const runCommand = async i => {
    const { module: m, command: cmd, cwd, shellCmd, logFile } = plan[i];
    const step = progress.commands[i];
    if (queue && !fs.existsSync(queue.file)) throw new Error('this run lost its place in the queue (it was stopped for minutes); run `spec verify` again');
    step.startedAt = new Date().toISOString();
    progress.phase = 'commands';
    progress.running.push(step.index);
    setRunning();
    console.log(`\n[${m}] ${shellCmd}`);
    const fd = fs.openSync(logFile, 'w');
    let start, exitCode;
    // Closed however the command ends, also when its log cannot be written (SPEC-0162).
    try {
      fs.writeSync(fd, `$ ${shellCmd}\n# cwd: ${path.relative(ROOT, cwd).replace(/\\/g, '/')}\n# started: ${new Date().toISOString()}\n\n`);
      start = Date.now();
      exitCode = await new Promise(resolve => {
        let child;
        try { child = spawn(shellCmd, { cwd, shell: true, stdio: ['ignore', fd, fd] }); } catch { resolve(1); return; }
        const holding = pids => queue && updateEntry(queue, { children: pids });
        if (child.pid) holding([...(queue?.entry.children ?? []), child.pid]);
        const ended = code => { holding(queue?.entry.children.filter(p => p !== child.pid)); resolve(code); };
        child.on('error', () => ended(1));
        child.on('close', code => ended(code ?? 1));
      });
    } finally {
      fs.closeSync(fd);
    }
    const seconds = Math.round((Date.now() - start) / 1000);
    recordDuration({ module: m, command: cmd, seconds, exitCode });
    Object.assign(step, { exitCode, seconds });
    progress.running = progress.running.filter(x => x !== step.index);
    setRunning();
    ran.set(i, { module: m, command: cmd, exitCode, seconds, log: path.relative(t.dir, logFile).replace(/\\/g, '/'), ranAt: moduleRanAt.get(m) });
    console.log(`[${m}] exit ${exitCode} after ${seconds}s, log: ${path.relative(ROOT, logFile).replace(/\\/g, '/')}`);
    if (exitCode !== 0) {
      const tail = fs.readFileSync(logFile, 'utf8').split(/\r?\n/).slice(-40).join('\n');
      console.log(tail.replace(/^/gm, `  [${m}] | `));
    }
  };
  // A module's own commands run one after another; modules run side by side (SPEC-0155) within the
  // limit, a consumer after the modules it consumes, and never two with the same `lock`.
  const moduleFailed = new Set(), moduleFp = new Map();
  const runModule = async m => {
    moduleRanAt.set(m, new Date().toISOString());
    try {
      for (let i = 0; i < plan.length; i++) if (plan[i].module === m) await runCommand(i);
    } catch (e) {
      // The engine itself failed (a log it cannot write, …): the module fails, and its commands
      // that did not end are recorded without an exit code.
      moduleFailed.add(m);
      console.log(`[${m}] error: ${e?.message || e}`);
      progress.running = progress.running.filter(idx => plan[idx - 1]?.module !== m);
      setRunning();
    }
    // Taken when the module's own commands end, so an edit while other modules still run is stale.
    moduleFp.set(m, fingerprint([m]));
  };
  const limit = verifyConcurrency();
  const lockOf = m => (typeof CONFIG.modules[m]?.lock === 'string' ? CONFIG.modules[m].lock : null);
  const waiting = mods.filter(m => rerun.has(m));
  const active = new Set(), finished = new Set();
  const ready = m => producersIn(mods, m).every(p => !rerun.has(p) || finished.has(p))
    && !(lockOf(m) && [...active].some(a => lockOf(a) === lockOf(m)));
  await new Promise(resolveAll => {
    const pump = () => {
      if (!waiting.length && !active.size) { resolveAll(); return; }
      while (waiting.length && active.size < limit) {
        let i = waiting.findIndex(ready);
        // Nothing running and nothing ready can only be a cycle in `impacts`: the first waiting module goes.
        if (i < 0 && !active.size) i = 0;
        if (i < 0) break;
        const m = waiting.splice(i, 1)[0];
        active.add(m);
        runModule(m).catch(() => { moduleFailed.add(m); }).finally(() => { active.delete(m); finished.add(m); pump(); });
      }
    };
    pump();
  });

  // Every module's commands in plan order: this run's, or the reused earlier ones.
  const commands = [];
  const moduleRuns = {};
  for (const m of mods) {
    if (rerun.has(m)) {
      const own = plan.map((c, i) => (c.module !== m ? null : ran.get(i) ?? {
        module: m, command: c.command, exitCode: null, seconds: null,
        log: path.relative(t.dir, c.logFile).replace(/\\/g, '/'), ranAt: moduleRanAt.get(m) ?? null,
      })).filter(Boolean);
      commands.push(...own);
      moduleRuns[m] = {
        fingerprint: moduleFp.get(m) ?? fingerprint([m]), commands: [...moduleCommands(m)],
        result: !moduleFailed.has(m) && own.every(c => c.exitCode === 0) ? 'pass' : 'fail',
        ranAt: moduleRanAt.get(m) ?? new Date().toISOString(), reused: false,
      };
    } else {
      const r = prev.moduleRuns[m];
      commands.push(...(Array.isArray(prev.commands) ? prev.commands : [])
        .filter(c => c && c.module === m).map(c => ({ ...c, ranAt: c.ranAt ?? r.ranAt, reused: true })));
      moduleRuns[m] = { ...r, reused: true };
    }
  }
  const result = !policy.errors.length && Object.values(moduleRuns).every(r => r.result === 'pass') ? 'pass' : 'fail';
  const evidence = { ranAt: new Date().toISOString(), result, queuedSeconds, modules: mods, policy, commands, moduleRuns };
  fs.writeFileSync(path.join(evDir, 'last-run.json'), JSON.stringify(evidence, null, 2) + '\n');
  Object.assign(progress, { state: result === 'pass' ? 'passed' : 'failed', endedAt: new Date().toISOString(), current: null, running: [] });
  writeProgress(t, progress);
  const fresh = loadTicket(t.dir);
  logTo(fresh, `verify run: ${result}`);
  saveTicket(fresh);
  console.log(`\nverify: ${result.toUpperCase()} (evidence/last-run.json)`);
  process.exit(result === 'pass' ? 0 : 1);
}

function cmdArchive(t) {
  if (t.meta.status !== 'done') fail(`${t.id} is at ${t.meta.status}; only done tickets can be archived`);
  t.meta.autopilot = false;
  logTo(t, 'archived');
  const target = moveToArchive(t);
  console.log(`${t.id} archived to ${relDir(target)}`);
}

/**
 * Closes a ticket that will not be implemented (SPEC-0040): superseded, merged or dropped. It keeps
 * its documents and history in the archive, where gates, ci and the hooks no longer see it. A done
 * ticket is archived instead. The PreToolUse hook reserves this for humans, like approve.
 */
function cmdWithdraw(t, reason) {
  if (!reason.trim()) fail(`usage: ${CLI} withdraw <id> "<reason>"`);
  if (t.archived) fail(`${t.id} is already archived`);
  if (t.meta.status === 'done') fail(`${t.id} is done; archive it with \`${CLI} archive ${t.id}\``);
  // A withdraw by an engine from before SPEC-0162 that could not move the folder; moving it is a
  // manual fix. Since SPEC-0162 a failed move leaves the ticket as it was.
  if (t.meta.status === 'withdrawn') fail(`${t.id} is already withdrawn but still in specs/changes; move its folder to specs/archive`);
  // Checked before anything is written, so a failed move cannot leave a half-withdrawn ticket.
  const target = path.join(ARCHIVE, path.basename(t.dir));
  if (fs.existsSync(target)) fail(`${relDir(target)} already exists; nothing was changed`);
  const from = t.meta.status === 'blocked' ? (t.meta.blocked_from || 'proposal') : t.meta.status;
  const oneLine = reason.replace(/\r?\n/g, ' ');
  Object.assign(t.meta, {
    status: 'withdrawn', withdrawn_from: from, withdrawn_reason: oneLine,
    awaiting: '', autopilot: false, blocked_from: '', blocked_reason: '',
  });
  clearChangesRequested(t);
  logTo(t, `withdrawn: ${oneLine}`);
  moveToArchive(t);
  console.log(`${t.id} withdrawn (was ${from}) and moved to ${relDir(target)}`);
}

/**
 * Moves the ticket to specs/archive, then saves it there without its run logs and autopilot state.
 * The move comes first: if it fails (EPERM while another program holds the folder on Windows, a
 * folder of that name already archived), nothing of the ticket was changed (SPEC-0162).
 */
function moveToArchive(t) {
  const target = path.join(ARCHIVE, path.basename(t.dir));
  try {
    fs.mkdirSync(ARCHIVE, { recursive: true });
    fs.renameSync(t.dir, target);
  } catch (e) {
    fail(`could not move ${relDir(t.dir)} to ${relDir(ARCHIVE)}: ${e.code || e.message}; nothing was changed`);
  }
  Object.assign(t, { dir: target, file: path.join(target, 'ticket.md'), archived: true });
  saveTicket(t);
  const evDir = path.join(target, 'evidence');
  if (fs.existsSync(evDir)) fs.readdirSync(evDir).filter(f => f.endsWith('.log')).forEach(f => fs.rmSync(path.join(evDir, f)));
  fs.rmSync(autopilotFile(t), { force: true });
  fs.rmSync(progressFile(t), { force: true });
  return target;
}

function cmdCi(opts) {
  let failed = false;
  const pc = policyCheck({ base: opts.base || CONFIG.baseBranch });
  printPolicy(pc);
  failed ||= pc.errors.length > 0;
  for (const t of activeTickets()) {
    const reached = t.meta.status === 'blocked' ? t.meta.blocked_from : t.meta.status;
    const passed = STAGES.slice(0, STAGES.indexOf(reached)).filter(s => GATES[s]);
    for (const s of passed) {
      const r = runGate(t, s, { skipPolicy: true, freshness: false, recheck: true });
      if (r.errors.length) { printGate(t, s, r); failed = true; }
    }
    console.log(`${t.id} (${t.meta.status}): ${passed.length} passed gate(s) re-checked`);
  }
  process.exit(failed ? 1 : 0);
}

// ---------------------------------------------------------------------------------------------
// Claude Code hooks

// ---------------------------------------------------------------------------------------------
// Installing the workflow into another repository (SPEC-0086)

/** The files every repository shares unchanged: the engine, templates, skills, reviewer agent and hook block. */
function engineFiles() {
  const list = (dir, pick) => (fs.existsSync(path.join(ROOT, dir)) ? fs.readdirSync(path.join(ROOT, dir)).filter(pick).sort() : []);
  return [
    'specs/tools/spec.mjs',
    'specs/tools/settings-hooks.json',
    ...list('specs/templates', f => f.endsWith('.md')).map(f => `specs/templates/${f}`),
    ...list('.claude/skills', d => d.startsWith('spec-') && fs.existsSync(path.join(ROOT, '.claude/skills', d, 'SKILL.md'))).map(d => `.claude/skills/${d}/SKILL.md`),
    '.claude/agents/spec-reviewer.md',
  ].filter(f => fs.existsSync(path.join(ROOT, f)));
}

/** What the engine writes into ticket folders for one checkout only: a repository with it ignores these (SPEC-0167). */
const IGNORE_LINES = ['specs/*/*/.autopilot.json', 'specs/*/*/evidence/progress.json', 'specs/*/*/evidence/*.log'];
/** The lines of IGNORE_LINES that a .gitignore's text lacks. Git ignores a line's trailing blanks; so does this. */
function missingIgnoreLines(text) {
  const have = new Set(text.split('\n').map(l => l.replace(/ *\r?$/, '')));
  return IGNORE_LINES.filter(l => !have.has(l));
}
/** A .gitignore's text with the missing lines at its end, in its own kind of line break. */
function withIgnoreLines(text) {
  const eol = /^[^\n]*\r\n/.test(text) ? '\r\n' : '\n';
  const missing = missingIgnoreLines(text);
  return text + (missing.length && text && !text.endsWith('\n') ? eol : '') + missing.map(l => l + eol).join('');
}

/** Content without carriage returns, so a checkout's line endings do not count as drift. */
const normalised = (file) => fs.readFileSync(file).toString('latin1').replace(/\r/g, '');

/** The spec hook commands and permission in a repository's .claude/settings.json; other keys are kept. */
function mergeSettings(existing) {
  const hooks = readJson(path.join(SPECS, 'tools', 'settings-hooks.json')).hooks;
  const isSpec = (entry) => (entry.hooks ?? []).some(h => /specs\/tools\/spec\.mjs"?\s+hook\b/.test(h.command ?? ''));
  const out = { ...existing, permissions: { ...(existing.permissions ?? {}) }, hooks: { ...(existing.hooks ?? {}) } };
  out.permissions.allow = unique([...(out.permissions.allow ?? []), 'Bash(node specs/tools/spec.mjs:*)']);
  for (const [event, entries] of Object.entries(hooks)) {
    out.hooks[event] = [...(out.hooks[event] ?? []).filter(e => !isSpec(e)), ...entries];
  }
  return out;
}

function cmdInstall(args, opts) {
  if (!args[0]) fail(`usage: ${CLI} install <repo> [--prefix XX] [--project "Name"] | install <repo> --check`);
  const target = path.resolve(process.cwd(), args[0]);
  if (!fs.existsSync(path.join(target, '.git'))) fail(`${target} is not a git repository`);
  if (path.resolve(target) === path.resolve(ROOT)) fail('cannot install into the repository the engine comes from');
  const files = engineFiles();
  // As bytes (latin1): the file is the repository's own, whatever its encoding.
  const ignoreFile = path.join(target, '.gitignore');
  const ignoreStat = fs.lstatSync(ignoreFile, { throwIfNoEntry: false });
  if (ignoreStat && !ignoreStat.isFile()) fail(`${ignoreFile} is not a regular file, and git reads no other (no link either); replace it with one first`);
  const ignored = ignoreStat ? fs.readFileSync(ignoreFile, 'latin1') : '';

  if (opts.check) {
    const drift = files.filter(f => {
      const there = path.join(target, f);
      return !fs.existsSync(there) || normalised(there) !== normalised(path.join(ROOT, f));
    });
    if (drift.length) {
      console.log(`${drift.length} engine file(s) differ from ${relDir(SPECS)}/.. — run \`${CLI} install ${args[0]}\`:`);
      drift.forEach(f => console.log(`  ${f}`));
    }
    const missing = missingIgnoreLines(ignored);
    if (missing.length) {
      console.log(`${missing.length} line(s) of the engine missing in .gitignore — run \`${CLI} install ${args[0]}\`:`);
      missing.forEach(l => console.log(`  ${l}`));
    }
    if (drift.length || missing.length) process.exit(1);
    return console.log(`${target}: the spec workflow engine is up to date (${files.length} files).`);
  }

  const written = [];
  const write = (rel, content, { overwrite }) => {
    const p = path.join(target, rel);
    if (!overwrite && fs.existsSync(p)) return;
    fs.mkdirSync(path.dirname(p), { recursive: true });
    fs.writeFileSync(p, content);
    written.push(rel);
  };
  for (const f of files) write(f, fs.readFileSync(path.join(ROOT, f)), { overwrite: true });

  // Starter files: written once, then owned by the repository.
  const prefix = typeof opts.prefix === 'string' ? opts.prefix.toUpperCase() : 'SPEC';
  if (!/^[A-Z][A-Z0-9]{0,7}$/.test(prefix)) fail('--prefix must be 1–8 capital letters or digits, starting with a letter');
  const project = typeof opts.project === 'string' ? opts.project : path.basename(target);
  const starter = {
    project,
    idPrefix: prefix,
    baseBranch: CONFIG.baseBranch,
    types: CONFIG.types,
    approvals: CONFIG.approvals,
    autopilot: CONFIG.autopilot,
    git: CONFIG.git,
    modules: {},
    hooks: { deny: [] },
  };
  write('specs/config.json', JSON.stringify(starter, null, 2) + '\n', { overwrite: false });
  write('specs/policies/architecture-policies.md', starterPolicies(project), { overwrite: false });
  write('specs/policies/rules.json', JSON.stringify({ rules: [] }, null, 2) + '\n', { overwrite: false });
  write('specs/project.md', starterProject(project), { overwrite: false });
  const readme = path.join(SPECS, 'README.md');
  if (fs.existsSync(readme)) write('specs/README.md', fs.readFileSync(readme), { overwrite: false });
  write('specs/changes/.gitkeep', '', { overwrite: false });
  write('specs/archive/.gitkeep', '', { overwrite: false });

  const settingsFile = path.join(target, '.claude', 'settings.json');
  const existing = readJsonSafe(settingsFile) ?? {};
  const merged = JSON.stringify(mergeSettings(existing), null, 2) + '\n';
  if (!fs.existsSync(settingsFile) || fs.readFileSync(settingsFile, 'utf8') !== merged) write('.claude/settings.json', merged, { overwrite: true });

  if (missingIgnoreLines(ignored).length) write('.gitignore', Buffer.from(withIgnoreLines(ignored), 'latin1'), { overwrite: true });

  // `-dirty` when the engine is installed from uncommitted changes, so the stamp never names a
  // commit that does not contain what was copied.
  const dirty = (git(['status', '--porcelain', '--', ...files], { allowFail: true }) || '').trim() ? '-dirty' : '';
  const commit = (git(['rev-parse', '--short', 'HEAD'], { allowFail: true }) || '').trim() + dirty;
  fs.writeFileSync(path.join(target, 'specs', 'tools', '.spec-tooling'), `installed from ${path.basename(ROOT)} ${commit} on ${today()}\n`);

  console.log(`Installed the spec workflow into ${target} (${written.length} file(s) written):`);
  written.forEach(f => console.log(`  ${f}`));
  console.log(`Next: set modules in specs/config.json, write specs/policies/architecture-policies.md and specs/project.md.`);
}

function starterPolicies(project) {
  return `# ${project} Architecture Policies

These are the rules every spec ticket in this repository is designed against (\`design.md\` → Policy
Compliance) and verified against (\`verification.md\` → Policy Review). Each policy has a **Rule**,
a **Why** and a **Check** (\`auto\` rules live in [\`rules.json\`](rules.json); \`review\` questions
are answered by the agent and the spec-reviewer).

Headings must stay in the form \`### P-NN — Title\`: the spec CLI parses them.

---

### P-01 — Test first, every acceptance criterion is proven by an automated test

- **Rule:** each AC maps to at least one automated test written before the implementation is
  complete. Production code changes come with test changes.
- **Why:** an AC without a test is an opinion; the verify stage cannot confirm it.
- **Check:** review.

### P-02 — Simplicity and dependencies

- **Rule:** implement the smallest change that meets the acceptance criteria. No new framework or
  library without a decision recorded in design.md (Alternatives & Decisions).
- **Why:** every dependency is a long-term cost.
- **Check:** review.

### P-03 — Documentation follows behaviour

- **Rule:** when behaviour changes, the README or docs that describe it change in the same ticket.
- **Why:** stale docs mislead people and agents.
- **Check:** review.
`;
}

function starterProject(project) {
  return `# ${project} — project guide for the spec workflow

The \`spec-*\` skills read this file for what is specific to this repository. Keep it short and
factual.

## Where to read first

<!-- Documentation, specs and decisions to read before proposing or designing a change. -->

## Structure and closest examples

<!-- Modules and their layout; the existing code to follow for common kinds of change. -->

## Contracts and code generation

<!-- Where contracts live and how generated code is rebuilt, or "None". -->

## Tests

<!-- Test framework, where tests live, how to run one test, integration-test base classes. -->
`;
}

async function stdinText() {
  if (process.stdin.isTTY) return '';
  let s = '';
  for await (const chunk of process.stdin) s += chunk;
  return s;
}

async function stdinJson() {
  const s = await stdinText();
  try { return JSON.parse(s || '{}'); } catch { return {}; }
}

function deny(msg) {
  process.stderr.write(msg + '\n');
  process.exit(2);
}

// --- hooks: what a shell line runs (SPEC-0165) ---------------------------------------------------
// Whether a line runs `spec.mjs approve` or only mentions it depends on its quotes, here-documents and
// programs. This reads just enough of bash and PowerShell to tell; it runs and expands nothing. What it
// cannot read it says so, and a line that names a human-only command is then denied.

const HUMAN_COMMANDS = ['approve', 'withdraw', 'request-changes'];
const ANY_HUMAN = new RegExp(HUMAN_COMMANDS.join('|'));
// As a word of its own: not a part of a path, a file name or a /pattern/.
const HUMAN_ONLY = new RegExp(`(?<![\\w/-])(${HUMAN_COMMANDS.join('|')})(?![\\w/-]|\\.\\w)`);
const ADJACENT = new RegExp(`spec\\.mjs["']?\\s+["']?(${HUMAN_COMMANDS.join('|')})\\b`, 'i');
const SHELLS = new Set(['bash', 'sh', 'zsh', 'dash', 'ksh', 'eval', 'powershell', 'pwsh', 'cmd', 'iex', 'invoke-expression']);
// Programs whose arguments and input are text and never commands. `sed`, `awk` and `xargs` are, too, unless told to run some.
const TEXT_PROGRAMS = new Set(['echo', 'printf', 'grep', 'egrep', 'fgrep', 'rg', 'cat', 'tee', 'head', 'tail', 'sort', 'uniq', 'wc', 'cut', 'tr', 'jq', 'nl', 'column',
  'diff', 'cmp', 'less', 'ls', 'stat', 'test', '[', '[[', 'write-output', 'write-host', 'select-string', 'select-object', 'set-content', 'add-content', 'out-file']);
// Programs that write the files in their arguments.
const WRITERS = new Set(['tee', 'cp', 'mv', 'ln', 'set-content', 'add-content', 'out-file']);
// Programs that do not run the files they are given.
const FILE_PROGRAMS = new Set(['cd', 'pushd', 'git', 'gh', 'chmod', 'rm', 'mv', 'cp', 'ln', 'mkdir', 'touch']);
// Words in front of a command or an assignment, which is read as if it stood alone; with their options that take a value.
const PREFIXES = new Map([['timeout', 'ks'], ['env', 'uC'], ['command', ''], ['nohup', ''], ['sudo', 'ughpCDRTU'], ['nice', 'n'], ['stdbuf', 'ioe'], ['exec', 'a'],
  ['export', ''], ['local', ''], ['declare', ''], ['readonly', '']]);
const LONG_WITH_VALUE = /^--(user|group|host|prompt|chdir|chroot|role|type|other-user|command-timeout|close-from|signal|kill-after|unset|adjustment|input|output|error)$/;
// Programs whose output is what they found, and not a text of the line. It counts only where a shell or `xargs` gets it.
const SEARCHES = new Set(['grep', 'egrep', 'fgrep', 'rg', 'select-string', 'git', 'gh']);
const DOCUMENT = /\.(md|txt|json|ya?ml|csv|html|log)$/;
const TEXT_SUBCOMMANDS = { git: ['commit', 'tag', 'notes', 'log', 'grep', 'show', 'diff'], gh: ['pr', 'issue', 'release'] };
const SHELL_KEYWORDS = new Set(['if', 'then', 'elif', 'else', 'while', 'until', 'do', 'time', '!']);
const MAX_NESTING = 8;

const unquoted = text => text.replace(/[\\`]\r?\n|\$(?=['"])|["'`\\^]/g, '');
/** The human-only command a text names after `spec.mjs`, or null. */
function namedCommand(text) {
  for (const s of [text, unquoted(text)]) {
    const at = s.search(/spec\.mjs/i);
    const found = at >= 0 && HUMAN_ONLY.exec(s.slice(at));
    if (found) return found[1];
  }
  return null;
}
const lastPart = word => word.text.split(/[\\/]/).at(-1).toLowerCase();
const isCli = word => lastPart(word) === 'spec.mjs';
/** The text of a word without the source of its substitutions, whose commands are listed on their own. */
const literal = ({ text, sources = [] }) => sources.reduce((t, source) => t.replace(source, () => ' '), text);
const programName = word => lastPart(word).replace(/\.exe$/, '');
const programOf = cmd => (cmd.words.length ? programName(cmd.words[0]) : '');

/**
 * The simple commands of a line: { words: [{ text, expands }], values, docs, writes, reads, piped, pipes, top }.
 * A substitution stays in the text of its word as it was written, and its commands are listed on their own.
 * `values` are the assignments in front, `docs` the here-documents, `writes` and `reads` the files of redirections,
 * `piped` and `pipes` whether a pipe leads to it and from it, `nested` whether it stands in a group, a substitution
 * or the text for a shell, `top` whether it stands in the line itself and without a prefix such as `timeout 5`.
 * Dialects: bash, powershell, and cmd for the text of `cmd /c`. With `asText` only the substitutions of the text
 * count. Throws when a quote, bracket or here-document does not end.
 */
function readShell(text, dialect, depth = 0, asText = false) {
  const ps = dialect !== 'bash', dos = dialect === 'cmd', escape = ps ? '`' : '\\';
  const commands = [], docsToCome = [];
  if (ps && !dos) text = text.replace(/[\u2018-\u201b]/g, "'").replace(/[\u201c-\u201e]/g, '"');   // typographic quotes are quotes there
  let i = 0;
  const unreadable = what => { throw new Error(`unreadable: ${what}`); };
  const nest = read => {
    if (++depth > MAX_NESTING) unreadable('nesting');
    const r = read();
    depth--;
    return r;
  };
  const nestedLine = line => nest(() => commands.push(...readShell(line, dialect, depth).map(c => ({ ...c, top: false, nested: true }))));
  const isSpace = c => c === ' ' || c === '\t' || c === '\r';

  // --- parts of a word; each starts at its first character and adds to `w` ---
  const addSource = (w, start) => { const source = text.slice(start, i); w.text += source; w.expands = true; (w.sources ??= []).push(source); };
  const substitution = (w, start) => { nest(() => list(')', text[start] === '>')); addSource(w, start); };
  function dollar(w, quoted) {
    const start = i, next = text[i + 1];
    const sum = next === '(' && arithmetic(i + 1);
    if (next === '(' && !sum) { i += 2; substitution(w, start); return; }
    if (sum) i = sum;
    else if (next === '{') {
      for (i += 2; text[i] !== '}';) {
        if (i >= text.length) unreadable('${');
        if (text[i] === escape) i += 2;
        else if (text[i] === '"') { i++; doubleQuoted({ text: '' }); }
        else if (text[i] === "'" && !ps && !quoted) { i++; singleQuoted({ text: '' }); }
        else if (text[i] === '$') dollar({ text: '' }, true);
        else if (text[i] === '`') backticks({ text: '' });
        else i++;
      }
      i++;
    } else if (!ps && !quoted && next === "'") { i += 2; ansiQuoted(w); return; }
    else if (!ps && !quoted && next === '"') { i++; return; }
    else i += 1 + (/^(\w+|[#?$!@*-])/.exec(text.slice(i + 1, i + 200))?.[0].length ?? 0);
    w.text += text.slice(start, i);
    if (i > start + 1) w.expands = true;
  }
  /** The end of `((…))` at `from`, whose commands it lists, or 0 when it is none, such as a subshell in a subshell. */
  function arithmetic(from) {
    if (ps || !text.startsWith('((', from)) return 0;
    let open = 2, k = from + 2;
    for (; open > 1; k++) {
      if (k >= text.length || text[k] === '\n') return 0;
      if (text[k] === '(') open++;
      else if (text[k] === ')') open--;
    }
    if (text[k] !== ')') return 0;
    textWithCommands(text.slice(from + 2, k - 1));
    return k + 1;
  }
  function backticks(w) {
    const start = i++;
    let inner = '';
    for (; text[i] !== '`'; i++) {
      if (i >= text.length) unreadable('`');
      if (text[i] === '\\' && /[\\`$]/.test(text[i + 1] ?? '')) i++;
      inner += text[i];
    }
    i++;
    nestedLine(inner);
    addSource(w, start);
  }
  function doubleQuoted(w) {
    for (;;) {
      const c = text[i];
      if (c === undefined) unreadable('"');
      if (c === '"') {
        i++;
        if (!ps || text[i] !== '"') return;
        w.text += '"'; i++;
      } else if (c === escape) {
        const next = text[i + 1] ?? '';
        if (next !== '\n') w.text += ps || /["\\$`]/.test(next) ? next : c + next;
        i += 2;
      } else if (c === '$') dollar(w, true);
      else if (c === '`') backticks(w);
      else { w.text += c; i++; }
    }
  }
  function singleQuoted(w) {
    for (;;) {
      const end = text.indexOf("'", i);
      if (end < 0) unreadable("'");
      w.text += text.slice(i, end);
      i = end + 1;
      if (!ps || text[i] !== "'") return;
      w.text += "'"; i++;
    }
  }
  function ansiQuoted(w) {   // $'…'
    for (; text[i] !== "'"; i++) {
      if (i >= text.length) unreadable("$'");
      if (text[i] !== '\\') { w.text += text[i]; continue; }
      const [, hex, octal] = /^\\(?:(?:x|u|U)([\da-fA-F]{1,8})|([0-7]{1,3}))/.exec(text.slice(i, i + 10)) ?? [];
      const code = hex ? parseInt(text[i + 1] === 'x' ? hex.slice(0, 2) : text[i + 1] === 'u' ? hex.slice(0, 4) : hex, 16) : octal ? parseInt(octal, 8) : 0;
      if (code > 0 && code <= 0x10ffff) {
        w.text += String.fromCodePoint(code);
        i += octal ? octal.length : 1 + Math.min(hex.length, { x: 2, u: 4, U: 8 }[text[i + 1]]);
      } else { i++; if (!/[\\'"]/.test(text[i] ?? '')) w.expands = true; w.text += text[i] ?? ''; }
    }
    i++;
  }
  /** @'…'@ and @"…"@: the text between the line breaks. False when it is none. */
  function hereString(w) {
    const open = /^@(['"])[ \t]*\r?\n/.exec(text.slice(i, i + 200));
    if (!open) return false;
    const end = text.indexOf(`\n${open[1]}@`, i + open[0].length - 1);
    if (end < 0) unreadable('@' + open[1]);
    const body = text.slice(i + open[0].length, end);
    if (open[1] === '"') textWithCommands(body);
    w.text += body;
    i = end + 3;
    return true;
  }
  /** Lists the commands that run inside a text, such as an unquoted here-document. */
  const textWithCommands = body => nest(() => commands.push(...readShell(body, dialect, depth, true)));
  function word() {
    const w = { text: '', expands: false, bare: true };
    for (; i < text.length;) {
      const c = text[i];
      if (isSpace(c) || c === '\n' || ';&|()'.includes(c) || (ps && '{},'.includes(c))) break;
      if (c === '<' || c === '>') {
        if (ps || text[i + 1] !== '(') break;
        const start = i;
        i += 2;
        substitution(w, start);
      } else if (c === escape) {
        if (text[i + 1] === '\n') { i += 2; continue; }
        w.text += text[i + 1] ?? ''; w.bare = false; i += 2;
      } else if (c === '"') { i++; w.bare = false; doubleQuoted(w); }
      else if (c === "'" && !dos) { i++; w.bare = false; singleQuoted(w); }
      else if (c === '$') dollar(w, false);
      else if (c === '`') backticks(w);
      else if (ps && c === '@' && hereString(w)) w.bare = false;
      else { if (c === '{' || (ps && c === '@' && !w.text)) w.expands = true; w.text += c; i++; }
    }
    return w;
  }
  function takeDocs() {   // `i` is at the start of a line
    for (const { cmd, end, quoted, tabs } of docsToCome.splice(0)) {
      const start = i;
      for (;;) {
        if (i >= text.length) unreadable('<<');
        const eol = text.indexOf('\n', i), stop = eol < 0 ? text.length : eol;
        const line = text.slice(i, stop).replace(/\r$/, '');
        const at = i;
        i = Math.min(stop + 1, text.length);
        if ((tabs ? line.replace(/^\t+/, '') : line) !== end) { if (eol < 0) unreadable('<<'); continue; }
        const body = text.slice(start, at);
        cmd.docs.push(quoted ? body : body.replace(/\\([$`\\])/g, '$1'));
        if (!quoted) textWithCommands(body);
        break;
      }
    }
  }

  /** Skips the pattern in front of a branch of `case`; `esac` is left to be read as a word. */
  function casePattern() {
    for (;;) {
      if (isSpace(text[i]) || text[i] === '\n') i++;
      else if (text[i] === '#') { const eol = text.indexOf('\n', i); i = eol < 0 ? text.length : eol; }
      else break;
    }
    if (/^esac(?!\w)/.test(text.slice(i, i + 5))) return;
    if (text[i] === '(') i++;
    for (; text[i] !== ')';) {
      if (isSpace(text[i]) || text[i] === '|') { i++; continue; }
      const start = i;
      word();
      if (i === start) unreadable('case');
    }
    i++;
  }
  /** Takes `timeout 5`, `env X=1` and the like, and PowerShell's `$x =`, off the front of a command. */
  function withoutPrefix(cmd) {
    const set = ps && /^(?:\[[\w.]+\])?\$[\w:]+(?:\+?=([^]*))?$/.exec(cmd.words[0]?.text ?? '');
    if (set && (set[1] !== undefined || cmd.words[1]?.text === '=')) {
      cmd.words.splice(0, set[1] === undefined ? 2 : 1, ...(set[1] ? [{ ...cmd.words[0], text: set[1], expands: false }] : []));
      cmd.sets = true;
    }
    let k = 0;
    while (!ps && k < cmd.words.length && PREFIXES.has(programName(cmd.words[k]))) {
      const withValue = PREFIXES.get(programName(cmd.words[k]));
      for (k++; /^(-|\d|\w+=)/.test(cmd.words[k]?.text ?? ''); k++) {
        const t = cmd.words[k].text;
        if (/^\w+=/.test(t)) cmd.values.push(cmd.words[k]);
        else if (/^-\w+$/.test(t) && [...t].findIndex((o, n) => n && withValue.includes(o)) === t.length - 1) k++;
        else if (LONG_WITH_VALUE.test(t)) k++;
      }
    }
    if (k) Object.assign(cmd, { words: cmd.words.slice(k), top: false });
    return cmd;
  }

  /** Reads commands up to `close`, the end of the text without one; `piped` tells of the first command. */
  function list(close, piped = false) {
    const top = !close && depth === 0;
    let cmd;
    const fresh = () => { cmd = { words: [], values: [], docs: [], writes: [], reads: [], piped, pipes: false, top, nested: !top }; piped = false; };
    const isEmpty = () => !cmd.words.length && !cmd.values.length;
    const endCommand = () => { if (!isEmpty() || cmd.writes.length) commands.push(withoutPrefix(cmd)); fresh(); };
    const group = end => { i++; nest(() => list(end, cmd.piped)); };
    fresh();
    for (;;) {
      const c = text[i];
      if (c === undefined) {
        if (close || docsToCome.length) unreadable(close ?? '<<');
        endCommand();
        return;
      }
      if (isSpace(c) || (ps && c === ',')) { i++; continue; }
      if (c === escape && /^\r?\n/.test(text.slice(i + 1, i + 3))) { i = text.indexOf('\n', i) + 1; continue; }
      if (c === '\n') {
        i++;
        takeDocs();
        piped = cmd.piped && isEmpty();   // `a |` goes on in the next line
        endCommand();
        continue;
      }
      if (c === '#' && !dos) { const eol = text.indexOf('\n', i); i = eol < 0 ? text.length : eol; continue; }
      if (ps && !dos && text.startsWith('<#', i)) { const end = text.indexOf('#>', i); if (end < 0) unreadable('<#'); i = end + 2; continue; }
      if (c === ')' || (c === '}' && (ps || (isEmpty() && /^\}(?![^\s;&|)<>])/.test(text.slice(i, i + 2)))))) {
        if (c !== close) unreadable(c);
        i++;
        endCommand();
        return;
      }
      const parameters = !ps && c === '(' && cmd.words.length === 1 && /^\(\s*\)/.exec(text.slice(i, i + 20));
      if (parameters) { i += parameters[0].length; fresh(); continue; }   // `f() { … }`: its body is read like any command
      const sum = isEmpty() && c === '(' && arithmetic(i);
      if (sum) { i = sum; continue; }
      if (ps && c === '(') {   // `node (Join-Path $PWD 'x') …`: a word that is computed
        const w = { text: '', expands: true, bare: true }, start = i++;
        substitution(w, start);
        cmd.words.push(w);
        continue;
      }
      if (c === '(') { group(')'); continue; }
      if (c === '{' && (ps || (isEmpty() && /\s/.test(text[i + 1] ?? '')))) { group('}'); continue; }
      if (!ps && c === ';' && /^;[;&]/.test(text.slice(i, i + 2))) { i += text.startsWith(';;&', i) ? 3 : 2; endCommand(); casePattern(); continue; }
      if (c === ';' || c === '|' || (c === '&' && (ps || text[i + 1] !== '>'))) {
        const pipe = c === '|' && text[i + 1] !== '|';
        i += pipe ? (!ps && text[i + 1] === '&' ? 2 : 1) : text[i + 1] === c ? 2 : 1;
        cmd.pipes = piped = pipe;
        endCommand();
        continue;
      }
      const redirection = /[<>&*\d]/.test(c) && /^(?:\d*|&|\*)(<<<|<<-?|<>|<&|>&|>>|>\||<(?!\()|>(?!\())/.exec(text.slice(i, i + 20));
      if (redirection) {
        const op = redirection[1];
        i += redirection[0].length;
        while (isSpace(text[i])) i++;
        const start = i, target = word();
        if (op === '<<<') cmd.words.push(target);
        else if (op.startsWith('<<') && !ps) docsToCome.push({ cmd, end: target.text, quoted: !target.bare, tabs: op === '<<-' });
        else (op.startsWith('<') ? cmd.reads : cmd.writes).push(target);
        if (i === start && i < text.length && !'\n&'.includes(text[i])) unreadable(op);
        continue;
      }
      const start = i, w = word();
      if (i === start) unreadable(c);   // an operator that is none here, such as `>(` in PowerShell
      if (!ps && w.text === 'in' && cmd.words[0]?.text === 'case') { fresh(); casePattern(); continue; }
      if (!ps && isEmpty() && w.bare && w.text === 'function') {   // `function f { … }`
        while (isSpace(text[i])) i++;
        word();
        i += /^\s*(\(\s*\))?\s*/.exec(text.slice(i, i + 50))[0].length;
        continue;
      }
      if (!isEmpty()) {
        if (!cmd.words.length && !ps && w.bare && /^\w+\+?=/.test(w.text)) cmd.values.push(w);
        else cmd.words.push(w);
      } else if (!ps && /^[A-Za-z_]\w*(\[[^\]]*\])?\+?=/.test(w.text)) cmd.values.push(w);
      else if (!(w.bare && SHELL_KEYWORDS.has(w.text))) cmd.words.push(w);
    }
  }
  if (depth > MAX_NESTING) unreadable('nesting');
  if (!asText) list(null);
  else {
    while (i < text.length) {
      if (text[i] === escape) i += 2;
      else if (text[i] === '$') dollar({ text: '' }, true);
      else if (text[i] === '`') backticks({ text: '' });
      else i++;
    }
  }
  return commands;
}

/** What a shell gets to run: the text, the dialect to read it in, and its other words. Null when it is no such text. */
function shellText(cmd) {
  const program = programOf(cmd), rest = cmd.words.slice(1).map(w => w.text);
  if (program === 'eval') return { text: rest.join(' '), dialect: 'bash', others: [] };
  if (program === 'iex' || program === 'invoke-expression') return { text: rest.join(' '), dialect: 'powershell', others: [] };
  const isPowershell = program === 'powershell' || program === 'pwsh';
  const flag = program === 'cmd' ? /^\/{1,2}[ck]$/i : isPowershell ? /^-c(o(m(m(a(nd?)?)?)?)?)?$/i : /^-[a-z]*c[a-z]*$/i;
  const at = rest.findIndex(w => flag.test(w));
  if (at < 0) return cmd.docs.length ? { text: cmd.docs.join('\n'), dialect: 'bash', others: rest } : null;
  const after = rest.slice(at + 1);
  if (program === 'cmd') return { text: after.join(' ').replaceAll('^', ''), dialect: 'cmd', others: [] };
  if (isPowershell) return { text: after.join(' '), dialect: 'powershell', others: [] };
  const k = after.findIndex(w => !w.startsWith('-'));
  return { text: after[k] ?? '', dialect: 'bash', others: [...after.slice(k + 1), ...cmd.docs] };
}
function onlyTakesText({ words, pipes }) {
  const program = programOf({ words });
  // `rg --pre <command>` and `git grep -O<pager>` run the value.
  if (words.some(w => /^(-O|--open-files-in-pager|--pre$|--pre=)/.test(w.text))) return false;
  if (TEXT_PROGRAMS.has(program)) return true;
  if (pipes && words.length === 1 && !words[0].bare && !words[0].expands && /\s/.test(words[0].text)) return true;   // PowerShell's `'text' | …`
  if ((program === 'sed' || program === 'awk') && ADJACENT.test(words.map(w => w.text).join(' '))) return false;
  // A script in a file may do anything.
  if ((program === 'sed' || program === 'awk') && words.some(w => /^(-[a-zA-Z]*f|--file(=|$))/.test(w.text))) return false;
  if (program === 'sed') return !words.some(w => /(^|[^a-zA-Z_])[gpiImM\d]*e[gpiImMw\d]*(\s|;|\}|$)/.test(w.text));   // `s/a/b/e` and `1e ls` run commands
  if (program === 'awk') {   // `print | "sh"`, but not `"a|b"`, `/a|b/`, `||` and `-F'|'`; in `1/2` no pattern starts
    const code = words.filter((w, k) => k > 0 && !w.text.startsWith('-F') && words[k - 1].text !== '-F').map(w => w.text.replace(/"[^"]*"|(?<![\w)\]]\s*)\/[^/\n]*\/|\|\|/g, ''));
    return !code.some(t => /system|getline|\|/.test(t));
  }
  if (program === 'xargs') {
    const at = words.findIndex((w, k) => k > 0 && !w.text.startsWith('-') && !/^-[a-zA-Z]*[InPdLsE]$/.test(words[k - 1].text));
    return at < 0 || FILE_PROGRAMS.has(programName(words[at])) || onlyTakesText({ words: words.slice(at) });
  }
  if (!Object.hasOwn(TEXT_SUBCOMMANDS, program)) return false;
  let k = 1;
  while (words[k]?.text.startsWith('-')) k += /^-[Cc]$/.test(words[k].text) ? 2 : 1;
  // `git -c core.editor='…' commit` runs the value.
  return TEXT_SUBCOMMANDS[program].includes(words[k]?.text) && !words.slice(1, k).some(w => namedCommand(w.text));
}
/** Is the word at `k` the script that the command runs: its program, or the first argument of `node`? */
const isScript = ({ words }, k) => k === 0 || (() => {
  let j = k - 1;
  while (j > 0 && words[j].text.startsWith('-')) j--;
  return programName(words[j]) === 'node';
})();
/**
 * The human-only command that one simple command of a line runs or may run, or null. The first rule that fits
 * decides. `line` tells of the whole line: `stays(cmd)`, whether the output of a command goes nowhere; `runsText()`,
 * whether something in it may run what a command writes; `startsWritten(cmd)`, whether it starts a file that the
 * line writes; `feeds()`, a human-only command in what can reach a variable; `anywhere()`, one in any place.
 */
function humanCommandOf(cmd, line, depth) {
  const { words, docs, values } = cmd, texts = words.map(w => w.text);
  const assigned = values.map(w => namedCommand(literal(w))).find(Boolean);
  if (assigned) return assigned;
  if (onlyTakesText(cmd)) return !line.stays(cmd) && line.runsText(null, SEARCHES.has(programOf(cmd))) ? namedCommand([...texts, ...docs].join(' ')) : null;
  if (line.startsWritten(cmd) && texts.some(t => HUMAN_COMMANDS.includes(t))) return texts.find(t => HUMAN_COMMANDS.includes(t));
  const shell = words.findIndex(w => SHELLS.has(programName(w)));   // `find . -exec bash -c "…"` too
  const run = shell >= 0 && shellText({ words: words.slice(shell), docs });
  if (run) {
    const outer = { ...line, runsText: (_, isSearch) => line.runsText(cmd, isSearch) };
    return readLine(run.text, run.dialect, depth + 1, outer).human ?? namedCommand([...texts.slice(0, shell), ...run.others].join(' '));
  }
  let isOther = false;
  for (let k = words.findIndex(isCli); k >= 0 && k < words.length; k++) {
    if (!isCli(words[k])) continue;
    const next = words[k + 1];
    if (HUMAN_COMMANDS.includes(next?.text)) return next.text;
    const isFilledIn = !next || next.expands || next.text === '{}' || texts.includes(`-I${next.text}`) || texts[texts.indexOf('-I') + 1] === next.text;
    if (texts.includes('xargs') && isFilledIn) return line.anywhere();
    if (next?.expands) return (ANY_HUMAN.exec(next.text) ?? ANY_HUMAN.exec(next.text.replace(/[{},]/g, '')))?.[0] ?? line.feeds();   // `appro{ve,}`
    if (isScript(cmd, k)) isOther = true;   // another command of the CLI; what follows is its text
    if (isOther && (k === 0 || programOf(cmd) === 'node')) break;   // `find` can run a second one
  }
  if (isOther) return null;
  // `$SPEC approve 1`: the line holds the CLI's name somewhere, so the variable may stand for it.
  const afterVariable = words.find((w, k) => k > 0 && words[k - 1].expands && HUMAN_COMMANDS.includes(w.text));
  // In the source of a substitution only the command right behind the CLI counts: its commands are judged on their own.
  return afterVariable?.text ?? namedCommand([...words.map(literal), ...docs].join(' ')) ?? ADJACENT.exec(texts.join(' '))?.[1] ?? null;
}
/** What the rules ask about a line with these commands; `outer` is the line whose text this one is. */
function lineFacts(text, commands, outer) {
  const writes = c => [...c.writes, ...(WRITERS.has(programOf(c)) ? c.words.slice(1) : [])];
  const written = new Set(commands.flatMap(writes).map(lastPart).filter(f => !/^(\d+|-|null|\.*)$/.test(f)));
  /** Does it start one of the files that the line writes? In `node check.mjs x.md` only the first file is started. */
  const startsWritten = (c, files = written) => {
    if (!files.size || onlyTakesText(c) || FILE_PROGRAMS.has(programOf(c))) return false;
    const isShell = SHELLS.has(programOf(c)) || ['source', '.'].includes(programOf(c)), isWritten = w => files.has(lastPart(w));
    const args = c.words.filter(w => !w.text.startsWith('-')), k = args.findIndex(w => isWritten(w) && (isShell || !DOCUMENT.test(lastPart(w))));
    return c.reads.some(isWritten) || (k >= 0 && !args.slice(1, k).some(w => /\.\w+$/.test(w.text))) || (isShell && c.words.some(w => w.expands));
  };
  const reads = c => ['read', 'mapfile', 'readarray'].includes(programOf(c));
  const getsText = c => c.piped || [...c.words, ...c.reads].some(w => w.text.startsWith('<('));
  const runsInput = c => getsText(c) && !onlyTakesText(c) && !reads(c) && !c.words.some((w, k) => isCli(w) && isScript(c, k));
  // A variable that gets text can be run: `$x`, `eval "$x"`, `ssh host "$x"`.
  const setsVariable = commands.some(c => c.sets || reads(c) || c.values.some(v => v.sources) || (programOf(c) === 'printf' && c.words[1]?.text === '-v'));
  const takesCode = w => SHELLS.has(programName(w)) || programName(w) === 'ssh';
  const runsVariable = c => c.words[0]?.sources || (setsVariable && (c.words[0]?.expands || (c.words.some(w => w.expands) && c.words.some(takesCode))));
  const runners = commands.filter(c => runsInput(c) || startsWritten(c) || runsVariable(c));
  const searchRunners = runners.filter(c => startsWritten(c) || runsVariable(c) || ['source', '.'].includes(programOf(c)) || c.words.some(w => takesCode(w) || programName(w) === 'xargs'));
  const loopSends = commands.some(c => ['done', 'fi', 'esac'].includes(programOf(c)) && (c.pipes || c.writes.length));
  const once = find => { let found; return () => (found === undefined ? (found = find() ?? null) : found); };
  // What can reach a variable: assignments, the words of `for`, and text that is piped into `read` or `xargs`.
  const reaches = c => (onlyTakesText(c) ? c.pipes && (runners.length > 0 || setsVariable) : !c.words.some(isCli));
  const reaching = c => [...(reaches(c) ? [...c.words.map(w => w.text), ...c.docs] : []), ...c.values.map(w => w.text)];
  const fed = once(() => commands.flatMap(reaching).map(t => HUMAN_ONLY.exec(t)?.[1]).find(Boolean));
  const named = once(() => (HUMAN_ONLY.exec(text) ?? HUMAN_ONLY.exec(unquoted(text)))?.[1]);
  return {
    startsWritten,
    // A commit's text goes nowhere even where its output does, unless that is piped on.
    stays: c => !c.pipes && (Object.hasOwn(TEXT_SUBCOMMANDS, programOf(c))
      || !(c.nested || c.writes.length || loopSends || WRITERS.has(programOf(c)) || c.words[1]?.text === '-v')),
    starts: files => commands.some(c => startsWritten(c, files)) || (outer?.starts(files) ?? false),
    runsText: (except, isSearch) => (isSearch ? searchRunners : runners).some(c => c !== except)
      || (outer !== null && (outer.runsText(null, isSearch) || (written.size > 0 && outer.starts(written)))),
    feeds: () => fed() ?? outer?.feeds() ?? null,
    anywhere: () => named() ?? outer?.anywhere() ?? null,
  };
}
/** What a line runs: `human`, a human-only command or null, and its `commands`, null when it cannot be read. */
export function readLine(line, dialect, depth = 0, outer = null) {
  // The text for a shell is always read: a variable of the outer line may stand for the CLI there.
  if (!outer && !/spec\.mjs/i.test(unquoted(line))) return { human: null, commands: [] };
  try {
    const commands = readShell(line, dialect, depth), facts = lineFacts(line, commands, outer);
    for (const c of commands) {
      const human = humanCommandOf(c, facts, depth);
      if (human) return { human, commands };
    }
    return { human: null, commands };
  } catch {
    return { human: outer ? outer.anywhere() : namedCommand(line), commands: null };
  }
}
/** The ids that a readable line switches to autopilot with a plain command of its own. */
export function autopilotIds(commands) {
  return (commands ?? []).filter(c => c.top).flatMap(cmd => {
    const at = cmd.words.findIndex(isCli);
    if (at < 0 || !isScript(cmd, at) || (at > 0 && programOf(cmd) !== 'node')) return [];
    const [name, id, on] = cmd.words.slice(at + 1);
    return name?.text === 'autopilot' && on?.text === 'on' && ![name, id, on].some(w => w.expands) ? [id.text] : [];
  });
}

// --- hooks: ticking and advancing in one line (SPEC-0177) ------------------------------------------
// The requester follows the boxes of tasks.md live. Ticked in the line that runs `advance`, they are news of the past.
// This knows the plain ways to tick a box, and no more: it guards a habit, so what it does not recognise is allowed.

const TICKED = /\[x\\?\]/i;   // also as a `sed` expression writes it: `\[x\]`
/** The commands of a line with those in the text for a shell (`bash -c "…"`). Throws when such a text cannot be read. */
function withShellTexts(commands, depth = 1) {
  return commands.flatMap(cmd => {
    const shell = onlyTakesText(cmd) ? -1 : cmd.words.findIndex(w => SHELLS.has(programName(w)));
    const run = shell >= 0 && shellText({ words: cmd.words.slice(shell), docs: cmd.docs });
    return run ? [cmd, ...withShellTexts(readShell(run.text, run.dialect, depth), depth + 1)] : [cmd];
  });
}
/** Does the command run `advance` of the CLI, or of a variable or a function of the line that may stand for it? */
function runsAdvance(cmd, line) {
  const { words } = cmd, k = words.findIndex(w => w.text === 'advance'), before = words[k - 1];
  if (k < 1 || onlyTakesText(cmd) || !isScript(cmd, k - 1)) return false;
  return isCli(before) || before.expands || (k === 1 && /^[\w-]+$/.test(before.text) && new RegExp(`function\\s+${before.text}(?![\\w-])|(?<![\\w-])${before.text}\\s*\\(\\s*\\)`).test(line));
}
/** Does a path, or a substitution such as `$(ls …/tasks.md | head -1)`, end in the tasks.md of a ticket? One in another absolute folder is a copy. */
function isTasksPath(text) {
  const path = /^["']?(\$\(|`)/.test(text) ? text.replace(/\s*(\||\d?>).*$/s, '') : /\s\S/.test(text) ? '' : text;
  return /(?<![\w-])tasks\.md["'`)\s]*$/i.test(path) && (!/^["']?(\/|~|[a-z]:)/i.test(path) || /specs[\\/]/i.test(path));
}
/** Is the word a tasks.md, or a variable set to one: last by a command in `before`, else anywhere (`$t = …`)? */
function isTasksFile(word, line, before) {
  const name = /^\$\{?(\w+)\}?$/.exec(word.text)?.[1];
  if (!name) return isTasksPath(word.text);
  const set = before.flatMap(({ values, words }) => {
    if (words[0]?.text === 'for' && words[1]?.text === name) return [words.slice(3).map(w => w.text)];
    return values.filter(v => v.text.startsWith(`${name}=`)).map(v => [v.text.slice(name.length + 1)]);
  }).at(-1);
  if (set) return set.some(isTasksPath);
  // The last word of the value, as in `$f = Join-Path $d 'tasks.md'` or `$f = (Get-Item …/tasks.md).FullName`.
  return [...line.matchAll(new RegExp(`\\$${name}\\s*(?:=|in\\s)\\s*([^;\\n&]*)`, 'g'))].some(m => isTasksPath(m[1].trim().replace(/\)\.\w+$/, '').split(/\s+/).at(-1)));
}
/** Does a `sed` or `perl` expression replace something by a ticked box that was none? */
const replacesByTick = text => [/(?<![a-z])s([^\w\s\\'"])((?:\\.|(?!\1)[^\\\n])*)\1((?:\\.|(?!\1)[^\\\n])*)\1/gi, /(?<![a-z])s(\{)((?:\\.|[^\\{}\n])*)\}\s*\{((?:\\.|[^\\{}\n])*)\}/gi]
  .some(form => [...text.matchAll(form)].some(m => TICKED.test(m[3]) && !TICKED.test(m[2])));
/** Does an open box stand before a ticked one, as in `replace('[ ]', '[x]')`? The other way round it is unticking. */
const turnsToTick = text => TICKED.test(text.slice(text.search(/\[ \\?\]|$/)));
/** Does a Python or Node script write a ticked box? One that it only asks about, prints or mentions in a comment does not count. */
function scriptTicks(script) {
  const asks = /\b(count|split|index|find|findall|finditer|search|match|test|includes|startswith|compile)\(\s*[rfbu]*(['"/])(?:\\.|(?!\2)[^\\\n])*\2|[=!]=\s*[rfbu]*(['"])[^'"\n]{0,200}\3|(['"])[^'"\n]{0,200}\4\s+(not\s+)?in\b|\b(print|console\.log)\([^\n;]*|(?<=^|\s)(#|\/\/)\s[^\n]*/gim;
  const rest = script.replace(asks, m => (TICKED.test(m) ? ' ' : m)).replace(/\bstd(out|err)\.write/g, ' ');
  const text = /write\w*\(([^\n'"`]{0,200},|['"][^\n'"]{0,200}['"],)?\s*[rfbu]*['"`]/i.exec(rest);
  return /write/i.test(rest) && (turnsToTick(rest) || (text !== null && /[-*] \[x\] \*\*T-/i.test(rest.slice(text.index))));
}
/** Does the command at `at` of a line write a ticked box to a tasks.md? */
function ticksBox(commands, at, line) {
  const cmd = commands[at], program = programOf(cmd), args = cmd.words.slice(1), texts = args.map(w => w.text);
  const isTasks = w => w !== undefined && isTasksFile(w, line, commands.slice(0, at)), isEditor = c => /^(sed|perl)$/.test(programOf(c));
  if (isEditor(cmd) && texts.some(t => /^(-[\dEalnprswz]*i|--in-place)/.test(t)) && texts.some(replacesByTick) && args.some(isTasks)) return true;
  if (/^(python[\d.]*|node)$/.test(program)) {
    const script = [...texts, ...cmd.docs].join('\n');
    const names = () => [...new Set(script.match(/\$\{?\w+\}?/g))].map(text => ({ text }));
    return scriptTicks(script) && (/tasks\.md/i.test(script) || [...args, ...names()].some(isTasks));
  }
  const named = args.findIndex(w => /^-(path|filepath|literalpath)$/i.test(w.text)) + 1;
  const path = named ? args[named] : args.find((w, k) => !w.text.startsWith('-') && !/^-(encoding|value|inputobject|width)$/i.test(texts[k - 1]));
  const isCmdlet = /^(set|add)-content$|^out-file$/.test(program);
  if (![...cmd.writes, ...(program === 'tee' ? args : isCmdlet ? [path] : [])].some(isTasks)) return false;
  // PowerShell's `-replace` and `.Replace(…)` may stand in the pipe, in an argument or in a variable set before.
  if (isCmdlet && /replace/i.test(line) && turnsToTick(line)) return true;
  // Else the text that the command writes itself, or the one before it in the pipe.
  return [cmd, ...(cmd.piped && commands[at - 1]?.pipes ? [commands[at - 1]] : [])].some(c => {
    const words = c.words.map(literal);
    if (words.some(t => /^-c?replace$/i.test(t))) return false;
    return isEditor(c) ? words.some(replacesByTick) : [...words, ...c.docs].some(t => /^\s*[-*] \[x\]/im.test(t.replaceAll('\\n', '\n')));
  });
}
/** Does a line tick a box and advance a ticket? One whose `commands` cannot be read (null) counts as harmless. */
export function ticksAndAdvances(line, commands) {
  if (!commands || !TICKED.test(line) || !/tasks\.md/i.test(line)) return false;
  try {
    const all = withShellTexts(commands);
    return all.some(c => runsAdvance(c, line)) && all.some((_, k) => ticksBox(all, k, line));
  } catch (e) {
    if (!/^unreadable/.test(e.message)) throw e;
    return false;
  }
}

/** The rules that protect the workflow's own files in every repository. */
function applyProcessRules(rel, autopilot) {
  if (/^specs\/(changes|archive)\/[^/]+\/ticket\.md$/i.test(rel)) {
    deny(`ticket.md belongs to the requester and the spec CLI. Use \`${CLI} set|note|block|reopen …\` to change ticket state.`);
  }
  if (/^specs\/(changes|archive)\/[^/]+\/evidence\//i.test(rel)) deny('evidence/ is written only by the spec CLI (`spec verify`, and `spec step` for the progress).');
  if (/^specs\/(changes|archive)\/[^/]+\/\.autopilot\.json$/i.test(rel)) {
    deny(`.autopilot.json is the hooks' own state. Use \`${CLI} autopilot <id> on|off\` to change which session a ticket holds.`);
  }
  if (autopilot.length && /^specs\/(policies|tools|templates)\/|^specs\/config\.json$/i.test(rel)) {
    deny(`Policies, templates, tooling and gate config cannot change while ${autopilot[0].id} is on autopilot. If a policy is wrong, block the ticket and explain why.`);
  }
}

async function hookPreTool() {
  const input = await stdinJson();
  const ti = input.tool_input || {};
  const sid = asText(input.session_id);
  const autopilot = activeTickets().filter(t => t.meta.autopilot && !['done', 'blocked'].includes(t.meta.status));

  if (typeof ti.command === 'string') {
    const { human, commands } = readLine(ti.command, input.tool_name === 'PowerShell' ? 'powershell' : 'bash');
    if (human) {
      deny({
        approve: 'Approvals are a human gate. Do not run `spec approve`; ask the requester to review and run it in their own terminal.',
        withdraw: "Withdrawing a ticket is the requester's decision. Do not run `spec withdraw`; block the ticket with the reason and ask the requester.",
        'request-changes': "Requesting changes is the requester's action. Do not run `spec request-changes`; to rework a document that awaits approval, edit it and run `spec advance` again.",
      }[human]);
    }
    if (ticksAndAdvances(ti.command, commands)) {
      deny('This line ticks a box in tasks.md and runs `spec advance`; nothing of it ran. The requester follows the boxes live. '
        + 'Tick each task in a call of its own as soon as its verify check passes, and run `spec advance` in a later call.');
    }
    // `autopilot <id> on` from an agent: note the session, so that the command binds the ticket to
    // it (SPEC-0157). An input without a session id cannot claim, and clears an older claim.
    for (const id of autopilotIds(commands)) {
      const hits = findTickets(id, activeTickets());
      if (hits.length !== 1) continue;
      const state = autopilotState(hits[0]);
      if (sid) state.claim = { session: sid, at: Date.now() }; else delete state.claim;
      if (sid || fs.existsSync(autopilotFile(hits[0]))) fs.writeFileSync(autopilotFile(hits[0]), JSON.stringify(state));
    }
    return;
  }
  const fp = ti.file_path || ti.notebook_path;
  if (!fp) return;
  const full = path.resolve(ROOT, fp);
  const rel = path.relative(ROOT, full).replace(/\\/g, '/');
  const outside = p => p.startsWith('..') || path.isAbsolute(p);
  // The process rules ignore case, as the file systems of Windows and macOS do; there the checkout itself
  // can be spelled another way too (SPEC-0165).
  const own = outside(rel) ? path.relative(ROOT.toLowerCase(), full.toLowerCase()).replace(/\\/g, '/') : rel;
  if (!outside(own)) applyProcessRules(own, autopilot);
  if (outside(rel)) return;

  // `early` rules apply only while an autopilot ticket is before its plan gate, and only inside that
  // ticket's module folders (SPEC-0112), so parallel tickets in other modules are not blocked. A
  // ticket without modules yet still applies them everywhere. They hold the session that drives the
  // ticket, or every session while it has no owner (SPEC-0157).
  const earlyTickets = autopilot.filter(t => ['proposal', 'design', 'plan'].includes(t.meta.status) && holds(t, sid));
  const within = (dir) => dir === '' || rel === dir || rel.startsWith(dir + '/');
  const early = earlyTickets.find(t => t.meta.modules.some(m => moduleFolders(m).some(within)))
    ?? earlyTickets.find(t => !t.meta.modules.length);
  // The repository's own rules (config.json → hooks.deny). Messages may use {path}, {ticket} and
  // {stage}; for `early` rules these name the early ticket that owns the path.
  const projectRules = (CONFIG.hooks?.deny ?? []).map(r => ({ ...r, re: new RegExp(r.pattern), unlessRe: r.unless ? new RegExp(r.unless) : null }));
  const applyRules = (rules) => {
    for (const r of rules) {
      if (r.re.test(rel) && !(r.unlessRe && r.unlessRe.test(rel))) {
        deny(r.message.replaceAll('{path}', rel).replaceAll('{ticket}', early?.id ?? '').replaceAll('{stage}', early?.meta.status ?? ''));
      }
    }
  };
  applyRules(projectRules.filter(r => !r.early));

  if (early) applyRules(projectRules.filter(r => r.early));
}

function progressFingerprint(t) {
  const docs = fs.readdirSync(t.dir).filter(f => f.endsWith('.md')).sort().map(f => fs.readFileSync(path.join(t.dir, f), 'utf8'));
  return sha(...docs, git(['status', '--porcelain'], { allowFail: true }) || '', git(['diff'], { allowFail: true }) || '');
}

async function hookStop() {
  const input = await stdinJson();
  // A session is held by the tickets it drives and by tickets without an owner; the stops of any
  // other session pass and count no strike (SPEC-0157).
  const sid = asText(input.session_id);
  const live = activeTickets().filter(x => x.meta.autopilot && !['done', 'blocked'].includes(x.meta.status) && !x.meta.awaiting && holds(x, sid));
  // The ticket this session drives comes before one without an owner, which holds everybody.
  const t = live.find(x => sid && ownerSession(x) === sid) ?? live[0];
  if (!t) return;
  // The fingerprint runs git and takes a while. The state is read after it, and nothing is written
  // when another session took the ticket over meanwhile, so a stop cannot undo a take-over.
  const fp = progressFingerprint(t);
  if (!holds(t, sid)) return;
  const state = autopilotState(t);
  state.strikes = input.stop_hook_active && state.lastFp === fp ? (state.strikes || 0) + 1 : 0;
  state.lastFp = fp;
  fs.writeFileSync(autopilotFile(t), JSON.stringify(state));
  if (state.strikes >= (CONFIG.autopilot?.maxIdleStops ?? 2)) {
    t.meta.autopilot = false;
    logTo(t, `autopilot switched off: no progress after ${state.strikes} continuation prompts at stage ${t.meta.status}`);
    saveTicket(t);
    return;
  }
  deny(`Autopilot: ${t.id} "${t.meta.title}" is at stage "${t.meta.status}" and not finished. ${nextStep(t)} `
    + 'Keep following the spec-run skill. If you are genuinely stuck (a human decision is needed, a system is unavailable, '
    + `or the same gate keeps failing), run \`${CLI} block ${t.id} "<reason>"\` and then stop.`);
}

// ---------------------------------------------------------------------------------------------

const HELP = `${CONFIG.project ? `${CONFIG.project} ` : ''}spec workflow — ${CLI} <command>

  new "<title>" [--type T] [--goal "..."] [--modules a,b] [--slug s]   create a ticket from the templates
  list [--all] [--json]                list tickets (--all includes the archive)
  status [id] [--json]                 details, current gate result and next step
  stats [id…] [--since YYYY-MM-DD] [--until YYYY-MM-DD] [--tickets] [--json]
                                       process metrics from the ticket logs and evidence (reads only)
  gate [id] [stage] [--json] [--base ref]   run a stage gate without advancing
       [--draft <file>]                gate <file> (e.g. proposal.md) as read from stdin; nothing is written
  advance [id]                         run the current gate; move to the next stage if it passes
  approve [id] [stage] [--by name]     human only: record approval, then advance
  request-changes <id> "<feedback>"    human only: send a stage that awaits approval back with feedback
  reopen <id> <stage> "<reason>"       move back to an earlier stage
  block <id> "<reason>" | unblock <id>
  withdraw <id> "<reason>"             human only: close a ticket that will not be done and archive it
  wait <id> [--interval s]             block until the ticket is no longer awaiting approval or blocked
  autopilot <id> on|off                let the Stop hook keep the agent going until done
  set <id> <${SETTABLE.join('|')}> <value>
  note <id> "<text>"                   append to the ticket log
  check [--all] [--base ref]           policy rules on changes since the base branch (or all files)
  verify [id] [--all] [--no-wait]      policy check + module verify commands → evidence/last-run.json; waits for
                                       a module another run is using (--no-wait: exit 4 instead)
  step <id> <${Object.keys(STEP_LABELS).join('|')}> ["note"]
                                       announce the agent's verify step (shown by status)
  archive [id]                         move a done ticket to specs/archive
  ci [--base ref]                      policy check + re-check passed gates of all tickets
  hook pre-tool|stop                   Claude Code hooks (read JSON on stdin)
  install <repo> [--prefix XX] [--project "Name"]
                                       copy this workflow's engine, templates, skills and hooks into
                                       another git repository, and add its ignore lines to .gitignore;
                                       its own config and policies are kept
  install <repo> --check               exit 1 when the repository's copy of the engine differs or an
                                       ignore line is missing

Free text (a reason, feedback, a note, a set value) is stored as written: a --word in it is text,
except --by <name> of request-changes, which names the requester.

Stages: ${STAGES.join(' → ')}   Exit codes: 0 ok, 1 gate/check failed, 3 awaiting approval, 4 verify not started (--no-wait)`;

async function main() {
  const [cmd, ...rest] = process.argv.slice(2);
  const { args, opts } = parseArgs(rest, TEXT_COMMANDS.get(cmd));
  // These take no value: in `verify --no-wait 3` the 3 is the ticket.
  for (const flag of { verify: ['all', 'no-wait'], stats: ['tickets', 'json'] }[cmd] ?? []) if (typeof opts[flag] === 'string') { args.unshift(opts[flag]); opts[flag] = true; }
  const ticket = (i = 0) => resolveTicket(args[i], { includeArchive: cmd === 'status' });
  switch (cmd) {
    case 'new': return cmdNew(args, opts);
    case 'list': return cmdList(opts);
    case 'status': return cmdStatus(ticket(), opts);
    case 'stats': return cmdStats(args, opts);
    case 'gate': return cmdGate(resolveTicket(STAGES.includes(args[0]) ? undefined : args[0]), STAGES.includes(args[0]) ? args[0] : args[1], opts);
    case 'advance': return cmdAdvance(ticket());
    case 'approve': return cmdApprove(resolveTicket(STAGES.includes(args[0]) ? undefined : args[0]), STAGES.includes(args[0]) ? args[0] : args[1], opts);
    case 'request-changes': return cmdRequestChanges(ticket(), args.slice(1).join(' '), opts);
    case 'reopen': return cmdReopen(ticket(), args[1], args.slice(2).join(' '));
    case 'block': return cmdBlock(ticket(), args.slice(1).join(' '));
    case 'unblock': return cmdUnblock(ticket());
    case 'wait': return cmdWait(ticket(), opts);
    // Resolves archived tickets too, so withdrawing one fails as "already archived", not "no match".
    case 'withdraw': return cmdWithdraw(resolveTicket(args[0], { includeArchive: true }), args.slice(1).join(' '));
    case 'autopilot': return cmdAutopilot(ticket(), args[1]);
    case 'set': return cmdSet(ticket(), args[1], args.slice(2).join(' ') || undefined);
    case 'note': return cmdNote(ticket(), args.slice(1).join(' '));
    case 'check': return cmdCheck(opts);
    case 'verify': return cmdVerify(ticket(), opts);
    case 'step': return cmdStep(ticket(), args[1], args.slice(2).join(' '));
    case 'archive': return cmdArchive(ticket());
    case 'ci': return cmdCi(opts);
    case 'install': return cmdInstall(args, opts);
    case 'hook':
      try {
        if (args[0] === 'pre-tool') await hookPreTool();
        else if (args[0] === 'stop') await hookStop();
      } catch (e) {
        // A broken hook must never wedge the session; report and allow.
        process.stderr.write(`spec hook error (ignored): ${e.message}\n`);
      }
      return;
    case undefined: case 'help': case '--help': case '-h':
      return console.log(HELP);
    default:
      fail(`unknown command "${cmd}"\n\n${HELP}`);
  }
}

// The tests import the functions above without running a command.
if (process.argv[1] && fs.realpathSync.native(process.argv[1]) === fs.realpathSync.native(fileURLToPath(import.meta.url))) await main();
