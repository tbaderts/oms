import { SchemaRegistry } from '@kafkajs/confluent-schema-registry';
import { KafkaEventSource, type KafkaRecord } from '../../src/server/kafka/EventConsumer';
import { FakeBroker } from '../support/FakeBroker';
import { TOPICS } from '../support/InMemoryEventSource';
import { fullRecord, stubRegistry, type StubRegistry } from '../support/stubRegistry';

describe('KafkaEventSource (SPEC-0196 AC-4)', () => {
  let registry: StubRegistry;
  let order: (orderId: string) => Promise<Buffer>;
  let broker: FakeBroker;
  let source: KafkaEventSource;
  let received: KafkaRecord[];
  beforeAll(async () => {
    registry = await stubRegistry();
    const encoder = new SchemaRegistry({ host: registry.url });
    order = (orderId) => encoder.encode(registry.ids.OrderMessage, fullRecord('OrderMessage', { orderId }));
  });
  afterAll(async () => registry.close());

  beforeEach(() => {
    broker = new FakeBroker({ [TOPICS.orders]: 3, [TOPICS.executions]: 1 });
    source = new KafkaEventSource({ brokers: [], registryUrl: registry.url, topics: Object.values(TOPICS), joinTimeoutMs: 200, kafka: broker.kafka() });
    received = [];
  });
  afterEach(async () => source.stop());

  const ids = () => received.map((r) => r.value.orderId).sort();
  const settle = () => new Promise((r) => setTimeout(r, 120));

  it('delivers a record published right after start, and none from before', async () => {
    const [old, first, second] = await Promise.all(['OLD', 'NEW-1', 'NEW-2'].map(order));
    broker.publish(TOPICS.orders, 0, old);
    broker.publish(TOPICS.orders, 2, old);
    await source.start('g', (r) => received.push(r));
    broker.publish(TOPICS.orders, 0, first);
    broker.publish(TOPICS.orders, 1, second); // a partition that was empty
    await settle();
    expect(ids()).toEqual(['NEW-1', 'NEW-2']);
    expect(received.find((r) => r.value.orderId === 'NEW-1')).toMatchObject({ partition: 0, offset: '1' });
  });

  it('goes on where it was after a rebalance', async () => {
    const [old, first, second, third] = await Promise.all(['OLD', 'NEW-1', 'NEW-2', 'NEW-3'].map(order));
    broker.publish(TOPICS.orders, 1, old);
    await source.start('g', (r) => received.push(r));
    broker.publish(TOPICS.orders, 0, first);
    await settle();
    // Published while the group joins again, to a partition that has delivered and to one that has not.
    broker.publish(TOPICS.orders, 0, second);
    broker.publish(TOPICS.orders, 1, third);
    broker.rebalance();
    await settle();
    expect(ids()).toEqual(['NEW-1', 'NEW-2', 'NEW-3']);
  });

  it('does not depend on an offset commit', async () => {
    broker.failCommits = true;
    const first = await order('NEW-1');
    await source.start('g', (r) => received.push(r));
    broker.publish(TOPICS.orders, 0, first);
    await settle();
    expect(ids()).toEqual(['NEW-1']);
  });

  it('counts a record that cannot be decoded and reads on (AC-5)', async () => {
    const first = await order('NEW-1');
    await source.start('g', (r) => received.push(r));
    broker.publish(TOPICS.orders, 0, Buffer.from('not avro'));
    broker.publish(TOPICS.orders, 0, first);
    await settle();
    expect(ids()).toEqual(['NEW-1']);
    expect(source.decodeErrors).toBe(1);
  });

  it('fails when the offsets cannot be read or the group does not join, and leaves no connection open', async () => {
    broker.failOffsets = true;
    await expect(source.start('g', () => {})).rejects.toThrow('offsets not available');
    await source.stop();
    expect(broker.connected).toBe(0);

    broker.failOffsets = false;
    broker.silent = true;
    await expect(source.start('g', () => {})).rejects.toThrow('did not join within 200 ms');
    await source.stop();
    expect(broker.connected).toBe(0);
  });
});
