import type { CommandResponse } from '../../src/server/oms/OmsClient';
import type { OmsRole } from '../../src/server/oms/ClientCredentialsTokens';
import { OrderRecords } from '../stack/support/OrderRecords';
import type { Stack } from '../stack/support/ScenarioRun';
import type { StackFaults } from '../stack/support/StackFaults';
import { TOPICS } from './InMemoryEventSource';

type Values = Record<string, unknown>;

/** A number as the Avro decimal of a message: scale 8, big-endian two's complement. */
export function avroDecimal(n: number): Buffer {
  const buffer = Buffer.alloc(8);
  buffer.writeBigInt64BE(BigInt(Math.round(n * 1e8)));
  return buffer;
}

/** An oms-core whose orders change only when a test says so: `publish` updates the query API, the event log and Kafka. */
export class FakeOms {
  readonly sent: { command: { type: string; [field: string]: unknown }; role: OmsRole }[] = [];
  readonly orders = new Map<string, Values>();
  readonly events = new Map<string, Values[]>();
  readonly warnings: string[] = [];
  readonly records = new OrderRecords('S', TOPICS, 'dead');
  readonly redriven: { topic: string; partition: number; offset: string }[] = [];
  /** Answers of command types; the default is a success. */
  answers: Record<string, CommandResponse> = {};
  decodeErrors = 0;
  /** Orders whose hold was given up. */
  readonly released: string[] = [];
  /** What the venue was told, and how many orders had been created before that. */
  readonly instructions: Values[] = [];
  instructionError?: Error;
  private count = 0;

  stack(limitMs = 40): Stack {
    let n = 0;
    return {
      oms: {
        send: async (command, role = 'client') => {
          this.sent.push({ command, role });
          const answer = this.answers[command.type];
          if (answer) return answer;
          return command.type === 'OrderCreateCmd' ? { status: 201, body: { id: `O${++this.count}` } } : { status: 200, body: {} };
        },
        redrive: async ({ topic, partition, offset }) => {
          this.redriven.push({ topic, partition, offset });
          return this.answers.redrive ?? { status: 200, body: {} };
        },
        query: async (path) => {
          const id = path.split('/')[2];
          return path.endsWith('/events') ? { status: 200, body: this.events.get(id) ?? [] } : this.orders.has(id) ? { status: 200, body: this.orders.get(id) } : { status: 404, body: {} };
        },
      },
      instruct: async (instruction) => {
        if (this.instructionError) throw this.instructionError;
        this.instructions.push({ ...instruction, createsBefore: this.count });
      },
      // stackFaults.test.ts has the tests of the class itself
      faults: {
        releaseHold: async (orderId: string) => {
          this.released.push(orderId);
          delete this.answers.OrderExpireCmd;
        },
      } as unknown as StackFaults,
      records: this.records,
      quote: 170,
      newClOrdId: () => `C${++n}`,
      decodeErrors: () => this.decodeErrors,
      limitMs,
      warn: (text) => this.warnings.push(text),
    };
  }

  /** A change of an order. */
  publish(orderId: string, version: number, state: string, values: Values = {}, clOrdId = `C-${orderId}`): void {
    const order = { orderId, version, state, orderQty: 100, price: 85, cumQty: 0, leavesQty: 100, ...values };
    this.orders.set(orderId, order);
    this.events.set(orderId, [...(this.events.get(orderId) ?? []), { version, event: 'X', resultingState: state }]);
    this.message(orderId, version, state, order, clOrdId);
  }

  /** Only the Kafka message of a change. */
  message(orderId: string, version: number, state: string, values: Values = {}, clOrdId = `C-${orderId}`): void {
    const all = { orderQty: 100, price: 85, cumQty: 0, leavesQty: 100, ...values };
    const value = Object.fromEntries(Object.entries(all).map(([k, v]) => [k, typeof v === 'number' ? avroDecimal(v) : v]));
    this.records.add({ topic: TOPICS.orders, partition: 0, offset: '0', key: orderId, headers: {}, value: { ...value, sessionId: 'S', clOrdId, orderId, version, state } });
  }

  deadLetter(orderId: string, offset: string): void {
    this.records.add({ topic: 'dead', partition: 0, offset, key: orderId, headers: {}, value: { orderId } });
  }

  execution(orderId: string, execId: string, orderVersion: number, lastQty: number): void {
    this.records.add({ topic: TOPICS.executions, partition: 0, offset: '0', key: orderId, headers: {}, value: { sessionId: 'S', orderId, execId, orderVersion, execType: 'F', lastQty: avroDecimal(lastQty), lastPx: avroDecimal(170) } });
  }
}
