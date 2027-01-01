import { spawn, spawnSync } from 'node:child_process';
import { readdir, rm } from 'node:fs/promises';
import { createServer } from 'node:net';
import { basename, dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { setTimeout as sleep } from 'node:timers/promises';
import { checkKafka } from '../../../src/server/kafka/EventConsumer';
import { roleTokens } from '../../../src/server/oms/ClientCredentialsTokens';
import { checkNoActiveRun, checkStack } from './preflight';
import { loadStackConfig } from './stackConfig';
import { verifyStack, type Result, type Tools } from './StackVerification';

// `npm run verify:stack`, the verify command of the module `stack` in specs/config.json (SPEC-0198).
// An argument names another repository root; only the tests give one.
const root = process.argv[2] ?? resolve(dirname(fileURLToPath(import.meta.url)), '../../../..');
const windows = process.platform === 'win32';

const interruption = new AbortController();
for (const signal of ['SIGINT', 'SIGTERM', 'SIGHUP'] as const) process.on(signal, () => interruption.abort(signal));
// A closed terminal must not end the restore with a write error.
for (const stream of [process.stdout, process.stderr]) stream.on('error', () => {});

const git = spawnSync('git', ['rev-parse', '--path-format=absolute', '--git-common-dir', '--git-dir'], { cwd: root, encoding: 'utf8' });
/** The git directory of the main checkout, and of this one. */
const [common, own] = git.status === 0 ? git.stdout.trim().split(/\r?\n/) : [];
const checkout = common ? dirname(common) : root;

// The scenarios must meet the containers started here with their normal settings, whatever this shell was used for before.
const FOREIGN = /^(MC_(?!PORT$)|SIMULATOR_|OMS_TOKEN_URI$|OMS_CORE_JAVA_TOOL_OPTIONS$)/;
for (const name of Object.keys(process.env).filter((n) => FOREIGN.test(n))) delete process.env[name];

/**
 * There is one set of containers, and Compose names their project after the folder of the main checkout. A worktree
 * also takes the .env files and mounted folders from there: with its own, Compose would recreate containers
 * that run, and leave them bound to a folder that goes away.
 */
function composeOptions(): Tools['compose'] {
  const project = ['-p', basename(checkout).toLowerCase().replace(/[^a-z0-9_-]/g, '').replace(/^[_-]+/, '')];
  return { build: project, run: common === own ? project : [...project, '--project-directory', checkout, '-f', join(root, 'docker-compose.yml')] };
}

/**
 * Whoever uses the stack listens on a local port. The system gives it to one process, and takes it back however that
 * process ends. The containers exist once per machine, and so does the port.
 */
async function waitForTurn(): Promise<void> {
  const port = Number(process.env.VERIFY_STACK_LOCK_PORT ?? 28198); // only the tests set it
  for (let told = false; !(await listen(port)); told = true) {
    if (!told) console.log(`The stack is in use: waiting until another verification frees port ${port}`);
    await sleep(1_000, undefined, { signal: interruption.signal });
  }
}

/** False when another process listens there. */
function listen(port: number): Promise<boolean> {
  return new Promise((done, failed) => {
    const server = createServer();
    server.once('error', (e: NodeJS.ErrnoException) => (e.code === 'EADDRINUSE' ? done(false) : failed(e)));
    server.listen(port, '127.0.0.1', () => done(true));
  });
}

async function deleteJars(): Promise<void> {
  for (const service of ['oms-core', 'oms-exchange-simulator', 'oms-price-service']) {
    const libs = join(root, service, 'build/libs');
    const files = await readdir(libs).catch(() => []); // no build yet
    for (const file of files.filter((f) => f.endsWith('.jar'))) await rm(join(libs, file));
  }
}

function run(program: string, args: string[], { show = false, finish = false, env = {} }: { show?: boolean; finish?: boolean; env?: Record<string, string> } = {}): Promise<Result> {
  return new Promise((done) => {
    const child = spawn(windows ? program.replace('./gradlew', '.\\gradlew.bat') : program, args, {
      env: { ...process.env, ...env },
      cwd: program === 'npm' ? join(root, 'mission-control') : root,
      // npm and gradlew are batch files on Windows. Their arguments are constants; those of docker can be paths with spaces.
      shell: windows && program !== 'docker',
      // Ctrl-C in a terminal reaches the whole process group, and restoring has to finish.
      detached: finish && !windows,
      stdio: ['ignore', show ? 'inherit' : 'pipe', show ? 'inherit' : 'pipe'],
    });
    let output = '';
    child.stdout?.on('data', (d) => (output += d));
    child.stderr?.on('data', (d) => (output += d));
    const end = () => child.kill('SIGTERM');
    if (!finish) interruption.signal.addEventListener('abort', end, { once: true });
    const ended = (result: Result) => {
      interruption.signal.removeEventListener('abort', end);
      done(result);
    };
    child.on('error', (e) => {
      console.log(e.message);
      ended({ code: 127, output: e.message });
    });
    child.on('close', (code) => ended({ code: code ?? 1, output }));
  });
}

const tools: Tools = {
  compose: composeOptions(),
  signal: interruption.signal,
  run,
  waitForTurn,
  deleteJars,
  activeRun: () => checkNoActiveRun(loadStackConfig().missionControlUrl, 10_000),
  brokerProblem: () => checkKafka(loadStackConfig().kafkaBrokers, 5_000).catch((e: Error) => e.message),
  notReady: (secrets) => checkStack(loadStackConfig(), roleTokens({ ...process.env, ...secrets })),
  now: () => Date.now(),
  sleep: (ms) => sleep(ms, undefined, { signal: interruption.signal }),
  print: (text) => console.log(text),
};
process.exitCode = await verifyStack(tools);
// An unanswered connection of a check can keep the process alive.
process.exit();
