import { checkKafka } from '../../../src/server/kafka/EventConsumer';
import type { RoleTokens } from '../../../src/server/oms/ClientCredentialsTokens';
import { checkRegistry } from '../../../src/server/run/Preflight';
import type { StackConfig } from './stackConfig';
import { instructionsUrl } from './VenueControl';

/** The instrument every scenario trades. */
export const SYMBOL = 'AAPL';

/** Leaves room within the 15 s of AC-3 for starting Vitest. */
const LIMIT_MS = 10_000;

interface Options {
  limitMs?: number;
  /** null when the brokers answer, else why not. */
  kafka?: () => Promise<string | null>;
}

/**
 * Everything that keeps the suite from starting, one line per service (SPEC-0197 AC-3, AC-4). The
 * checks run at the same time, so that the first command is sent, or refused, within seconds.
 */
export async function checkStack(config: StackConfig, tokens: RoleTokens, { limitMs = LIMIT_MS, kafka }: Options = {}): Promise<string[]> {
  // Two steps of the broker check have this limit each.
  const askKafka = kafka ?? (() => checkKafka(config.kafkaBrokers, limitMs / 2));
  const problems = await Promise.all([
    named('oms-core', checkOmsCore(config, limitMs)),
    named('exchange-simulator', checkSimulator(config.simulatorUrl, limitMs)),
    named('price-service', readQuote(config.priceServiceUrl, limitMs).then(() => null)),
    named('keycloak', checkTokens(tokens)),
    named('broker', askKafka()),
    named('schema-registry', checkRegistry(config.registryUrl, limitMs)),
    named('mission-control', checkNoActiveRun(config.missionControlUrl, limitMs)),
  ]);
  return problems.filter((p) => p !== null);
}

/** The last price of the instrument, from which the scenarios derive theirs. Throws when there is none. */
export async function readQuote(priceServiceUrl: string, limitMs = LIMIT_MS): Promise<number> {
  const url = `${priceServiceUrl}/api/market-data/quotes/${SYMBOL}`;
  const { status, body } = await get(url, limitMs);
  if (status !== 200) throw new Error(`${url} answered ${status}`);
  const last = (body as { last?: unknown } | null)?.last;
  if (typeof last !== 'number' || last <= 0) throw new Error(`${url} has no price for ${SYMBOL}`);
  return last;
}

async function named(service: string, check: Promise<string | null>): Promise<string | null> {
  const problem = await check.catch((e: Error) => e.message);
  return problem === null ? null : `${service}: ${problem}`;
}

/** One after the other: each may take 5 s, and a Keycloak short of memory needs most of that for one. */
async function checkTokens({ client, ops }: RoleTokens): Promise<null> {
  await client.token();
  await ops.token();
  return null;
}

async function checkOmsCore({ omsUrl, allowedHosts }: StackConfig, limitMs: number): Promise<string | null> {
  const host = new URL(omsUrl).hostname;
  if (!allowedHosts.includes(host)) return `host ${host} of ${omsUrl} is not in MC_ALLOWED_HOSTS (${allowedHosts.join(', ')})`;
  return checkHealth(omsUrl, limitMs);
}

/** Scenarios tell the venue how to answer, which a simulator only takes when its control API is on (SPEC-0200). */
async function checkSimulator(baseUrl: string, limitMs: number): Promise<string | null> {
  const unhealthy = await checkHealth(baseUrl, limitMs);
  if (unhealthy) return unhealthy;
  const url = instructionsUrl(baseUrl);
  const { status } = await get(url, limitMs);
  if (status === 404) return 'its control API is off, start it with SIMULATOR_CONTROL_API_ENABLED=true';
  return status === 200 ? null : `${url} answered ${status}`;
}

async function checkHealth(baseUrl: string, limitMs: number): Promise<string | null> {
  const url = `${baseUrl}/actuator/health`;
  const { status } = await get(url, limitMs);
  return status >= 200 && status < 300 ? null : `${url} answered ${status}`;
}

/** Only a Mission Control that is off, or that says it is idle, lets the suite start. */
export async function checkNoActiveRun(baseUrl: string, limitMs: number): Promise<string | null> {
  const url = `${baseUrl}/mc/health`;
  let answer: { status: number; body: unknown };
  try {
    answer = await get(url, limitMs);
  } catch (e) {
    return (e as Unanswered).refused ? null : `cannot tell whether a load run is active: ${(e as Error).message}`;
  }
  const activeRun = (answer.body as { activeRun?: unknown } | null)?.activeRun;
  if (answer.status !== 200 || activeRun === undefined) return `cannot tell whether a load run is active: ${url} answered ${answer.status} ${JSON.stringify(answer.body)}`;
  return activeRun === null ? null : `load run ${String(activeRun)} is active`;
}

class Unanswered extends Error {
  constructor(message: string, readonly refused: boolean) {
    super(message);
  }
}

async function get(url: string, limitMs: number): Promise<{ status: number; body: unknown }> {
  try {
    const res = await fetch(url, { signal: AbortSignal.timeout(limitMs) });
    const text = await res.text();
    return { status: res.status, body: parse(text) };
  } catch (e) {
    const err = e as Error & { cause?: { code?: string } };
    if (err.name === 'TimeoutError') throw new Unanswered(`${url} gave no answer within ${limitMs} ms`, false);
    const code = err.cause?.code;
    throw new Unanswered(`${url} is unreachable: ${code ?? err.message}`, code === 'ECONNREFUSED');
  }
}

function parse(text: string): unknown {
  try {
    return JSON.parse(text);
  } catch {
    return text;
  }
}
