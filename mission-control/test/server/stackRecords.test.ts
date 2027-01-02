import avro from 'avsc';
import { decimal } from '../stack/support/decimals';
import { OrderRecords } from '../stack/support/OrderRecords';
import type { KafkaRecord } from '../../src/server/kafka/EventConsumer';
import { TOPICS } from '../support/InMemoryEventSource';
import { fullRecord, inlinedSchema } from '../support/stubRegistry';

const bytes = (...b: number[]) => Buffer.from(b);

describe('Avro decimals of the stack suite (SPEC-0197)', () => {
  it('reads decimals of scale 8 as the contract encodes them', () => {
    const type = avro.Type.forSchema(JSON.parse(inlinedSchema('OrderMessage')));
    // 300, -1, 0 and 170.00000001, unscaled in two's complement.
    const raw = { orderQty: bytes(0x06, 0xfc, 0x23, 0xac, 0x00), cumQty: bytes(0xfa, 0x0a, 0x1f, 0x00), leavesQty: bytes(0), price: bytes(0x03, 0xf5, 0x47, 0x6a, 0x01), avgPx: null };
    const value = type.fromBuffer(type.toBuffer(fullRecord('OrderMessage', raw)));
    expect(decimal(value.orderQty)).toBe(300);
    expect(decimal(value.cumQty)).toBe(-1);
    expect(decimal(value.leavesQty)).toBe(0);
    expect(decimal(value.price)).toBe(170.00000001);
    expect(decimal(value.avgPx)).toBeNull();
  });
});

describe('OrderRecords (SPEC-0197)', () => {
  const record = (topic: string, value: Record<string, unknown>): KafkaRecord => ({ topic, partition: 0, offset: '0', key: null, headers: {}, value });
  const order = (version: number, state: string, more = {}) => record(TOPICS.orders, { sessionId: 'S', clOrdId: 'C1', orderId: 'O1', version, state, ...more });
  const execution = (execId: string, orderVersion: number, more = {}) => record(TOPICS.executions, { sessionId: 'S', clOrdId: 'C1', orderId: 'O1', execId, orderVersion, ...more });
  const states = (r: OrderRecords) => r.snapshots('O1').map((s) => `${s.version} ${s.state}`);

  it('keeps the records of its session, in order of arrival', () => {
    const r = new OrderRecords('S', TOPICS);
    r.add(order(1, 'UNACK', { orderQty: bytes(0x06, 0xfc, 0x23, 0xac, 0x00), rejectReason: null }));
    r.add(order(3, 'FILLED'));
    r.add(order(2, 'LIVE'));
    r.add(order(1, 'UNACK', { sessionId: 'other', orderId: 'O2' }));
    r.add(record('another-topic', order(9, 'LIVE').value));
    expect(states(r)).toEqual(['1 UNACK', '3 FILLED', '2 LIVE']);
    expect(r.snapshots('O1')[0]).toMatchObject({ clOrdId: 'C1', orderQty: 300, price: null, rejectReason: null });
    expect(r.orderIdsOf('C1')).toEqual(['O1']);
    expect(r.snapshots('O2')).toEqual([]);
  });

  it('drops repeats', () => {
    const r = new OrderRecords('S', TOPICS);
    for (const again of [order(1, 'UNACK'), order(1, 'UNACK'), execution('E1', 3), execution('E1', 3), execution('E1', 4, { execType: 'H', execRefId: 'E1' })]) r.add(again);
    expect(states(r)).toEqual(['1 UNACK']);
    expect(r.executions('O1').map((e) => [e.execId, e.orderVersion, e.execType])).toEqual([['E1', 3, null], ['E1', 4, 'H']]);
  });

  it('keeps dead letters by the order they were keyed with, without repeats (SPEC-0202)', () => {
    const r = new OrderRecords('S', TOPICS, 'dead');
    const dead = (key: string, offset: string) => ({ ...record('dead', { orderId: key }), key, offset });
    for (const again of [dead('O1', '4'), dead('O1', '4'), dead('O2', '5'), dead('O1', '6')]) r.add(again);
    expect(r.deadLetters('O1').map((d) => [d.topic, d.partition, d.offset])).toEqual([['dead', 0, '4'], ['dead', 0, '6']]);
    expect(r.deadLetters('O9')).toEqual([]);
  });

  it('waits until a record brings a match, or the limit passes', async () => {
    const r = new OrderRecords('S', TOPICS);
    const live = () => r.snapshots('O1').find((s) => s.state === 'LIVE');
    const waiting = r.until(live, 5000);
    r.add(order(1, 'UNACK'));
    r.add(order(2, 'LIVE'));
    expect((await waiting)?.version).toBe(2);
    expect((await r.until(live, 5000))?.version).toBe(2);
    expect(await r.until(() => r.snapshots('O9')[0], 20)).toBeUndefined();
  });

  it('gives an error of the waiting check to its caller only, never to the Kafka reader', async () => {
    const r = new OrderRecords('S', TOPICS);
    await expect(r.until(() => r.executions('O1')[0].execId, 5000)).rejects.toThrow(TypeError);
    const later = r.until(() => {
      if (r.snapshots('O1').length) throw new Error('boom');
      return undefined;
    }, 5000);
    expect(() => r.add(order(1, 'UNACK'))).not.toThrow();
    await expect(later).rejects.toThrow('boom');
    expect(() => r.add(order(2, 'LIVE'))).not.toThrow();
  });
});
