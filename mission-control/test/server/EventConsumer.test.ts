import { SchemaRegistry } from '@kafkajs/confluent-schema-registry';
import { RecordDecoder } from '../../src/server/kafka/EventConsumer';
import { toTrackerEvent } from '../../src/server/run/trackerEvents';
import { TOPICS } from '../support/InMemoryEventSource';
import { fullRecord, stubRegistry, type StubRegistry } from '../support/stubRegistry';

const NOW_US = 1_762_600_000_000_123; // ≈ 2025-11 in µs: above 2^50, below MAX_SAFE_INTEGER

describe('RecordDecoder', () => {
  let registry: StubRegistry;
  let encoder: SchemaRegistry;
  beforeAll(async () => {
    registry = await stubRegistry();
    encoder = new SchemaRegistry({ host: registry.url });
  });
  afterAll(async () => registry.close());

  const ORDER = {
    orderId: 'O1',
    sessionId: 'mc-r1',
    clOrdId: 'r1-0',
    state: 'LIVE',
    version: 2,
    rejectReason: null,
    orderReceivedTime: NOW_US,
    ackTime: NOW_US + 2500,
    marketSendTime: NOW_US + 4000,
    marketAckTime: NOW_US + 16000,
  };
  const EXECUTION = { execId: 'O1-F1', orderId: 'O1', sessionId: 'mc-r1', clOrdId: 'r1-0', orderVersion: 3, state: 'FILLED' };

  /** A record as kafkajs hands it over. */
  const message = (topic: string, value: Buffer | null, over: object = {}) => ({ topic, partition: 0, message: { key: null, value, offset: '0', headers: {}, ...over } });

  it("keeps every field and the record's metadata (SPEC-0196 AC-5)", async () => {
    const decoder = new RecordDecoder(registry.url);
    const sent = fullRecord('OrderMessage', { ...ORDER, symbol: 'AAPL' });
    const value = await encoder.encode(registry.ids.OrderMessage, sent);
    expect(value[0]).toBe(0); // Confluent magic byte
    const record = await decoder.decode({
      topic: 'any_topic',
      partition: 7,
      message: { key: Buffer.from('O1'), value, offset: '9007199254740993', headers: { traceparent: Buffer.from('00-ab-cd-01'), retry: [Buffer.from('1'), '2'], none: undefined } },
    });
    expect(record).toEqual({
      topic: 'any_topic',
      partition: 7,
      offset: '9007199254740993',
      key: 'O1',
      headers: { traceparent: ['00-ab-cd-01'], retry: ['1', '2'], none: [] },
      value: expect.anything(),
    });
    expect({ ...record!.value }).toEqual(sent);
    expect(Object.keys(sent).length).toBeGreaterThan(20);
    expect((await decoder.decode(message('any_topic', value)))!.key).toBeNull();
  });

  it('gives the tracker the events of the order and execution topics (AC-2)', async () => {
    const decoder = new RecordDecoder(registry.url);
    const order = (await decoder.decode(message(TOPICS.orders, await encoder.encode(registry.ids.OrderMessage, fullRecord('OrderMessage', ORDER)))))!;
    expect(toTrackerEvent(order, TOPICS)).toEqual({ kind: 'order', ...ORDER });
    const execution = (await decoder.decode(message(TOPICS.executions, await encoder.encode(registry.ids.OrderExecution, fullRecord('OrderExecution', EXECUTION)))))!;
    expect(toTrackerEvent(execution, TOPICS)).toEqual({ kind: 'execution', ...EXECUTION });
    expect(toTrackerEvent({ ...order, topic: 'some_other_topic' }, TOPICS)).toBeNull();
  });

  it('counts records that cannot be decoded and goes on (SPEC-0196 AC-5)', async () => {
    const decoder = new RecordDecoder(registry.url);
    expect(await decoder.decode(message(TOPICS.orders, Buffer.from('not avro')))).toBeNull();
    expect(await decoder.decode(message(TOPICS.orders, Buffer.from([0, 0, 0, 0, 99, 1, 2])))).toBeNull(); // unknown schema id
    expect(await decoder.decode(message(TOPICS.orders, null))).toBeNull(); // a tombstone is no error
    expect(decoder.decodeErrors).toBe(2);
    expect(await decoder.decode(message(TOPICS.orders, await encoder.encode(registry.ids.OrderMessage, fullRecord('OrderMessage', ORDER))))).not.toBeNull();
  });
});
