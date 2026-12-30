// Says whether GitHub's CI passed (SPEC-0187). Needs the GitHub CLI, signed in.
//
//   node tools/ci-status/ci-status.mjs push [<commit>] [--start-limit s] [--time-limit s] [--interval s]
//     waits for the push runs of a commit (default HEAD)
//   node tools/ci-status/ci-status.mjs nightly [--hook]
//     reports the last nightly build; --hook is the SessionStart hook: silent on success, exit code 0
//
// Exit codes: 0 passed, 1 failed, 2 unknown (no answer, no run, not finished, cancelled).
import { spawnSync } from 'node:child_process';
import { realpathSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..', '..');
const USAGE = `Usage: node tools/ci-status/ci-status.mjs push [<commit>] [--start-limit s] [--time-limit s] [--interval s]
       node tools/ci-status/ci-status.mjs nightly [--hook]`;
const PASSED = 0, FAILED = 1, UNKNOWN = 2;
const FAILURES = ['failure', 'timed_out', 'startup_failure'];
const MAX_ERRORS = 3;
const HOOK_TIMEOUT = 4000; // ms per call; two calls fit in the hook's 10 s

/** Text from GitHub on one line, without control characters. */
const plain = (text) => String(text ?? '').replace(/[\u0000-\u001f\u007f-\u009f]+/g, ' ').trim();

const runGh = (timeout) => (args) => spawnSync('gh', args, { cwd: ROOT, encoding: 'utf8', timeout, killSignal: 'SIGKILL' });

/** The JSON that a `gh` call answers, or `{ error, final }`; a final error does not go away by asking again. */
function ask(gh, args) {
  const r = gh(args);
  if (r.error?.code === 'ENOENT') return { error: 'gh is not installed', final: true };
  if (r.error?.code === 'ETIMEDOUT') return { error: 'gh did not answer in time' };
  if (r.error) return { error: plain(r.error.message) };
  if (r.status === 4) return { error: 'gh is not signed in (gh auth login)', final: true };
  if (r.status !== 0) return { error: plain(r.stderr) || `gh ended with exit code ${r.status}` };
  try {
    return { value: JSON.parse(r.stdout) };
  } catch {
    return { error: 'unreadable answer from gh' };
  }
}

/** The failed jobs of a run, each with the names of its failed steps. */
function failedJobs(gh, id) {
  const { value, error } = ask(gh, ['run', 'view', String(id), '--json', 'jobs']);
  if (error) return { error };
  const failedOf = (list) => (list ?? []).filter((x) => FAILURES.includes(x.conclusion));
  return { jobs: failedOf(value.jobs).map((j) => ({ name: plain(j.name), steps: failedOf(j.steps).map((s) => plain(s.name)) })) };
}
/** A failed job as text: `docs: Check`. */
const describe = ({ name, steps }) => name + (steps.length ? `: ${steps.join(', ')}` : '');

/** Waits for the push runs of a commit, prints one line per run and returns the exit code. */
export async function push(sha, { startLimit, timeLimit, interval, gh, now, sleep, print }) {
  const short = sha.slice(0, 8), started = now();
  const args = ['run', 'list', '--commit', sha, '--event', 'push', '--limit', '50', '--json', 'databaseId,workflowName,status,conclusion,url'];
  const noRun = Math.min(startLimit, timeLimit);
  const unknown = (reason) => {
    print(`CI result unknown for ${short}: ${reason}.`);
    return UNKNOWN;
  };
  let runs = [], errors = 0;
  for (;;) {
    const { value, error, final } = ask(gh, args);
    if (error) {
      if (final || ++errors >= MAX_ERRORS) return unknown(error);
    } else {
      errors = 0;
      runs = value;
      if (runs.length && runs.every((r) => r.status === 'completed')) break;
    }
    const seconds = (now() - started) / 1000;
    if (!runs.length && seconds >= noRun) return unknown(error ?? `no run started within ${noRun} s`);
    if (seconds >= timeLimit) break;
    await sleep(interval * 1000);
  }

  const unclear = [];
  let failed = false;
  for (const r of runs) {
    const name = plain(r.workflowName), where = `${name}  ${plain(r.url)}`;
    if (r.status !== 'completed') {
      print(`RUNNING  ${where}`);
      unclear.push(`${name} is not finished after ${timeLimit} s`);
    } else if (r.conclusion === 'success') {
      print(`passed   ${where}`);
    } else if (FAILURES.includes(r.conclusion)) {
      failed = true;
      print(`FAILED   ${where}`);
      const { jobs, error } = failedJobs(gh, r.databaseId);
      for (const line of error ? [`jobs could not be read: ${error}`] : jobs.map(describe)) print(`  ${line}`);
      print(`  log: gh run view ${r.databaseId} --log-failed`);
    } else {
      print(`UNCLEAR  ${where}`);
      unclear.push(`${name} ended as ${plain(r.conclusion)}`);
    }
  }
  if (failed) {
    print(`CI failed for ${short}.`);
    return FAILED;
  }
  if (unclear.length) return unknown(unclear.join('; '));
  print(`CI passed for ${short}.`);
  return PASSED;
}

/** Reports the newest completed nightly build. As a hook it is silent on success and always returns 0. */
export function nightly({ hook, gh, print }) {
  const args = ['run', 'list', '--workflow', 'build.yml', '--event', 'schedule', '--branch', 'main', '--status', 'completed', '--limit', '1',
    '--json', 'databaseId,conclusion,createdAt,headSha,url'];
  const unknown = (reason) => {
    print(`The last nightly build could not be read: ${reason}.`);
    return hook ? PASSED : UNKNOWN;
  };
  const { value, error } = ask(gh, args);
  if (error) return unknown(error);
  const [last] = value;
  if (!last) return unknown('there is no completed nightly');
  const when = `(${plain(last.createdAt).slice(0, 10)}, commit ${plain(last.headSha).slice(0, 8)})`;
  if (last.conclusion === 'success') {
    if (!hook) print(`The last nightly build of main passed ${when}.`);
    return PASSED;
  }
  if (!FAILURES.includes(last.conclusion)) return unknown(`it ended as ${plain(last.conclusion)} ${when}`);
  const { jobs, error: unread } = failedJobs(gh, last.databaseId);
  // The hook's text is for the session's context, so it names the jobs only.
  const names = unread ? `jobs could not be read: ${unread}` : jobs.map((j) => (hook ? j.name : describe(j))).join(', ');
  print(`The last nightly build of main FAILED ${when}: ${names}.`);
  print(plain(last.url));
  if (!hook) return FAILED;
  print('Tell the maintainer. Check first whether a later commit already fixed it.');
  return PASSED;
}

/** The options of `push`, or null when the arguments are wrong. */
function pushOptions(args) {
  const options = { startLimit: 120, timeLimit: 1800, interval: 15 };
  const names = { '--start-limit': 'startLimit', '--time-limit': 'timeLimit', '--interval': 'interval' };
  let commit;
  for (let k = 0; k < args.length; k++) {
    if (Object.hasOwn(names, args[k])) {
      const seconds = Number(args[++k]);
      if (!(seconds > 0)) return null;
      options[names[args[k - 1]]] = seconds;
    } else if (args[k].startsWith('-') || commit) {
      return null;
    } else {
      commit = args[k];
    }
  }
  return { commit: commit ?? 'HEAD', options };
}

async function main([command, ...args]) {
  const print = (line) => console.log(line);
  const parsed = command === 'push' ? pushOptions(args) : null;
  if (parsed) {
    const git = spawnSync('git', ['rev-parse', '--verify', '--quiet', `${parsed.commit}^{commit}`], { cwd: ROOT, encoding: 'utf8' });
    if (git.status !== 0) {
      print(`CI result unknown: ${plain(parsed.commit)} is not a commit of this repository.`);
      return UNKNOWN;
    }
    const sleep = (ms) => new Promise((resolve) => { setTimeout(resolve, ms); });
    return push(git.stdout.trim(), { ...parsed.options, gh: runGh(60_000), now: Date.now, sleep, print });
  }
  if (command === 'nightly' && (!args.length || (args.length === 1 && args[0] === '--hook'))) {
    const hook = args.length > 0;
    return nightly({ hook, gh: runGh(hook ? HOOK_TIMEOUT : 60_000), print });
  }
  console.error(USAGE);
  return UNKNOWN;
}

// Node resolves links in import.meta.url but not in argv.
if (process.argv[1] && import.meta.url === pathToFileURL(realpathSync(process.argv[1])).href) process.exitCode = await main(process.argv.slice(2));
