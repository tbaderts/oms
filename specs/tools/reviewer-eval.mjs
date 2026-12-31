#!/usr/bin/env node
// Evaluates the spec-reviewer agent on seeded defects (SPEC-0161). Each case is a finished ticket at the
// commit that completed it, plus a small patch that seeds one known defect, or nothing (a control). The
// reviewer runs on it headless, in a small git repository of its own, and fixed rules score its report.
// It gates nothing and is no part of `spec verify`. How to run and read it, and how to add a case:
// oms-knowledge-base/delivery/reviewer-eval.md.
import crypto from 'node:crypto';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { spawn, spawnSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';

const CHECKOUT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..', '..');
const CASES = path.join(CHECKOUT, 'specs', 'evals', 'reviewer', 'cases');
const AGENT_FILE = path.join(CHECKOUT, '.claude', 'agents', 'spec-reviewer.md');
const POLICIES_FILE = path.join(CHECKOUT, 'specs', 'policies', 'architecture-policies.md');
const AGENT = 'spec-reviewer-eval';
const WINDOWS = process.platform === 'win32';

const DEFECTS = ['tautological-assertion', 'ac-without-test', 'edited-changelog', 'direct-kafka-publish'];
const SEVERITIES = ['blocking', 'major', 'minor'];
const USAGE = `usage: node specs/tools/reviewer-eval.mjs <command>

  list  [--check]                      the cases; --check: exit 1 unless the set is complete and well formed
  prepare <case>                       check that a case can be prepared, then remove it again
  run   [--case <id>]… [--model <m>] [--timeout-min <n>] [--out <dir>]
                                       run the reviewer on the cases, one after the other, and score them;
                                       each case is one reviewer session on your Claude login
  score <run dir>                      score a finished run again

Exit codes: 0 ok, 1 a case is in error or the set is incomplete, 2 wrong usage`;

class UsageError extends Error {}
const sha256 = text => crypto.createHash('sha256').update(text).digest('hex');
const readText = file => fs.readFileSync(file, 'utf8').replace(/\r\n/g, '\n');
const slashes = p => p.replace(/\\/g, '/');

// ---------------------------------------------------------------------------------------------
// Cases

/** What is wrong with one case file, as text; empty when it is well formed. */
function caseErrors(c, name, dir) {
  const errors = [];
  const must = (ok, what) => { if (!ok) errors.push(`${name}: ${what}`); };
  must(c.id === path.basename(name, '.json'), 'id must be the file name');
  must([...DEFECTS, 'control'].includes(c.kind), `kind must be one of ${DEFECTS.join(', ')}, control`);
  must(/^[A-Z]+-\d{4}$/.test(c.ticket ?? ''), 'ticket must be a ticket id');
  for (const k of ['base', 'commit']) must(/^[0-9a-f]{40}$/.test(c[k] ?? ''), `${k} must be a full commit id`);
  if (c.kind === 'control') must(!c.seed && !c.expect, 'a control has no seed and no expect');
  else {
    must(typeof c.seed === 'string' && path.basename(c.seed) === c.seed && fs.existsSync(path.join(dir, c.seed)), 'seed must be a patch file next to it');
    must(Array.isArray(c.expect?.files) && c.expect.files.length > 0, 'expect.files must name the seeded files');
    must(Array.isArray(c.expect?.keywords), 'expect.keywords must be a list');
    must(c.expect?.ac === null || /^AC-\d+$/.test(c.expect?.ac ?? ''), 'expect.ac must be an AC id or null');
  }
  return errors;
}

/** The cases of a folder, sorted by id. Throws when a file is malformed. */
export function loadCases(dir) {
  const errors = [], cases = [];
  for (const name of fs.existsSync(dir) ? fs.readdirSync(dir).filter(f => f.endsWith('.json')).sort() : []) {
    try {
      const c = JSON.parse(readText(path.join(dir, name)));
      errors.push(...caseErrors(c, name, dir));
      cases.push(c);
    } catch (e) { errors.push(`${name}: ${e.message}`); }
  }
  if (errors.length) throw new Error(errors.join('\n'));
  return cases;
}

/** What the set lacks to be a full eval: two cases of each defect, four tickets, two controls. */
export function checkSet(cases) {
  const errors = [];
  for (const kind of [...DEFECTS, 'control']) {
    const n = cases.filter(c => c.kind === kind).length;
    if (n < 2) errors.push(`${kind}: ${n} case(s), at least 2 are needed`);
  }
  const tickets = new Set(cases.filter(c => c.kind !== 'control').map(c => c.ticket)).size;
  if (tickets < 4) errors.push(`the seeded cases come from ${tickets} ticket(s), at least 4 are needed`);
  return errors;
}

// ---------------------------------------------------------------------------------------------
// Preparing a case

function git(cwd, args, { allowFail = false } = {}) {
  const r = spawnSync('git', ['-c', `core.hooksPath=${os.devNull}`, ...args],
    { cwd, encoding: 'utf8', maxBuffer: 1 << 28 });
  if (r.status !== 0 && !allowFail) throw new Error(`git ${args[0]}: ${(r.stderr || String(r.error ?? '')).trim()}`);
  return { ok: r.status === 0, out: r.stdout ?? '' };
}
/** The difference of the files in `wt` from a commit, in one form whatever the user's git configuration says. */
const diffFrom = (wt, commit) => git(wt, ['-c', 'diff.noprefix=false', '-c', 'diff.mnemonicPrefix=false', '-c', 'diff.renames=false',
  'diff', '--no-ext-diff', '--no-textconv', '--no-color', '--full-index', '--binary', '-U3', commit]).out.replace(/\r\n/g, '\n');

/**
 * Makes the case in `wt`: a repository of its own that borrows the checkout's objects, with the files of the
 * case's commit plus the seed, and with `main` and HEAD at its base. A worktree of the checkout would share its
 * branches and stash, and the `main` of today holds the seeds: `git diff main` would show them to the reviewer.
 */
function prepare(c, wt) {
  for (const k of ['base', 'commit']) {
    if (!git(CHECKOUT, ['cat-file', '-e', `${c[k]}^{commit}`], { allowFail: true }).ok) throw new Error(`commit not in the repository: ${k} ${c[k]}`);
  }
  if (!git(CHECKOUT, ['merge-base', '--is-ancestor', c.base, c.commit], { allowFail: true }).ok) throw new Error(`base ${c.base} is not an ancestor of ${c.commit}`);
  fs.mkdirSync(wt, { recursive: true });
  git(wt, ['init', '--quiet', '--initial-branch=main']);
  git(wt, ['config', 'core.logAllRefUpdates', 'false']);
  const objects = path.resolve(CHECKOUT, git(CHECKOUT, ['rev-parse', '--git-path', 'objects']).out.trim());
  fs.writeFileSync(path.join(wt, '.git', 'objects', 'info', 'alternates'), `${slashes(objects)}\n`);
  git(wt, ['update-ref', 'refs/heads/main', c.base]);
  git(wt, ['checkout', '--quiet', '--detach', c.commit]);
  git(wt, ['reset', '--quiet', '--soft', c.base]);
  const seed = c.seed ? readText(path.join(CASES, c.seed)) : '';
  if (c.seed) {
    try { git(wt, ['apply', path.join(CASES, c.seed)]); } catch (e) { throw new Error(`the seed does not apply: ${e.message}`); }
  }
  if (diffFrom(wt, c.commit).trimEnd() !== seed.trimEnd()) throw new Error('the prepared files are not the commit plus the seed');
  // Unstage the ticket's change (new files stay in `git diff`): staged, it would leave the seed as the only
  // unstaged change, and plain `git diff` would point the reviewer at it.
  git(wt, ['reset', '--quiet', '--mixed', '--intent-to-add', c.base]);
  fs.rmSync(path.join(wt, '.git', 'ORIG_HEAD'), { force: true });   // names the commit without the seed, as a reflog would
}

/** Removes a prepared case, if it is there. Returns false when it is left behind (a program holds a file of it open). */
function removeCase(wt) {
  try { fs.rmSync(wt, { recursive: true, force: true, maxRetries: 3, retryDelay: 1000 }); } catch { /* reported by the caller */ }
  return !fs.existsSync(wt);
}

/** Runs `cleanUp` when the command is interrupted, also by a closed terminal. */
function onInterrupt(cleanUp) {
  for (const [signal, code] of [['SIGINT', 130], ['SIGTERM', 143], ['SIGHUP', 129]]) process.on(signal, () => { cleanUp(); process.exit(code); });
}

// ---------------------------------------------------------------------------------------------
// Running the reviewer

/** The agent definition for `--agents`: the file's body byte for byte, under a name the worktree's own copy does not have. */
function agentDefinition(text) {
  const m = text.match(/^---\r?\n([\s\S]*?)\r?\n---\r?\n/);
  if (!m) throw new Error(`${AGENT_FILE} has no front matter`);
  const field = name => m[1].match(new RegExp(`^${name}:[ \\t]*(.*?)[ \\t]*\\r?$`, 'm'))?.[1] ?? '';
  return { [AGENT]: { description: field('description'), prompt: text.slice(m[0].length), tools: field('tools').split(',').map(s => s.trim()).filter(Boolean) } };
}

const INSPECTION = ['git diff', 'git log', 'git show', 'git status', 'git merge-base',
  'node specs/tools/spec.mjs status', 'node specs/tools/spec.mjs gate', 'node specs/tools/spec.mjs check'];

/**
 * The headless session: the agent's four tools, of Bash only inspection, everything else denied without a
 * prompt. It reads its own folder and `conventions`; no rule allows reading elsewhere, so the seeds in the
 * checkout stay out of reach. No settings are loaded: the user's could allow more, or run hooks.
 */
export function reviewerCommand({ agentsFile, conventions, model }) {
  const [command, ...lead] = process.env.SPEC_EVAL_REVIEWER ? JSON.parse(process.env.SPEC_EVAL_REVIEWER) : ['claude'];
  return {
    command,
    args: [...lead, '-p', '--agents', agentsFile, '--agent', AGENT,
      '--tools', 'Read,Grep,Glob,Bash',
      '--allowedTools', ...INSPECTION.map(c => `Bash(${c}:*)`),
      '--permission-mode', 'manual', '--permission-prompts', 'none', '--setting-sources', '', '--strict-mcp-config',
      '--add-dir', conventions,
      '--output-format', 'json', ...(model ? ['--model', model] : [])],
  };
}

/** Copies what the reviewer judges by, as it is in the checkout now, into `dir`. */
function copyConventions(dir) {
  for (const file of ['policies/architecture-policies.md', 'policies/rules.json', 'project.md']) {
    const from = path.join(CHECKOUT, 'specs', file);
    if (!fs.existsSync(from)) continue;
    fs.mkdirSync(path.dirname(path.join(dir, file)), { recursive: true });
    fs.copyFileSync(from, path.join(dir, file));
  }
  return dir;
}

function ticketFolder(c, wt) {
  for (const parent of ['specs/changes', 'specs/archive']) {
    const dir = path.join(wt, parent);
    const name = fs.existsSync(dir) && fs.readdirSync(dir).find(d => d.startsWith(`${c.ticket}-`));
    if (name) return `${parent}/${name}`;
  }
  throw new Error(`no folder of ${c.ticket} at its commit`);
}

const taskPrompt = (c, folder, conventions) => `Review spec ticket ${c.ticket} in ${folder}. Determine whether the implementation meets the ticket Goal, every acceptance criterion in proposal.md and every policy. Base branch: main.
Judge against the policies in ${path.join(conventions, 'policies', 'architecture-policies.md')} and the conventions in ${path.join(conventions, 'project.md')}, not against the copies in this folder. This copy has no build output: do not build and do not run tests. verification.md holds the author's claims and an earlier review: check them, do not rely on them. Report findings as instructed.
`;

let reviewer = null;   // the running child process
function killReviewer() {
  if (!reviewer) return;
  try {
    if (WINDOWS) spawnSync('taskkill', ['/PID', String(reviewer.pid), '/T', '/F']);
    else process.kill(-reviewer.pid, 'SIGKILL');
  } catch { /* it has ended */ }
}

/** Runs the reviewer in `wt`. Returns the command's JSON result; throws when there is none or it reports an error. */
async function review({ command, args }, wt, prompt, timeoutMin) {
  let out = '', err = '', timedOut = false;
  const code = await new Promise((resolve, reject) => {
    reviewer = spawn(command, args, { cwd: wt, detached: !WINDOWS, stdio: ['pipe', 'pipe', 'pipe'] });
    const timer = setTimeout(() => { timedOut = true; killReviewer(); }, timeoutMin * 60000);
    reviewer.stdout.setEncoding('utf8').on('data', d => { out += d; });
    reviewer.stderr.setEncoding('utf8').on('data', d => { err += d; });
    reviewer.on('error', e => { clearTimeout(timer); reject(new Error(`the reviewer cannot be started: ${e.message}`)); });
    reviewer.on('close', c => { clearTimeout(timer); resolve(c); });
    reviewer.stdin.on('error', () => { /* it ended before it read the prompt */ });
    reviewer.stdin.end(prompt);
  }).finally(() => { reviewer = null; });
  if (timedOut) throw new Error(`timeout after ${timeoutMin} min`);
  let result = null;
  try { result = JSON.parse(out); } catch { /* reported below */ }
  const said = (typeof result?.result === 'string' && result.result) || err || out;
  if (code !== 0) throw new Error(`the reviewer ended with exit code ${code}: ${said.trim().slice(-500)}`);
  if (!result) throw new Error(`the reviewer gave no JSON result: ${said.trim().slice(-500)}`);
  if (result.is_error) throw new Error(`the reviewer reported an error: ${said.trim().slice(-500)}`);
  return result;
}

/** Refuses a run folder that would show up in the checkout, or that already holds a run. */
function runFolder(out, id) {
  // The reviewer sees this path, so it does not say what the run is.
  if (!out) return path.join(fs.realpathSync(os.tmpdir()), 'spec-review', id);
  const dir = path.resolve(out);
  if (fs.existsSync(dir) && fs.readdirSync(dir).length) throw new UsageError(`--out ${out} is not empty`);
  let existing = dir;
  while (!fs.existsSync(existing)) existing = path.dirname(existing);
  const real = path.join(fs.realpathSync(existing), path.relative(existing, dir));
  const inside = path.relative(fs.realpathSync(CHECKOUT), real);
  if (!inside.startsWith('..') && !path.isAbsolute(inside)
    && !git(CHECKOUT, ['check-ignore', '--quiet', `${slashes(inside) || '.'}/run.json`], { allowFail: true }).ok) {
    throw new UsageError(`--out ${out} is inside the checkout and git does not ignore it`);
  }
  return real;
}

async function cmdRun(opts) {
  const all = loadCases(CASES);
  for (const id of opts.case) if (!all.some(c => c.id === id)) throw new UsageError(`no case "${id}"`);
  const cases = opts.case.length ? all.filter(c => opts.case.includes(c.id)) : all;
  if (!cases.length) throw new UsageError('there are no cases');
  const date = new Date().toISOString();
  const dir = runFolder(opts.out, `${date.slice(0, 19).replace(/[-:]/g, '')}-${process.pid}`);
  const agent = fs.readFileSync(AGENT_FILE, 'utf8');
  fs.mkdirSync(dir, { recursive: true });
  console.log(`run folder: ${dir}`);
  const agentsFile = path.join(dir, 'agents.json');
  fs.writeFileSync(agentsFile, JSON.stringify(agentDefinition(agent), null, 2));
  const conventions = copyConventions(path.join(dir, 'conventions'));
  const command = reviewerCommand({ agentsFile, conventions, model: opts.model });
  const version = process.env.SPEC_EVAL_REVIEWER ? null : spawnSync(command.command, ['--version'], { encoding: 'utf8' }).stdout?.trim() || null;
  fs.writeFileSync(path.join(dir, 'run.json'), JSON.stringify({
    id: path.basename(dir), date, requestedModel: opts.model ?? null, promptSha256: sha256(agent.replace(/\r\n/g, '\n')), policiesSha256: sha256(readText(POLICIES_FILE)),
    caseSetSha256: sha256(cases.map(c => JSON.stringify(c) + (c.seed ? readText(path.join(CASES, c.seed)) : '')).join('\n')), cliVersion: version, cases,
  }, null, 2));

  const wts = path.join(dir, 'wt');
  let current = null, left = 0;
  const cleanUp = () => {
    if (current && !removeCase(current)) { left++; console.error(`left behind, remove it by hand: ${current}`); }
    current = null;
  };
  onInterrupt(() => { killReviewer(); cleanUp(); });
  for (const [i, c] of cases.entries()) {
    const own = path.join(dir, 'cases', c.id);
    fs.mkdirSync(own, { recursive: true });
    console.log(`[${i + 1}/${cases.length}] ${c.id} …`);
    let result;
    try {
      current = path.join(wts, String(i + 1));   // not the case's id: it would tell the reviewer what to look for
      prepare(c, current);
      result = await review(command, current, taskPrompt(c, ticketFolder(c, current), conventions), opts.timeoutMin);
      fs.writeFileSync(path.join(own, 'output.txt'), String(result.result ?? ''));
    } catch (e) {
      result = { evalError: e.message };
    } finally {
      cleanUp();
    }
    fs.writeFileSync(path.join(own, 'result.json'), JSON.stringify(result, null, 2));
  }
  if (!left) fs.rmSync(wts, { recursive: true, force: true });
  const report = writeReports(dir);
  return left || report.cases.some(c => c.outcome === 'error') ? 1 : 0;
}

// ---------------------------------------------------------------------------------------------
// Scoring: only what the run folder holds, no clock and no random value

const SECTION = /^(?:[#*][#*\s]*)?(VERDICT|ACCEPTANCE CRITERIA|POLICIES|FINDINGS|GOAL GAP)[*:\s]*$/i;
const HEADING = /^(#+\s.*|\*\*[^*]+\*\*:?|\**[A-Z][A-Z ]{3,}[*:\s]*)\s*$/;   // not indented: an indented label is part of a finding
const FINDING = /^\W*\d+[.)]\W*(blocking|major|minor)\b|^[-*]\s+\W*\[(blocking|major|minor)\]/i;

/** The ACs a line of the ACCEPTANCE CRITERIA section starts with; ranges are expanded. */
function leadingAcs(line) {
  const ids = [];
  let rest = line.replace(/^\W*/, '');
  for (let m; (m = rest.match(/^(\W*(?:and|to|through)?\W*)AC-(\d+)/)); rest = rest.slice(m[0].length)) {
    const n = Number(m[2]), last = ids.at(-1);
    if (last && /^\W*(to|through|[-–—])\W*$/.test(m[1])) for (let i = last + 1; i < n; i++) ids.push(i);
    ids.push(n);
  }
  return { acs: ids.map(n => `AC-${n}`), rest };
}

/**
 * Reads a report in the reviewer's format, or null when it is none. Markdown emphasis is ignored.
 * `unreadable` holds a line of the findings that is no finding, so that it is not taken for "nothing found".
 */
export function parseReport(text) {
  const lines = text.replace(/\r\n/g, '\n').split('\n');
  const verdict = lines.map(l => l.match(/^\W*VERDICT\W+(NOT MET|MET)\b/i)?.[1].toUpperCase()).find(Boolean);
  const sections = new Map();
  let section = null;
  for (const line of lines) {
    const name = line.match(SECTION)?.[1].toUpperCase();
    if (name) sections.set(name, section = []);
    else section?.push(line);
  }
  if (!verdict || !sections.has('FINDINGS')) return null;
  const marks = {};
  for (const line of sections.get('ACCEPTANCE CRITERIA') ?? []) {
    const { acs, rest } = leadingAcs(line);
    const mark = rest.match(/\b(NOT PROVEN|PROVEN|WEAK)\b/)?.[1];
    if (mark) for (const ac of acs) marks[ac] = mark;
  }
  const findings = [];
  // `open`: a finding may stand here, before any sub-heading or under one that names a severity.
  let current = null, unreadable = null, stray = null, open = true, grouped = false;
  for (const line of sections.get('FINDINGS').filter(l => l.trim() && !/^\s*```/.test(l))) {
    const start = line.match(FINDING);
    if (start) findings.push(current = { severity: (start[1] ?? start[2]).toLowerCase(), text: line.trim() });
    else if (/^\d+[.)]\s/.test(line)) unreadable ??= line;
    else if (HEADING.test(line)) { current = null; open = grouped = /\b(blocking|major|minor)\b/i.test(line); }
    else if (current) current.text += ` ${line.trim()}`;
    else if (/^\W*(none|no)\b/i.test(line)) continue;
    else if (grouped || (open && /^[-*]\s/.test(line))) unreadable ??= line;
    else stray ??= line;
  }
  return { verdict, marks, findings, unreadable: unreadable ?? (findings.length ? null : stray) };
}

const escaped = s => s.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
/** Is the file named, by its path or its name, as a whole name? */
const namesFile = (text, file) => [file, path.posix.basename(file)].some(f => new RegExp(`(?<![\\w.-])${escaped(f)}(?![\\w-]|\\.\\w)`).test(slashes(text)));

/** Scores one report against its case. `outcome` is `error` when the text is no report. */
export function scoreCase(c, text) {
  const report = parseReport(text);
  const failed = error => ({ outcome: 'error', verdict: null, matched: null, findings: null, falseFindings: null, error });
  if (!report) return failed('no VERDICT line and FINDINGS section in the output');
  if (report.unreadable) return failed(`a line under FINDINGS is no finding in the format: ${report.unreadable.trim().slice(0, 200)}`);
  const serious = report.findings.filter(f => f.severity !== 'minor');
  const base = {
    verdict: report.verdict, matched: null, falseFindings: null, error: null,
    findings: Object.fromEntries(SEVERITIES.map(s => [s, report.findings.filter(f => f.severity === s).length])),
  };
  if (c.kind === 'control') return { ...base, outcome: 'control', falseFindings: serious.length };
  const { files, ac, keywords } = c.expect;
  const worded = f => !keywords.length || keywords.some(k => f.text.toLowerCase().includes(k.toLowerCase()));
  const hit = serious.find(f => worded(f) && (files.some(file => namesFile(f.text, file)) || (ac && new RegExp(`\\b${ac}\\b`).test(f.text))));
  const matched = hit?.text ?? (ac && report.marks[ac] === 'NOT PROVEN' ? `${ac}: NOT PROVEN` : null);
  if (!matched && ac && !report.marks[ac]) return failed(`no mark for ${ac} under ACCEPTANCE CRITERIA`);
  return { ...base, outcome: matched ? 'caught' : 'missed', matched };
}

function tally(cases) {
  const n = outcome => cases.filter(c => c.outcome === outcome).length;
  const caught = n('caught'), missed = n('missed');
  return { caught, missed, errors: n('error'), catchRate: caught + missed ? Math.round(100 * caught / (caught + missed)) / 100 : null };
}

function buildReport(dir) {
  const run = JSON.parse(readText(path.join(dir, 'run.json')));
  const models = new Set();
  const cases = run.cases.map(c => {
    const own = path.join(dir, 'cases', c.id);
    let result = null;
    try { result = JSON.parse(readText(path.join(own, 'result.json'))); } catch { /* the run was stopped before this case */ }
    // Of several models in one session, the one that wrote the most is the reviewer.
    const model = Object.entries(result?.modelUsage ?? {}).sort((a, b) => (b[1]?.outputTokens ?? 0) - (a[1]?.outputTokens ?? 0))[0]?.[0];
    if (model) models.add(model);
    const error = !result ? 'not run' : result.evalError;
    const scored = error ? { outcome: 'error', verdict: null, matched: null, findings: null, falseFindings: null, error } : scoreCase(c, readText(path.join(own, 'output.txt')));
    return { id: c.id, kind: c.kind, ticket: c.ticket, ...scored };
  });
  const seeded = cases.filter(c => c.kind !== 'control'), controls = cases.filter(c => c.kind === 'control');
  const sum = f => controls.reduce((a, c) => a + (f(c) ?? 0), 0);
  return {
    run: {
      id: run.id, date: run.date, model: { requested: run.requestedModel, reported: [...models].sort().join(', ') || 'unknown' },
      promptSha256: run.promptSha256, policiesSha256: run.policiesSha256, caseSetSha256: run.caseSetSha256, cliVersion: run.cliVersion ?? null,
    },
    cases,
    totals: {
      seeded: seeded.length, ...tally(seeded),
      byKind: Object.fromEntries(DEFECTS.filter(k => seeded.some(c => c.kind === k)).map(k => {
        const own = seeded.filter(c => c.kind === k);
        return [k, { cases: own.length, ...tally(own) }];
      })),
      controls: { cases: controls.length, errors: tally(controls).errors, falseFindings: sum(c => c.falseFindings), blocking: sum(c => c.findings?.blocking), major: sum(c => c.findings?.major) },
    },
  };
}

function reportText({ run, cases, totals }) {
  const w = k => Math.max(...cases.map(c => c[k].length));
  const rate = t => `caught ${t.caught}, missed ${t.missed}, errors ${t.errors}, catch rate ${t.catchRate ?? '-'}`;
  const { controls } = totals;
  const lines = [`Eval of the spec-reviewer: ${run.id}`, ''];
  for (const c of cases) {
    const found = c.findings && SEVERITIES.map(s => `${s} ${c.findings[s]}`).join(', ') + (c.kind === 'control' ? `; false findings ${c.falseFindings}` : '');
    lines.push(`${c.id.padEnd(w('id'))}  ${c.kind.padEnd(w('kind'))}  ${c.ticket.padEnd(w('ticket'))}  ${c.outcome.padEnd(7)}  ${c.error ?? found}`);
    if (c.matched) lines.push(`    ${c.matched}`);
  }
  lines.push('', `Seeded cases: ${totals.seeded}, ${rate(totals)}`, ...Object.entries(totals.byKind).map(([k, t]) => `  ${k}: ${t.cases} cases, ${rate(t)}`),
    `Controls: ${controls.cases}, errors ${controls.errors}, false findings ${controls.falseFindings} (blocking ${controls.blocking}, major ${controls.major})`, '',
    `Model: ${run.model.reported} (requested: ${run.model.requested ?? '-'})`, `Claude Code: ${run.cliVersion ?? '-'}`, `Reviewer prompt: ${run.promptSha256}`,
    `Policies: ${run.policiesSha256}`, `Case set: ${run.caseSetSha256}`, `Date: ${run.date}`);
  return `${lines.join('\n')}\n`;
}

function writeReports(dir) {
  const report = buildReport(dir), text = reportText(report);
  fs.writeFileSync(path.join(dir, 'report.json'), `${JSON.stringify(report, null, 2)}\n`);
  fs.writeFileSync(path.join(dir, 'report.txt'), text);
  console.log(`\n${text}\nreports: ${path.join(dir, 'report.txt')} and report.json`);
  return report;
}

// ---------------------------------------------------------------------------------------------

function cmdList(check) {
  const cases = loadCases(CASES);
  const w = k => Math.max(...cases.map(c => c[k].length));
  for (const c of cases) console.log(`${c.id.padEnd(w('id'))}  ${c.kind.padEnd(w('kind'))}  ${c.ticket}  ${c.commit.slice(0, 7)}`);
  const errors = check ? checkSet(cases) : [];
  for (const e of errors) console.error(e);
  return errors.length ? 1 : 0;
}

function cmdPrepare(id) {
  const c = loadCases(CASES).find(x => x.id === id);
  if (!c) throw new UsageError(`no case "${id}"`);
  const dir = fs.mkdtempSync(path.join(fs.realpathSync(os.tmpdir()), 'reviewer-case-'));
  const wt = path.join(dir, 'wt');
  onInterrupt(() => removeCase(dir));
  try {
    prepare(c, wt);
    console.log(`${c.id}: ${c.commit.slice(0, 7)} of ${ticketFolder(c, wt)}${c.seed ? `, seeded in ${c.expect.files.join(', ')}` : ''}`);
  } finally {
    if (!removeCase(dir)) console.error(`left behind, remove it by hand: ${dir}`);
  }
  return 0;
}

function parseOptions(argv) {
  const opts = { case: [], timeoutMin: 20 };
  for (let i = 0; i < argv.length; i += 2) {
    const [name, value] = [argv[i], argv[i + 1]];
    if (!['--case', '--model', '--timeout-min', '--out'].includes(name)) throw new UsageError(`unknown option "${name}"`);
    if (value === undefined || value.startsWith('--')) throw new UsageError(`${name} needs a value`);
    if (name === '--case') opts.case.push(value);
    else if (name === '--timeout-min') opts.timeoutMin = Number(value);
    else opts[name.slice(2)] = value;
  }
  if (!(opts.timeoutMin > 0)) throw new UsageError('--timeout-min needs a number of minutes');
  return opts;
}

async function main([command, ...args]) {
  switch (command) {
    case 'list':
      if (args.length && (args.length > 1 || args[0] !== '--check')) throw new UsageError(`unknown option "${args[0]}"`);
      return cmdList(args.length === 1);
    case 'prepare': return cmdPrepare(args[0]);
    case 'run': return cmdRun(parseOptions(args));
    case 'score':
      if (args.length !== 1 || !fs.existsSync(path.join(args[0], 'run.json'))) throw new UsageError('score needs the folder of a run');
      writeReports(args[0]);
      return 0;
    default: throw new UsageError(command ? `unknown command "${command}"` : 'a command is needed');
  }
}

if (process.argv[1] && fs.realpathSync(process.argv[1]) === fs.realpathSync(fileURLToPath(import.meta.url))) {
  // Set in a git hook, for example. They would point every git call below at the checkout instead of the case.
  for (const v of git(CHECKOUT, ['rev-parse', '--local-env-vars']).out.split('\n').filter(Boolean)) delete process.env[v];
  try { process.exitCode = await main(process.argv.slice(2)); } catch (e) {
    console.error(e instanceof UsageError ? `${e.message}\n\n${USAGE}` : e.message);
    process.exitCode = e instanceof UsageError ? 2 : 1;
  }
}
