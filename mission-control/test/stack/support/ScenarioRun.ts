import { randomUUID } from 'node:crypto';
import type { OmsRole } from '../../../src/server/oms/ClientCredentialsTokens';
import type { CommandResponse, OmsClient } from '../../../src/server/oms/OmsClient';
import type { DeadLetter, ExecutionRecord, OrderRecords, OrderSnapshot } from './OrderRecords';
import { SYMBOL } from './preflight';
import type { StackFaults } from './StackFaults';
import type { Instruction, OrderInstruction } from './VenueControl';

/** What a scenario works with; one for the whole suite. */
export interface Stack {
  oms: Pick<OmsClient, 'send' | 'query' | 'redrive'>;
  /** Breaks a part of the stack for a while (SPEC-0202). */
  faults: StackFaults;
  /** Tells the venue how to answer an order; fails when it does not take that. */
  instruct(instruction: OrderInstruction): Promise<void>;
  records: OrderRecords;
  /** The last price of the instrument, read when the suite started. */
  quote: number;
  newClOrdId(): string;
  /** Kafka records that could not be decoded so far. */
  decodeErrors(): number;
  /** How long an expectation may take. */
  limitMs: number;
  warn(text: string): void;
}

export type Expected = Partial<Omit<OrderSnapshot, 'orderId' | 'clOrdId'>>;
type Fields = Record<string, unknown>;

const ACCOUNT = 'ACC-SMOKE';
const WORKING = ['UNACK', 'LIVE'];
/** Compared between the query API and the last message; the version is compared before. */
const COMPARED = ['state', 'orderQty', 'price', 'cumQty', 'leavesQty'] as const;

/**
 * Runs the body, then checks that Kafka, the query API and the event log agree on every order it
 * created. At last, also after a failure, it ends the orders that still work. Any failure becomes one
 * text with the scenario's name and the history of its orders (SPEC-0197 AC-2, AC-7).
 */
export async function runScenario(stack: Stack, name: string, body: (s: ScenarioRun) => Promise<void>): Promise<void> {
  const run = new ScenarioRun(stack);
  const decodeErrorsBefore = stack.decodeErrors();
  try {
    await body(run);
    for (const order of run.orders) await order.checkConsistency();
  } catch (e) {
    const undecoded = stack.decodeErrors() - decodeErrorsBefore;
    const lines = [`Scenario "${name}": ${(e as Error).message}`, ...run.orders.map((o) => o.history())];
    if (undecoded) lines.push(`${undecoded} Kafka records could not be decoded`);
    throw new ScenarioFailure(lines.join('\n'), { cause: e });
  } finally {
    for (const order of run.orders) await order.end();
  }
}

export class ScenarioFailure extends Error {
  override name = 'ScenarioFailure';
}

export class ScenarioRun {
  readonly orders: ScenarioOrder[] = [];
  /** Buy prices relative to the quote: two that rest at the venue, and one that it refuses. */
  readonly restingPrice: number;
  readonly otherRestingPrice: number;
  readonly priceOutsideCollar: number;

  get faults(): StackFaults {
    return this.stack.faults;
  }

  constructor(private readonly stack: Stack) {
    const cents = (factor: number) => Math.round(stack.quote * factor * 100) / 100;
    this.restingPrice = cents(0.5);
    this.otherRestingPrice = cents(0.6);
    this.priceOutsideCollar = cents(1.5);
  }

  /** A new buy order, which oms-core must accept. With an instruction, the venue answers it as that says. */
  async create(fields: Fields, instruction?: Instruction): Promise<ScenarioOrder> {
    const answer = await this.tryCreate(fields, instruction);
    if (answer.status !== 201) throw refused('OrderCreateCmd', 201, answer);
    return this.orders.at(-1)!;
  }

  /** A create that oms-core may refuse; returns its answer. */
  async tryCreate(fields: Fields, instruction?: Instruction): Promise<CommandResponse> {
    const order = { sessionId: this.stack.records.sessionId, clOrdId: this.stack.newClOrdId(), account: ACCOUNT, symbol: SYMBOL, side: 'BUY', timeInForce: 'DAY', ...fields };
    if (instruction) await this.stack.instruct({ ...instruction, sessionId: order.sessionId, clOrdId: order.clOrdId });
    const answer = await this.stack.oms.send({ type: 'OrderCreateCmd', apiVersion: '1.0.0', order });
    const orderId = answer.status === 201 ? String((answer.body as { id: unknown }).id) : answer.status === null ? await this.createdAnyway(order.clOrdId) : undefined;
    if (orderId) this.orders.push(new ScenarioOrder(this.stack, orderId, order.clOrdId));
    return answer;
  }

