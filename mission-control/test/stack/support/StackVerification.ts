/** The services whose images are built from this repository. */
const BUILT = ['oms-core', 'exchange-simulator', 'price-service'];
const DATABASES = ['postgres', 'postgres-replica'];
/** These start first: oms-core ends when its database does not answer, and the Schema Registry when Kafka does not within 40 s. */
const INFRASTRUCTURE = [...DATABASES, 'broker', 'keycloak'];
const SERVICES = ['schema-registry', 'price-service', 'exchange-simulator', 'oms-core'];
/** Everything the scenarios need. The observability stack is not in it: both do not fit in a small Docker VM. */
const NEEDED = [...INFRASTRUCTURE, ...SERVICES];

const READY_WITHIN_MS = 5 * 60_000;
const LOOK_EVERY_MS = 3_000;
const LOG_LINES = '40';
const EXIT_CODES: Record<string, number> = { SIGHUP: 129, SIGINT: 130, SIGTERM: 143 };

export interface Result {
  code: number;
  output: string;
}

/** What the verification calls. Ends a running command, and `sleep`, when `signal` is aborted. */
export interface Tools {
  /** The options of `docker compose`: to build from this checkout, and to run the containers of the main checkout. */
  compose: { build: string[]; run: string[] };
  /** Aborted with the name of the signal that interrupts the command. */
  signal: AbortSignal;
  /** Runs a command. `show`: its output goes to the log, not to the result. `finish`: an interruption does not end it. `env`: added to the environment. */
  run(program: string, args: string[], options?: { show?: boolean; finish?: boolean; env?: Record<string, string> }): Promise<Result>;
  /** Waits until no other verification uses the stack, and holds it until this process ends. */
  waitForTurn(): Promise<void>;
  /** Deletes the jars of earlier builds. One of another version would get into the image. */
  deleteJars(): Promise<void>;
  /** Why a load run keeps the stack busy, or null. */
  activeRun(): Promise<string | null>;
  /** Waits until a broker outage of the scenarios is over, also when they were interrupted. */
  outageOver(): Promise<void>;
  /** Why the broker does not answer, or null. */
  brokerProblem(): Promise<string | null>;
  /** One line `<service>: <problem>` for each service that is not ready. `secrets`: those of the development clients. */
  notReady(secrets: Record<string, string>): Promise<string[]>;
  now(): number;
  sleep(ms: number): Promise<void>;
  print(text: string): void;
}

/** Ends the verification with a message and no stack trace. */
class Refusal extends Error {}

/**
 * Builds the services from the code of this checkout, starts what the scenarios need, runs them, and
 * leaves the same services running as before (SPEC-0198). Returns the exit code.
 */
