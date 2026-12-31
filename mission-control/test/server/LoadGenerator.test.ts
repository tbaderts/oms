import { LoadGenerator, type GeneratorEvents } from '../../src/server/run/LoadGenerator';
import { OmsClient } from '../../src/server/oms/OmsClient';
import { systemClock } from '../../src/server/clock';
import { orderTemplate } from '../../src/shared/types';
import { FakeClock } from '../support/FakeClock';
import { json, stubHttp, type StubServer } from '../support/stubHttp';

function recorder() {
  const sends: { seq: number; clOrdId: string; scheduledAt: number; sentAt: number; target: number; account: string }[] = [];
  const acks: { clOrdId: string; orderId: string }[] = [];
  const errors: { clOrdId: string; status: number | null }[] = [];
  const events: GeneratorEvents = {
    onSend: (seq, clOrdId, scheduledAt, sentAt, target, account) => sends.push({ seq, clOrdId, scheduledAt, sentAt, target, account }),
    onAck: (clOrdId, orderId) => acks.push({ clOrdId, orderId }),
    onError: (clOrdId, e) => errors.push({ clOrdId, status: e.status }),
  };
  return { sends, acks, errors, events };
}

describe('LoadGenerator (AC-1)', () => {
  let stub: StubServer;
  afterEach(async () => stub?.close());

  it('sends rate×duration requests on schedule despite slow responses', async () => {
    let n = 0;
    stub = await stubHttp(async (_req, res) => {
      const id = `O${++n}`;
      await new Promise((r) => setTimeout(r, 1000));
      json(res, 201, { id });
    });
    const rec = recorder();
    const template = orderTemplate.parse({ symbol: 'MSFT' });
    const gen = new LoadGenerator({
      runId: 'r1',
      sessionId: 'mc-r1',
      rate: 50,
      durationSec: 2,
      template,
      clients: [new OmsClient(stub.url, { timeoutMs: 5000 })],
      accounts: [template.account],
      clock: systemClock,
      events: rec.events,
    });
    await gen.run();
    const result = gen.result();

    expect(stub.requests.length).toBeGreaterThanOrEqual(99);
    expect(stub.requests.length).toBeLessThanOrEqual(101);
    expect(stub.requests.every((r) => r.method === 'POST' && r.url === '/api/command/execute')).toBe(true);
    const bodies = stub.requests.map((r) => JSON.parse(r.body));
    expect(new Set(bodies.map((b) => b.order.clOrdId)).size).toBe(stub.requests.length);
    expect(bodies[0]).toMatchObject({ type: 'OrderCreateCmd', apiVersion: '1.0.0', order: { ...template, sessionId: 'mc-r1', clOrdId: expect.stringMatching(/^r1-\d+$/) } });
    expect(bodies[0].order.price).toBeUndefined();

    const lateness = rec.sends.map((s) => s.sentAt - s.scheduledAt);
    expect(Math.max(...lateness)).toBeLessThanOrEqual(50);
    expect(rec.acks).toHaveLength(stub.requests.length);
    expect(result.targetRate).toBe(50);
    expect(result.achievedRate!).toBeGreaterThan(47.5);
    expect(result.generatorLimited).toBe(false);
  }, 15_000);

  it('flags generator-limited below 95 percent', async () => {
    stub = await stubHttp((_req, res) => json(res, 201, { id: 'O' }));
    const client = new OmsClient(stub.url, { timeoutMs: 5000 });
    const template = orderTemplate.parse({});

    // On schedule: one tick every 100 ms delivers each order exactly on time.
    const onTime = new FakeClock(0);
    const g1 = new LoadGenerator({ runId: 'a', sessionId: 'mc-a', rate: 10, durationSec: 1, template, clients: [client], accounts: [template.account], clock: onTime, events: recorder().events, manualTicks: true });
    g1.begin();
    for (let i = 0; i < 10; i++) {
      g1.tick();
      onTime.advance(100);
    }
    await g1.settled();
    expect(g1.result()).toMatchObject({ achievedRate: 10, generatorLimited: false, sent: 10 });

    // Stalled: the generator only gets to run after 1 s, then sends everything late.
    const stalled = new FakeClock(0);
    const g2 = new LoadGenerator({ runId: 'b', sessionId: 'mc-b', rate: 10, durationSec: 1, template, clients: [client], accounts: [template.account], clock: stalled, events: recorder().events, manualTicks: true });
    g2.begin();
    stalled.advance(1000);
    g2.tick();
    await g2.settled();
    const r2 = g2.result();
    expect(r2.sent).toBe(10);
    expect(r2.achievedRate!).toBeLessThan(9.5);
    expect(r2.generatorLimited).toBe(true);

    // The live result comes from counters (SPEC-0196 AC-1): same counts, p99 lateness at most 2 % higher.
    const live = g2.result(true);
    expect(live).toEqual({ ...r2, p99LatenessMs: expect.any(Number) });
    expect(live.p99LatenessMs!).toBeGreaterThanOrEqual(r2.p99LatenessMs!);
    expect(live.p99LatenessMs!).toBeLessThanOrEqual(r2.p99LatenessMs! * 1.02);
  });

  it('gives the live and the final result the same generator-limited flag (SPEC-0196 AC-1)', async () => {
    const clock = new FakeClock(0);
    const client = { create: async () => ({ ok: true as const, orderId: 'O' }) };
    const gen = new LoadGenerator({ runId: 'l', sessionId: 'mc-l', rate: 10, durationSec: 20, template: orderTemplate.parse({}), clients: [client], accounts: ['A'], clock, events: recorder().events, manualTicks: true });
    gen.begin();
    // The p99 lateness is 49.9 ms, just inside the limit; its approximation is above 50 ms.
    for (let i = 0; i < 200; i++) {
      clock.t = i * 100 + (i === 199 ? 60 : 49.9);
      gen.tick();
    }
    await gen.settled();
    expect(gen.result(true).p99LatenessMs!).toBeGreaterThan(50);
    expect(gen.result(false)).toMatchObject({ p99LatenessMs: expect.closeTo(49.9, 5), generatorLimited: false });
    expect(gen.result(true).generatorLimited).toBe(false);
  });

  it('reports create errors and timeouts through onError', async () => {
    let n = 0;
    stub = await stubHttp(async (_req, res) => {
      n++;
      if (n === 1) return json(res, 400, { title: 'Bad Request', detail: 'orderQty' });
      if (n === 2) return json(res, 503, { title: 'Unavailable' });
      if (n === 3) return void (await new Promise((r) => setTimeout(r, 1500)), json(res, 201, { id: 'late' }));
      json(res, 201, { id: `O${n}` });
    });
    const rec = recorder();
    const gen = new LoadGenerator({
      runId: 'e',
      sessionId: 'mc-e',
      rate: 20,
      durationSec: 1,
      template: orderTemplate.parse({}),
      clients: [new OmsClient(stub.url, { timeoutMs: 300 })],
      accounts: ['mc-account'],
      clock: systemClock,
      events: rec.events,
    });
    await gen.run();
    expect(rec.errors.map((e) => e.status)).toEqual([400, 503, null]);
    expect(rec.acks).toHaveLength(17);
  }, 10_000);

  /** Sends `total` orders at once through stand-in clients and returns what each client was sent. */
  async function spread(total: number, targets: number, accounts: string[]) {
    const sent: { target: number; account: string }[] = [];
    const clients = Array.from({ length: targets }, (_, target) => ({
      create: async (cmd: { order: Record<string, unknown> }) => {
        sent.push({ target, account: String(cmd.order.account) });
        return { ok: true as const, orderId: `O${sent.length}` };
      },
    }));
    const clock = new FakeClock(0);
    const rec = recorder();
    const gen = new LoadGenerator({ runId: 's', sessionId: 'mc-s', rate: 100, durationSec: total / 100, template: orderTemplate.parse({}), clients, accounts, clock, events: rec.events, manualTicks: true });
    gen.begin();
    clock.advance(total * 10);
    gen.tick();
    await gen.settled();
    return { sent, sends: rec.sends };
  }

  it('spreads 1,000 orders over 50 accounts (SPEC-0144 AC-1)', async () => {
    const accounts = Array.from({ length: 50 }, (_, i) => `A${i}`);
    const { sent, sends } = await spread(1000, 1, accounts);
    for (const a of accounts) expect(sent.filter((s) => s.account === a), a).toHaveLength(20);
    expect(sends.map((s) => s.account)).toEqual(sent.map((s) => s.account));

    // With two targets every account still gets 20 orders, 10 through each target.
    const two = await spread(1000, 2, accounts);
    for (const a of accounts) for (const t of [0, 1]) expect(two.sent.filter((s) => s.account === a && s.target === t), `${a} on ${t}`).toHaveLength(10);
  });

  it('sends to two targets in turn (SPEC-0144 AC-2)', async () => {
    const { sent, sends } = await spread(100, 2, ['A']);
    expect(sent.map((s) => s.target)).toEqual(Array.from({ length: 100 }, (_, i) => i % 2));
    expect(sends.map((s) => s.target)).toEqual(sent.map((s) => s.target));
  });
});