  /** The id of an order that oms-core created although its answer did not arrive, so that it is ended too. */
  private async createdAnyway(clOrdId: string): Promise<string | undefined> {
    const orderId = await this.stack.records.until(() => this.orderIdsOnKafka(clOrdId).find((id) => !this.orders.some((o) => o.orderId === id)), this.stack.limitMs);
    if (!orderId) this.stack.warn(`no answer to the create of ${clOrdId}, and no message of a new order on Kafka: it may have been created later and still work`);
    return orderId;
  }

  /** GET /api/query{path}, which must answer 200. */
  async query(path: string): Promise<unknown> {
    return query(this.stack, path);
  }

  /** The ids of the orders that Kafka shows for a client order id. */
  orderIdsOnKafka(clOrdId: string): string[] {
    return this.stack.records.orderIdsOf(clOrdId);
  }
}

export class ScenarioOrder {
  /** How many messages `reaches` has gone through. */
  private passed = 0;
  /** How many dead letters the scenario has asked for. Any other is a failure. */
  private expectedDeadLetters = 0;

  constructor(
    private readonly stack: Stack,
    readonly orderId: string,
    readonly clOrdId: string,
  ) {}

  /** A command for this order, which oms-core must accept. */
  async send(command: { type: string; [field: string]: unknown }, role: OmsRole = 'client'): Promise<void> {
    const answer = await this.trySend(command, role);
    if (answer.status !== 200) throw refused(command.type, 200, answer);
  }

  /** The next message with all the expected values, after the one found last. */
  async reaches(expected: Expected, limitMs = this.stack.limitMs): Promise<OrderSnapshot> {
    const keys = Object.keys(expected) as (keyof Expected)[];
    const found = await this.stack.records.until(() => {
      const at = this.messages().findIndex((m, i) => i >= this.passed && keys.every((k) => m[k] === expected[k]));
      if (at < 0) return undefined;
      this.passed = at + 1;
      return this.messages()[at];
    }, limitMs);
    if (found) return found;
    const last = this.messages().at(-1);
    throw new Error(`expected ${values(expected, keys)} ${this.within(limitMs)}\nseen last: ${last ? values(last, keys) : 'nothing'}`);
  }

  /** The order's executions, as soon as they are complete. They come on a topic of their own, so they can be late. */
  async executions(expectation: string, complete: (all: ExecutionRecord[]) => boolean): Promise<ExecutionRecord[]> {
    const all = () => this.stack.records.executions(this.orderId);
    const found = await this.stack.records.until(() => (complete(all()) ? all() : undefined), this.stack.limitMs);
    if (!found) throw new Error(`expected executions ${expectation} ${this.within()}`);
    return found;
  }

  /** Waits until so many commands of the order, in all, are on the dead-letter topic. */
  async deadLetters(count: number): Promise<DeadLetter[]> {
    this.expectedDeadLetters = count;
    const all = () => this.stack.records.deadLetters(this.orderId);
    const found = await this.stack.records.until(() => (all().length >= count ? all() : undefined), this.stack.limitMs);
    if (!found) throw new Error(`expected ${count} dead letters ${this.within()}, seen ${all().length}`);
    return found;
  }

  /** Sends a dead letter back to oms-core, as an operator does. */
  async redrive(deadLetter: DeadLetter): Promise<void> {
    const answer = await this.stack.oms.redrive(deadLetter);
    if (answer.status !== 200) throw refused('The redrive', 200, answer);
  }