export async function verifyStack(tools: Tools): Promise<number> {
  const docker = (...args: string[]) => ['compose', ...tools.compose.run, '--profile', 'two-instances', ...args];

  /** A step of the verification: an interruption ends it, and nothing follows it. */
  const run = async (program: string, args: string[], show = false, env?: Record<string, string>): Promise<Result> => {
    tools.signal.throwIfAborted();
    const result = await tools.run(program, args, { show, env });
    tools.signal.throwIfAborted();
    return result;
  };
  const must = async (failure: string, program: string, args: string[]): Promise<void> => {
    const { code } = await run(program, args, true);
    if (code !== 0) throw new Refusal(`${failure} (exit code ${code})`);
  };
  const step = async <T>(name: string, work: () => Promise<T>): Promise<T> => {
    tools.print(`\n== ${name}`);
    const start = tools.now();
    try {
      return await work();
    } finally {
      tools.print(`== ${name}: ${Math.round((tools.now() - start) / 1000)} s`);
    }
  };
  /** The services that run, each with the hash of the settings that its container was created with. */
  const runningServices = async (): Promise<Map<string, string>> => {
    const { code, output } = await run('docker', docker('ps', '--status', 'running', '--format', '{{.Service}} {{.Label "com.docker.compose.config-hash"}}'));
    if (code !== 0) throw new Refusal(`Docker does not answer: ${output.trim()}`);
    return hashes(output);
  };
  const hashes = (output: string) => new Map(output.split(/\r?\n/).filter(Boolean).map((l) => l.split(' ') as [string, string]));

  /** The services that run now. Ends the verification when replacing containers would disturb somebody. */
  const checkFree = async (): Promise<string[]> => {
    const running = await runningServices();
    if (running.has('oms-core-2')) throw new Refusal('oms-core-2 is running and would take commands with other code; stop it first');
    const busy = await tools.activeRun();
    if (busy) throw new Refusal(busy);
    await checkSettings(running);
    return [...running.keys()];
  };
  /** Compose would recreate a container with other settings, for example of a load run, and nothing could bring those back. */
  const checkSettings = async (running: Map<string, string>): Promise<void> => {
    const { code, output } = await run('docker', docker('config', '--hash', NEEDED.join(',')));
    if (code !== 0) throw new Refusal(`Compose cannot read its settings: ${output.trim()}`);
    const wanted = hashes(output);
    const other = NEEDED.filter((s) => running.has(s) && running.get(s) !== wanted.get(s));
    if (other.length) throw new Refusal(other.map((s) => `${s} runs with other settings than docker-compose.yml and .env give; stop it first, or start it again with those`).join('\n'));
  };
  /** As Compose gives them to Keycloak, from the shell or the root .env. */
  const clientSecrets = async (): Promise<Record<string, string>> => {
    const { code, output } = await run('docker', docker('config', '--environment'));
    if (code !== 0) throw new Refusal(`Compose cannot read its settings: ${output.trim()}`);
    return Object.fromEntries([...output.matchAll(/^(OMS_\w+_SECRET)=(.*?)\r?$/gm)].map((m) => [m[1], m[2]]));
  };
  const build = async (): Promise<void> => {
    await tools.deleteJars();
    await must('The jars do not build', './gradlew', [':oms-core:bootJar', ':oms-exchange-simulator:bootJar', ':oms-price-service:bootJar']);
    await must('The images do not build', 'docker', ['compose', ...tools.compose.build, 'build', ...BUILT]);
  };
  /** Compose also replaces a running container when its image has changed. */
  const start = (services: string[]) => must(`Could not start ${services.join(', ')}`, 'docker', docker('up', '-d', '--no-deps', '--no-build', ...services));

  /** Over TCP, because a new database first runs a temporary server that listens on its socket only. */
  const infrastructureProblems = async (): Promise<string[]> => {
    const problems: string[] = [];
    for (const service of DATABASES) {
      const { code } = await run('docker', docker('exec', '-T', service, 'pg_isready', '-q', '-h', 'localhost'));
      if (code !== 0) problems.push(`${service}: the database accepts no connection`);
    }
    const broker = await tools.brokerProblem();
    if (broker) problems.push(`broker: ${broker}`);
    return problems;
  };
  const waitUntilReady = async (services: string[], look: () => Promise<string[]>): Promise<void> => {
    const deadline = tools.now() + READY_WITHIN_MS;
    for (;;) {
      const problems = await look();
      tools.signal.throwIfAborted();
      if (!problems.length) return;
      const running = await runningServices();
      const ended = services.filter((s) => !running.has(s)).map((s) => `${s}: its container has ended`);
      if (ended.length || tools.now() >= deadline) {
        const all = [...ended, ...problems];
        await showLogs(all);
        throw new Refusal(['The stack is not ready, no command was sent:', ...all.map((p) => `- ${p}`)].join('\n'));
      }
      await tools.sleep(LOOK_EVERY_MS);
    }
  };
  const showLogs = async (problems: string[]): Promise<void> => {
    for (const service of NEEDED.filter((s) => problems.some((p) => p.startsWith(`${s}:`)))) {
      const { output } = await run('docker', docker('logs', '--no-color', '--tail', LOG_LINES, service));
      tools.print(`\n-- ${service}, last log lines\n${output}`);
    }
  };

  /** Stops what did not run before and starts what did, also after an interruption. Never removes anything. */
  const restore = async (before: string[]): Promise<boolean> => {
    await tools.outageOver(); // or the broker would be started after it was stopped here
    const started = NEEDED.filter((s) => !before.includes(s));
    const kept = NEEDED.filter((s) => before.includes(s));
    let restored = true;
    const compose = async (what: string, services: string[], ...args: string[]): Promise<void> => {
      if (!services.length) return;
      const { code, output } = await tools.run('docker', docker(...args, ...services), { finish: true });
      if (code === 0) return;
      restored = false;
      tools.print(`could not ${what} ${services.join(', ')} (exit code ${code}): ${output.trim()}`);
    };
    await compose('stop', started, 'stop', '-t', '30');
    await compose('start again', kept, 'up', '-d', '--no-deps', '--no-build');
    return restored;
  };

  try {
    await tools.waitForTurn();
    await checkFree();
    await step('Build', build);
    // Again: a build can take minutes, and until now no container was touched.
    const before = await checkFree();
    const secrets = await clientSecrets();
    let code: number;
    let restored = false;
    try {
      await step('Start', async () => {
        await start(INFRASTRUCTURE);
        await waitUntilReady(INFRASTRUCTURE, infrastructureProblems);
        await start(SERVICES);
        await waitUntilReady(NEEDED, () => tools.notReady(secrets));
      });
      ({ code } = await step('Scenarios', () => run('npm', ['run', 'test:stack'], true, secrets)));
    } finally {
      restored = await step('Restore', () => restore(before));
    }
    return code === 0 && !restored ? 1 : code;
  } catch (e) {
    if (tools.signal.aborted) {
      tools.print(`Interrupted by ${String(tools.signal.reason)}`);
      return EXIT_CODES[String(tools.signal.reason)] ?? 1;
    }
    if (!(e instanceof Refusal)) throw e;
    tools.print(e.message);
    return 1;
  }
}
