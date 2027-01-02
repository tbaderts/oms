import { execFileSync, spawn, type ChildProcess } from 'node:child_process';
import { chmodSync, existsSync, mkdirSync, mkdtempSync, readdirSync, readFileSync, realpathSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { basename, delimiter, join, resolve } from 'node:path';
import { stubHttp } from '../support/stubHttp';
import { verifyStack, type Result, type Tools } from '../stack/support/StackVerification';

const DATABASES = ['postgres', 'postgres-replica'];
const ALL = [...DATABASES, 'broker', 'schema-registry', 'keycloak', 'price-service', 'exchange-simulator', 'oms-core'];

/** A stack that the test controls: which services run, and how a command ends. Every command is recorded. */
class FakeStack implements Tools {
  readonly compose = { build: ['-p', 'oms'], run: ['-p', 'oms', '--settings-of-the-main-checkout'] };
  readonly calls: string[] = [];
  readonly running: Set<string>;
  /** Running services that were started with other settings than Compose would use now. */
  readonly otherSettings = new Set<string>();
  /** Something that happens while a command with the text runs. */
  readonly meanwhile = new Map<string, () => void>();
  /** Commands that contain the text end like this instead of with 0. */
  readonly outcome = new Map<string, Result>();
  /** Services that end as soon as they are started. */
  readonly ends = new Set<string>();
  /** What the checks find, one entry per look; the last one stays. */
  problems: string[][] = [[]];
  loadRun: string | null = null;
  /** How often the broker gives no answer before it does. */
  brokerSilent = 0;
  printed = '';
  private ms = 0;
  private readonly interruption = new AbortController();
  readonly signal = this.interruption.signal;
  /** Ctrl-C arrives while a command with this text runs. */
  interruptAt = '';
  interruptedBy = 'SIGINT';

  constructor(running: string[] = DATABASES) {
    this.running = new Set(running);
  }

  /** Commands whose output goes to the log. */
  readonly shown: string[] = [];
  /** The client secrets that the checks and the scenarios got. */
  readonly secrets: unknown[] = [];

  async run(program: string, args: string[], { env, show }: { env?: Record<string, string>; show?: boolean } = {}): Promise<Result> {
    if (program === 'npm') this.secrets.push(env);
    if (show) this.shown.push([program, ...args].join(' '));
    const call = [program, ...args].join(' ').replace('docker compose -p oms --settings-of-the-main-checkout --profile two-instances', 'compose');
    this.calls.push(call);
    if (this.interruptAt && call.includes(this.interruptAt)) {
      this.interruptAt = '';
      this.interruption.abort(this.interruptedBy);
    }
    for (const [text, happens] of this.meanwhile) if (call.includes(text)) happens();
    const planned = [...this.outcome].find(([text]) => call.includes(text));
    if (planned) return planned[1];
    if (call.startsWith('compose ps')) return { code: 0, output: [...this.running].map((s) => `${s} ${this.otherSettings.has(s) ? 'old' : 'hash'}-${s}`).join('\n') };
    if (call === 'compose config --environment') return { code: 0, output: 'HOME=/home/x\nOMS_DEV_TOOLS_CLIENT_SECRET=a#b=c\nOMS_OPS_DEV_SECRET=ops\nPOSTGRES_PASSWORD=pw\n' };
    if (call.startsWith('compose config --hash')) return { code: 0, output: args.at(-1)!.split(',').map((s) => `${s} hash-${s}`).join('\n') };
    const services = args.filter((a) => ALL.includes(a));
    if (call.startsWith('compose up')) services.filter((s) => !this.ends.has(s)).forEach((s) => this.running.add(s));
    if (call.startsWith('compose stop')) services.forEach((s) => this.running.delete(s));
    return { code: 0, output: call.startsWith('compose logs') ? 'the last words of the service' : '' };
  }
  outageOver = async () => void this.calls.push('the outage is over');
  deleteJars = async () => void this.calls.push('delete the jars');
  waitForTurn = async () => {};
  brokerProblem = async () => {
    this.calls.push('ask the broker');
    return this.brokerSilent-- > 0 ? 'no broker answered' : null;
  };
  activeRun = async () => this.loadRun;
  notReady = async (secrets: Record<string, string>) => {
    this.secrets.push(secrets);
    return this.look();
  };
  private look = () => (this.problems.length > 1 ? this.problems.shift()! : this.problems[0]);
  now = () => this.ms;
  sleep = async (ms: number) => void (this.ms += ms);
  print = (text: string) => void (this.printed += `${text}\n`);

  at(text: string): number {
    const i = this.calls.findIndex((c) => c.includes(text));
    expect(i, `no call has "${text}":\n${this.calls.join('\n')}`).toBeGreaterThanOrEqual(0);
    return i;
  }
  get suiteRan(): boolean {
    return this.calls.some((c) => c.includes('test:stack'));
  }
  get changedContainers(): string[] {
    return this.calls.filter((c) => /^compose (up|stop)/.test(c));
  }
}

const UP = 'compose up -d --no-deps --no-build ';

describe('The stack in spec verify (SPEC-0198)', () => {
  it('builds jars and images before it starts anything (AC-3)', async () => {
    const stack = new FakeStack();
    expect(await verifyStack(stack)).toBe(0);

    const order = [
      'delete the jars', // a jar of an earlier version would get into the image
      './gradlew :oms-core:bootJar :oms-exchange-simulator:bootJar :oms-price-service:bootJar',
      'docker compose -p oms build oms-core exchange-simulator price-service', // from this checkout
      `${UP}postgres postgres-replica broker keycloak`,
      'pg_isready',
      `${UP}schema-registry price-service exchange-simulator oms-core`,
      'npm run test:stack',
      'compose stop',
    ].map((text) => stack.at(text));
    expect(order).toEqual([...order].sort((a, b) => a - b));
  });

  it('a service that already runs is started again, so that Compose replaces an older image (AC-3)', async () => {
    const stack = new FakeStack(ALL);
    expect(await verifyStack(stack)).toBe(0);
    expect(stack.at('docker compose -p oms build')).toBeLessThan(stack.at(`${UP}schema-registry price-service exchange-simulator oms-core`));
  });

  it('a failing scenario is the exit code (AC-2)', async () => {
    const stack = new FakeStack();
    stack.outcome.set('test:stack', { code: 1, output: '' });
    expect(await verifyStack(stack)).toBe(1);
    expect(stack.shown).toContain('npm run test:stack'); // its output names the scenario
  });

  it('checks and scenarios sign in with the secrets that Compose gives Keycloak', async () => {
    const stack = new FakeStack();
    expect(await verifyStack(stack)).toBe(0);
    const secrets = { OMS_DEV_TOOLS_CLIENT_SECRET: 'a#b=c', OMS_OPS_DEV_SECRET: 'ops' };
    expect(stack.secrets).toEqual([secrets, secrets]);
    expect(stack.printed).not.toContain('a#b=c');
  });

  it('waits until every service is ready', async () => {
    const stack = new FakeStack();
    stack.problems = [['oms-core: unreachable'], ['oms-core: unreachable'], []];
    expect(await verifyStack(stack)).toBe(0);
    expect(stack.suiteRan).toBe(true);
  });

  // The Schema Registry ends when Kafka does not answer within 40 s, which a busy laptop needs (live run of 2027-01-01).
  it('starts the Schema Registry only when the broker answers', async () => {
    const stack = new FakeStack();
    stack.brokerSilent = 20;
    expect(await verifyStack(stack)).toBe(0);
    expect(stack.calls.lastIndexOf('ask the broker')).toBeLessThan(stack.at(`${UP}schema-registry`));
    expect(stack.calls.filter((c) => c === 'ask the broker')).toHaveLength(21);
  });

  describe('ends before any command is sent (AC-4)', () => {
    it('the broker does not become ready', async () => {
      const stack = new FakeStack();
      stack.brokerSilent = Infinity;
      expect(await verifyStack(stack)).toBe(1);
      expect(stack.printed).toContain('- broker: no broker answered');
      expect(stack.suiteRan).toBe(false);
    });

    it.each<[string, (s: FakeStack) => void, string]>([
      ['Docker does not answer', (s) => s.outcome.set('compose ps', { code: 1, output: 'Cannot connect to the Docker daemon' }), 'Cannot connect to the Docker daemon'],
      ['the jars do not build', (s) => s.outcome.set('bootJar', { code: 1, output: '' }), 'jars'],
      ['an image does not build', (s) => s.outcome.set('oms build', { code: 17, output: '' }), 'images'],
      ['a load run is active', (s) => (s.loadRun = 'load run run-7 is active'), 'load run run-7 is active'],
      ['a second oms-core runs', (s) => s.running.add('oms-core-2'), 'oms-core-2'],
      ['a service runs with other settings', (s) => s.running.add('exchange-simulator') && s.otherSettings.add('exchange-simulator'), 'exchange-simulator runs with other settings'],
      ['the settings cannot be read', (s) => s.outcome.set('compose config', { code: 1, output: 'invalid compose file' }), 'invalid compose file'],
      ['a load run starts during the build', (s) => s.meanwhile.set('bootJar', () => (s.loadRun = 'load run run-8 is active')), 'load run run-8 is active'],
      ['a second oms-core starts during the build', (s) => s.meanwhile.set('bootJar', () => s.running.add('oms-core-2')), 'oms-core-2'],
    ])('%s: nothing is started or stopped', async (_, arrange, message) => {
      const stack = new FakeStack();
      arrange(stack);
      expect(await verifyStack(stack)).toBe(1);
      expect(stack.printed).toContain(message);
      expect(stack.suiteRan).toBe(false);
      expect(stack.changedContainers).toEqual([]);
    });

    it('a service does not become ready: names it and shows its log', async () => {
      const stack = new FakeStack();
      stack.problems = [['keycloak: gave no answer', 'broker: no broker answered']];
      expect(await verifyStack(stack)).toBe(1);
      expect(stack.printed).toContain('keycloak: gave no answer');
      expect(stack.printed).toContain('the last words of the service');
      expect(stack.calls).toContain('compose logs --no-color --tail 40 keycloak');
      expect(stack.calls).toContain('compose logs --no-color --tail 40 broker');
      expect(stack.now()).toBeGreaterThanOrEqual(300_000);
      expect(stack.suiteRan).toBe(false);
    });

    it('a database does not become ready', async () => {
      const stack = new FakeStack();
      stack.outcome.set('exec -T postgres-replica', { code: 2, output: '' });
      expect(await verifyStack(stack)).toBe(1);
      expect(stack.printed).toContain('postgres-replica: ');
      expect(stack.suiteRan).toBe(false);
    });

    it('a container ends: does not wait for the time limit', async () => {
      const stack = new FakeStack();
      stack.ends.add('oms-core');
      stack.problems = [['oms-core: unreachable']];
      expect(await verifyStack(stack)).toBe(1);
      expect(stack.printed).toContain('oms-core: its container has ended');
      expect(stack.now()).toBeLessThan(10_000);
      expect(stack.suiteRan).toBe(false);
    });

    it('the start fails', async () => {
      const stack = new FakeStack();
      stack.outcome.set(`${UP}schema-registry`, { code: 1, output: '' });
      expect(await verifyStack(stack)).toBe(1);
      expect(stack.suiteRan).toBe(false);
      expect([...stack.running].sort()).toEqual(DATABASES);
    });
  });

  describe('stops only what it started (AC-5)', () => {
    const before = [...DATABASES, 'broker', 'grafana'];
    it.each<[string, (s: FakeStack) => void, number]>([
      ['passed', () => {}, 0],
      ['failed', (s) => s.outcome.set('test:stack', { code: 1, output: '' }), 1],
      ['not ready', (s) => (s.problems = [['oms-core: unreachable']]), 1],
      ['interrupted in the suite', (s) => (s.interruptAt = 'test:stack'), 130],
      ['interrupted while starting', (s) => (s.interruptAt = `${UP}postgres`), 130],
    ])('%s', async (_, arrange, code) => {
      const stack = new FakeStack(before);
      arrange(stack);
      expect(await verifyStack(stack)).toBe(code);
      expect([...stack.running].sort()).toEqual([...before].sort());
      expect(stack.calls).toContain('compose stop -t 30 keycloak schema-registry price-service exchange-simulator oms-core');
      expect(stack.calls).toContain('compose up -d --no-deps --no-build postgres postgres-replica broker');
      expect(stack.calls.filter((c) => /\b(down|rm|kill|prune)\b| -v\b|--volumes/.test(c))).toEqual([]);
    });

    it('waits for the guard of a broker outage first, or that would start the broker again (SPEC-0202 AC-9)', async () => {
      const stack = new FakeStack();
      stack.interruptAt = 'test:stack';
      expect(await verifyStack(stack)).toBe(130);
      expect(stack.at('the outage is over')).toBeLessThan(stack.at('compose stop'));
    });

    it('a service that the scenarios do not need may have any settings', async () => {
      const stack = new FakeStack(before);
      stack.otherSettings.add('grafana');
      expect(await verifyStack(stack)).toBe(0);
    });

    it.each([['SIGINT', 130], ['SIGTERM', 143], ['SIGHUP', 129]])('%s has its exit code', async (signal, code) => {
      const stack = new FakeStack(before);
      Object.assign(stack, { interruptAt: 'test:stack', interruptedBy: signal });
      expect(await verifyStack(stack)).toBe(code);
      expect([...stack.running].sort()).toEqual([...before].sort());
    });

    it('a service that somebody started during the build keeps running', async () => {
      const stack = new FakeStack();
      stack.meanwhile.set('bootJar', () => stack.running.add('keycloak'));
      expect(await verifyStack(stack)).toBe(0);
      expect([...stack.running].sort()).toEqual(['keycloak', ...DATABASES]);
    });

    it('interrupted during the build: no container is touched', async () => {
      const stack = new FakeStack(before);
      stack.interruptAt = 'bootJar';
      expect(await verifyStack(stack)).toBe(130);
      expect(stack.changedContainers).toEqual([]);
    });

    it('says so when it cannot restore, even after passing scenarios', async () => {
      const stack = new FakeStack(before);
      stack.outcome.set('compose stop', { code: 1, output: '' });
      expect(await verifyStack(stack)).toBe(1);
      expect(stack.printed).toContain('could not stop');
    });
  });
});

/** The real command, with stand-ins for the programs it calls. They write down each call, and `docker` keeps the running services in a file. */
describe.skipIf(process.platform === 'win32')('npm run verify:stack (SPEC-0198)', () => {
  const script = resolve(__dirname, '../stack/support/verifyStack.ts');
  let dir: string;
  let children: ChildProcess[];
  /** Nothing listens there, so that no Mission Control of this machine is asked. */
  let idlePort: string;
  /** Not the real one, which a verification on this machine may hold. */
  let lockPort: string;

  beforeEach(async () => {
    const closed = await stubHttp(() => {});
    await closed.close();
    idlePort = new URL(closed.url).port;
    const other = await stubHttp(() => {});
    await other.close();
    lockPort = new URL(other.url).port;
    children = [];
    dir = mkdtempSync(join(tmpdir(), 'verify-stack-'));
    mkdirSync(join(dir, 'bin'));
    mkdirSync(join(dir, 'root/mission-control'), { recursive: true });
    writeFileSync(join(dir, 'running'), 'postgres same\n');
    program('root/gradlew', 'exit 0');
    program('bin/npm', 'exit 0');
    // `up` of the infrastructure takes until somebody interrupts it.
    program('bin/docker', `case "$*" in
  *" ps "*) cat "${dir}/running" ;;
  *" config "*) echo "postgres same" ;;
  *"--no-deps --no-build postgres postgres-replica "*) exec sleep 30 ;;
esac`);
  });
  afterEach(() => {
    children.forEach((c) => c.kill('SIGKILL'));
    rmSync(dir, { recursive: true, force: true });
  });

  function program(path: string, body: string): void {
    writeFileSync(join(dir, path), `#!/bin/sh\necho "${basename(path)} $*" >> "${dir}/calls"\n${body}\n`);
    chmodSync(join(dir, path), 0o755);
  }
  const calls = () => (existsSync(join(dir, 'calls')) ? readFileSync(join(dir, 'calls'), 'utf8') : '');

  function start(root = join(dir, 'root'), env: Record<string, string> = {}): { child: ChildProcess; done: Promise<{ code: number | null; output: string }> } {
    const child = spawn(process.execPath, ['--import', 'tsx', script, root], {
      // A group of its own, so that the test can interrupt it like a terminal does: the command and its children.
      detached: true,
      env: { ...process.env, PATH: join(dir, 'bin') + delimiter + process.env.PATH, MC_PORT: idlePort, VERIFY_STACK_LOCK_PORT: lockPort, ...env },
    });
    children.push(child);
    let output = '';
    child.stdout.on('data', (d) => (output += d));
    child.stderr.on('data', (d) => (output += d));
    return { child, done: new Promise((done) => child.on('close', (code) => done({ code, output }))) };
  }

  it('Docker does not answer: says so and exits 1 (AC-4)', async () => {
    program('bin/docker', 'echo "Cannot connect to the Docker daemon" >&2; exit 1');
    const { code, output } = await start().done;
    expect(code, output).toBe(1);
    expect(output).toContain('Docker does not answer: Cannot connect to the Docker daemon');
    expect(calls()).not.toContain('gradlew');
  }, 20_000);

  it('a program that is missing is a failure with its name (AC-4)', async () => {
    rmSync(join(dir, 'root/gradlew'));
    const { code, output } = await start().done;
    expect(code, output).toBe(1);
    expect(output).toContain('gradlew');
    expect(calls()).not.toContain(' up ');
  }, 20_000);

  it('the terminal is closed: restores although nobody reads the output (AC-5)', async () => {
    const { child, done } = start();
    await vi.waitFor(() => expect(calls()).toContain('--no-build postgres postgres-replica '), { timeout: 15_000 });
    child.stdout!.destroy();
    child.stderr!.destroy();
    process.kill(-child.pid!, 'SIGHUP');
    expect((await done).code).toBe(129);
    expect(calls()).toContain('two-instances stop -t 30');
    expect(calls()).toContain('up -d --no-deps --no-build postgres\n');
  }, 20_000);

  // The queue of `spec verify` cannot see this after SIGTERM or a closed terminal: the shell that it watches is gone by then.
  it('a second run waits until the first has restored (AC-6)', async () => {
    const gradle = () => calls().split('\n').filter((c) => c.startsWith('gradlew')).length;
    program('bin/docker', `case "$*" in
  *" ps "*) cat "${dir}/running" ;;
  *" config "*) echo "postgres same" ;;
  *" stop "*) sleep 2; echo stopped >> "${dir}/calls" ;;
  *"--no-deps --no-build postgres postgres-replica "*) exec sleep 30 ;;
esac`);
    program('root/gradlew', `[ -e "${dir}/first" ] && exit 1; touch "${dir}/first"`);
    const first = start();
    await vi.waitFor(() => expect(calls()).toContain('--no-build postgres postgres-replica '), { timeout: 15_000 });
    const second = start();
    await new Promise((r) => setTimeout(r, 1_500));
    expect(gradle()).toBe(1);

    process.kill(-first.child.pid!, 'SIGINT');
    expect((await first.done).code).toBe(130);
    const { code, output } = await second.done;
    expect(code, output).toBe(1);
    expect(output).toContain('The stack is in use');
    expect(calls().indexOf('stopped')).toBeLessThan(calls().lastIndexOf('gradlew'));
  }, 40_000);

  it('interrupted during a broker outage: stops the broker only after its guard has started it (SPEC-0202 AC-9)', async () => {
    const marker = join(dir, 'root/mission-control/test-results/broker-down');
    mkdirSync(join(marker, '..'), { recursive: true });
    writeFileSync(marker, '');
    const { child, done } = start();
    await vi.waitFor(() => expect(calls()).toContain('--no-build postgres postgres-replica '), { timeout: 15_000 });
    process.kill(-child.pid!, 'SIGINT');
    await new Promise((r) => setTimeout(r, 1_500));
    expect(calls()).not.toContain('stop -t 30');
    rmSync(marker);
    expect((await done).code).toBe(130);
    expect(calls()).toContain('stop -t 30');
  }, 30_000);

  it('says when the guard of a broker outage could not start the broker (SPEC-0202 AC-9)', async () => {
    const marker = join(dir, 'root/mission-control/test-results/broker-down');
    mkdirSync(join(marker, '..'), { recursive: true });
    writeFileSync(marker, 'port is taken');
    const { child, done } = start();
    await vi.waitFor(() => expect(calls()).toContain('--no-build postgres postgres-replica '), { timeout: 15_000 });
    process.kill(-child.pid!, 'SIGINT');
    const { output } = await done;
    expect(output).toContain('port is taken');
    expect(existsSync(marker)).toBe(false);
  }, 30_000);

  it('a killed run does not hold the next one', async () => {
    const first = start();
    await vi.waitFor(() => expect(calls()).toContain('--no-build postgres postgres-replica '), { timeout: 15_000 });
    process.kill(-first.child.pid!, 'SIGKILL');
    await first.done;
    program('root/gradlew', 'exit 1');
    const { code, output } = await start().done;
    expect(code, output).toBe(1);
    expect(output).toContain('The jars do not build');
    expect(output).not.toContain('in use');
  }, 30_000);

  it('leaves the root .env to Compose, which reads it in its own way', async () => {
    writeFileSync(join(dir, 'root/.env'), 'OMS_DEV_TOOLS_CLIENT_SECRET=a#b\n');
    program('root/gradlew', `env > "${dir}/env"; exit 1`);
    await start().done;
    expect(readFileSync(join(dir, 'env'), 'utf8')).not.toContain('OMS_DEV_TOOLS_CLIENT_SECRET');
  }, 20_000);

  it('the environment of the shell cannot lead the scenarios to another stack', async () => {
    program('root/gradlew', `env > "${dir}/env"; exit 1`);
    const { code } = await start(undefined, { MC_OMS_URL: 'http://oms.example', MC_ORDER_TOPIC: 'other', SIMULATOR_FILL_DELAY: '60s', OMS_CORE_JAVA_TOOL_OPTIONS: '-Xmx1g', OMS_TOKEN_URI: 'http://idp.example', OMS_DEV_TOOLS_CLIENT_SECRET: 'kept' }).done;
    expect(code).toBe(1);
    const names = readFileSync(join(dir, 'env'), 'utf8').split('\n').map((l) => l.split('=')[0]);
    expect(names.filter((n) => /^(MC_|SIMULATOR_|OMS_TOKEN_URI$|OMS_CORE_JAVA)/.test(n))).toEqual(['MC_PORT']);
    expect(names).toContain('OMS_DEV_TOOLS_CLIENT_SECRET');
  }, 20_000);

  it('deletes the jars of earlier builds, and in a worktree takes the settings of the main checkout (AC-3)', async () => {
    const git = (cwd: string, ...args: string[]) => execFileSync('git', ['-c', 'user.name=t', '-c', 'user.email=t@example.invalid', ...args], { cwd });
    const root = join(dir, 'root');
    git(root, 'init', '-q');
    git(root, 'add', '-A');
    git(root, 'commit', '-qm', 'x');
    const worktree = join(dir, 'ticket');
    git(root, 'worktree', 'add', '-q', '--detach', worktree);
    const libs = join(worktree, 'oms-core/build/libs');
    mkdirSync(libs, { recursive: true });
    writeFileSync(join(libs, 'oms-core-0.0.1-SNAPSHOT.jar'), 'old');
    program('bin/docker', 'case "$*" in *" build "*) exit 1 ;; esac');

    const { code, output } = await start(worktree).done;

    expect(code, output).toBe(1);
    expect(readdirSync(libs)).toEqual([]);
    expect(calls()).toContain(`docker compose -p root --project-directory ${realpathSync(root)} -f ${join(worktree, 'docker-compose.yml')} --profile two-instances ps`);
    expect(calls()).toContain('docker compose -p root build oms-core');
  }, 20_000);

  it.each([['SIGINT', 130], ['SIGTERM', 143], ['SIGHUP', 129]] as const)('%s restores before it exits, a second one too (AC-5)', async (signal, expected) => {
    const { child, done } = start();
    await vi.waitFor(() => expect(calls()).toContain('--no-build postgres postgres-replica '), { timeout: 15_000 });
    process.kill(-child.pid!, signal);
    await vi.waitFor(() => expect(calls()).toContain('stop -t 30'), { timeout: 15_000 });
    if (child.exitCode === null) process.kill(-child.pid!, signal);
    const { code, output } = await done;
    expect(code, output).toBe(expected);
    expect(calls()).toContain('-p root --profile two-instances stop -t 30 postgres-replica broker keycloak schema-registry price-service exchange-simulator oms-core');
    expect(calls()).toContain('-p root --profile two-instances up -d --no-deps --no-build postgres\n');
    expect(calls()).not.toContain('npm');
  }, 40_000);
});