  /** Kafka, the query API and the event log must tell the same, and nothing may follow the end state (AC-7). */
  async checkConsistency(): Promise<void> {
    const path = `/orders/${encodeURIComponent(this.orderId)}`;
    const api = (await query(this.stack, path)) as OrderSnapshot;
    const arrived = await this.stack.records.until(() => this.messages().find((m) => m.version === api.version), this.stack.limitMs);
    if (!arrived) throw new Error(`expected version ${api.version} of the query API on Kafka ${this.within()}`);

    const versions = this.messages().map((m) => m.version);
    const complete = Array.from({ length: Math.max(...versions) }, (_, i) => i + 1).join(', ');
    if (versions.join(', ') !== complete) throw new Error(`expected versions ${complete} on Kafka in this order, seen ${versions.join(', ')}`);

    const last = this.messages().at(-1)!;
    const end = this.messages()[this.passed - 1];
    if (end && end.version !== last.version) throw new Error(`expected nothing after version ${end.version}, seen version ${last.version}`);

    const different = COMPARED.filter((k) => (api[k] ?? null) !== last[k]);
    if (different.length) throw new Error(`the query API shows ${values(api, different)}, the last message ${values(last, different)}`);

    const events = (await query(this.stack, `${path}/events`)) as { version: number; resultingState?: string }[];
    const logged = events.map((e) => e.version).join(', ');
    if (logged !== complete) throw new Error(`the event log has versions ${logged || 'none'}, Kafka ${complete}`);
    const state = events.at(-1)!.resultingState;
    if (state !== last.state) throw new Error(`the event log ends in state ${state}, the last message in ${last.state}`);

    const dead = this.stack.records.deadLetters(this.orderId).length;
    if (dead !== this.expectedDeadLetters) throw new Error(`expected ${this.expectedDeadLetters} dead letters, seen ${dead}`);
  }

  /** Expires the order when it still works. The venue would refuse a cancel after a bust (design D7). */
  async end(): Promise<void> {
    try {
      const { state } = (await query(this.stack, `/orders/${encodeURIComponent(this.orderId)}`)) as OrderSnapshot;
      if (!WORKING.includes(String(state))) return;
      const expire = () => this.trySend({ type: 'OrderExpireCmd', text: 'End of a scenario' }, 'ops');
      let answer = await expire();
      if ((answer.body as { type?: string } | null)?.type === 'urn:oms:error:key-held') {
        await this.stack.faults.releaseHold(this.orderId);
        this.stack.warn(`order ${this.orderId} was held by a dead letter at the end of its scenario; the hold was released`);
        answer = await expire();
      }
      if (answer.status !== 200) throw refused('OrderExpireCmd', 200, answer);
    } catch (e) {
      this.stack.warn(`order ${this.orderId} was not ended: ${(e as Error).message}`);
    }
  }

  /** What Kafka showed of the order, one line per message. */
  history(): string {
    const messages = this.messages().map((m) => {
      const state = [m.state, m.cancelState].filter(Boolean).join(' ');
      return `  v${m.version} ${state}  qty ${m.orderQty} @ ${m.price ?? 'market'}  cum ${m.cumQty}  leaves ${m.leavesQty}${m.rejectReason ? `  "${m.rejectReason}"` : ''}`;
    });
    const executions = this.stack.records.executions(this.orderId).map((e) => `  execution ${e.execId} (v${e.orderVersion}, type ${e.execType})  ${e.lastQty} @ ${e.lastPx}`);
    const dead = this.stack.records.deadLetters(this.orderId).map((d) => `  dead letter ${d.topic}/${d.partition}/${d.offset}`);
    return [`order ${this.orderId} (clOrdId ${this.clOrdId})`, ...(messages.length ? messages : ['  no message on Kafka']), ...executions, ...dead].join('\n');
  }

  private messages(): OrderSnapshot[] {
    return this.stack.records.snapshots(this.orderId);
  }

  /** A command for this order that oms-core may refuse; returns its answer. */
  trySend(command: { type: string; [field: string]: unknown }, role: OmsRole = 'client'): Promise<CommandResponse> {
    return this.stack.oms.send({ apiVersion: '1.0.0', ...command, orderId: this.orderId, commandId: randomUUID() }, role);
  }

  private within(limitMs = this.stack.limitMs): string {
    return `within ${limitMs / 1000} s`;
  }
}

const values = (of: Partial<OrderSnapshot>, keys: readonly (keyof OrderSnapshot)[]) => keys.map((k) => `${k} ${of[k] ?? 'none'}`).join(', ');

function refused(type: string, expected: number, { status, body, error }: CommandResponse): Error {
  return new Error(`${type} was not accepted: expected HTTP ${expected}, seen ${status ?? 'no answer'} ${error ?? JSON.stringify(body)}`);
}

async function query({ oms }: Stack, path: string): Promise<unknown> {
  const { status, body } = await oms.query(path);
  if (status !== 200) throw new Error(`the query API answered ${status} for ${path}: ${JSON.stringify(body)}`);
  return body;
}
