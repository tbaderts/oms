import { mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { RunEngine, RunRefusedError, ActiveRunError, type EngineDeps } from '../../src/server/run/RunEngine';
import { RunStore } from '../../src/server/run/RunStore';
import { OmsClient } from '../../src/server/oms/OmsClient';
import { systemClock } from '../../src/server/clock';
import { SchemaRegistry } from '@kafkajs/confluent-schema-registry';
import { KafkaEventSource, type EventSource } from '../../src/server/kafka/EventConsumer';
import { FakeBroker } from '../support/FakeBroker';
import { fullRecord, stubRegistry } from '../support/stubRegistry';
import type { StackFigures } from '../../src/shared/types';
import { InMemoryEventSource, TOPICS, execEvent, orderEvent } from '../support/InMemoryEventSource';
import { json, stubHttp, type StubServer } from '../support/stubHttp';

/** A venue + OMS stand-in: answers creates per seq and plays the resulting Kafka events. */
async function scriptedOms(source: InMemoryEventSource) {
  let n = 0;
  return stubHttp(async (req, res) => {
    const { order } = JSON.parse(req.body);
    const seq = Number(String(order.clOrdId).split('-').pop());
    const { sessionId, clOrdId } = order;
    if (seq === 1) return json(res, 400, { title: 'Bad Request', detail: 'orderQty must be positive' });
    if (seq === 2) return json(res, 503, { title: 'Service Unavailable' });
    if (seq === 3) {
      await new Promise((r) => setTimeout(r, 2000));
      return json(res, 201, { id: 'TOO-LATE' });
    }
    const id = `O${++n}`;
    const ev = (e: Parameters<InMemoryEventSource['push']>[0]) => setTimeout(() => source.push(e), 20);
    ev(orderEvent(sessionId, clOrdId, id, 1, 'UNACK'));
    if (seq === 4) {
      ev(orderEvent(sessionId, clOrdId, id, 2, 'REJ', 'Unknown symbol ZZZ'));
    } else if (seq === 5) {
      ev(orderEvent(sessionId, clOrdId, id, 2, 'LIVE')); // never fills
    } else {
      ev(orderEvent(sessionId, clOrdId, id, 2, 'LIVE'));
      ev(execEvent(sessionId, clOrdId, id, `${id}-F1`, 3));
      ev(orderEvent(sessionId, clOrdId, id, 3, 'FILLED'));
    }
    json(res, 201, { id });
  });
}

describe('RunEngine (AC-5, AC-6, AC-7)', () => {
  let dir: string;
  let oms: StubServer;
  beforeEach(() => (dir = mkdtempSync(join(tmpdir(), 'mc-engine-'))));
  afterEach(async () => {
    await oms?.close();
    rmSync(dir, { recursive: true, force: true });
  });

  function engine(source: EventSource, preflight = async () => null as { check: string; detail: string } | null, over: Partial<EngineDeps> = {}) {
    return new RunEngine({
      clock: systemClock,
      store: new RunStore(dir),
      topics: TOPICS,
      eventSource: () => source,
      client: (url, timeoutMs) => new OmsClient(url, { timeoutMs }),
      preflight,
      ...over,
    });
  }

  /** An instance that creates every order and fills it with two executions. */
  async function fillingOms(source: InMemoryEventSource, name: string) {
    let n = 0;
    return stubHttp((req, res) => {
      const { sessionId, clOrdId } = JSON.parse(req.body).order;
      const id = `${name}${++n}`;
      setTimeout(() => {
        source.push(execEvent(sessionId, clOrdId, id, `${id}-F1`, 2));
        source.push(execEvent(sessionId, clOrdId, id, `${id}-F2`, 3));
        source.push(orderEvent(sessionId, clOrdId, id, 3, 'FILLED'));
      }, 5);
      json(res, 201, { id });
    });
  }

  const FIGURES: StackFigures = {
    relayPublishRate: 12.5,
    relayPublishRateByTopic: { oms_orders: 12.5 },
    dbCommitRate: null,
    accountLockMs: { p50: 1, p99: 4 },
    outboxDwellMs: null,
    executionsAppliedRate: 20,
    commandLagMax: 0,
  };

  it('a run survives a lost broker connection (SPEC-0202 AC-8)', async () => {
    const registry = await stubRegistry();
    const encoder = new SchemaRegistry({ host: registry.url });
    const broker = new FakeBroker({ [TOPICS.orders]: 3, [TOPICS.executions]: 1 });
    let n = 0;
    oms = await stubHttp(async (req, res) => {
      const { sessionId, clOrdId } = JSON.parse(req.body).order;
      const id = `O${++n}`;
      const partition = n % 3;
      for (const [i, state] of ['UNACK', 'LIVE', 'FILLED'].entries()) {
        const message = await encoder.encode(registry.ids.OrderMessage, fullRecord('OrderMessage', { sessionId, clOrdId, orderId: id, version: i + 1, state }));
        broker.publish(TOPICS.orders, partition, message);
      }
      json(res, 201, { id });
    });
    try {
      const source = new KafkaEventSource({ brokers: [], registryUrl: registry.url, topics: Object.values(TOPICS), kafka: broker.kafka() });
      const eng = engine(source);
      const { runId } = await eng.start({ omsBaseUrl: oms.url, rate: 20, durationSec: 1, completionTimeoutSec: 5 });
      setTimeout(() => broker.lose(), 300);
      setTimeout(() => broker.restore(), 1_500); // after the last order was sent
      await eng.idle();

      const { summary } = (await new RunStore(dir).get(runId))!;
      expect(summary).toMatchObject({ status: 'COMPLETED', sent: 20, created: 20, incomplete: [], stateCounts: { FILLED: 20 } });
      expect(summary.endedAt! - summary.startedAt).toBeGreaterThanOrEqual(1_400);
    } finally {
      await registry.close();
    }
  }, 15_000);

  it('counts create errors, venue rejects and incomplete orders and continues', async () => {
    const source = new InMemoryEventSource();
    oms = await scriptedOms(source);
    const eng = engine(source);
    const { runId } = await eng.start({ omsBaseUrl: oms.url, rate: 10, durationSec: 1, requestTimeoutMs: 1000, completionTimeoutSec: 1 });
    expect(eng.snapshot()?.summary.status).toMatch(/RUNNING|DRAINING/);
    await eng.idle();

    const run = (await new RunStore(dir).get(runId))!;
    const s = run.summary;
    expect(s.status).toBe('COMPLETED');
    expect(s.sent).toBe(10);
    expect(s.created).toBe(7);
    expect(s.createErrors.map((e) => [e.clOrdId, e.status])).toEqual([
      [`${runId}-1`, 400],
      [`${runId}-2`, 503],
      [`${runId}-3`, null],
    ]);
    expect(s.createErrors[0].body).toContain('orderQty must be positive');
    expect(s.createErrors[2].message).toMatch(/timeout/);
    expect(s.rejected).toEqual([{ clOrdId: `${runId}-4`, orderId: expect.any(String), reason: 'Unknown symbol ZZZ' }]);
    expect(s.incomplete).toEqual([{ clOrdId: `${runId}-5`, orderId: expect.any(String), lastState: 'LIVE' }]);
    expect(s.stateCounts).toEqual({ FILLED: 5, REJ: 1, LIVE: 1 });
    // Errored orders contribute to no figure; the reject and the open order not to toFilled.
    expect(s.figures.toOmsAck.count).toBe(7);
    expect(s.figures.toMarket.count).toBe(7);
    expect(s.figures.toLive.count).toBe(6);
    expect(s.figures.toFilled.count).toBe(5);
    for (const seq of [1, 2, 3]) expect(run.samples[seq].figures).toEqual({});
    expect(source.started).toEqual([`mission-control-${runId}`]);
    expect(source.stopped).toBe(1);
  }, 15_000);

  it('cuts long lists while the run is live and reports them in full at the end (SPEC-0196 AC-1)', async () => {
    const source = new InMemoryEventSource();
    let release!: () => void;
    const held = new Promise<void>((r) => (release = r));
    oms = await stubHttp(async (req, res) => {
      if (JSON.parse(req.body).order.clOrdId.endsWith('-199')) await held; // keeps the run active
      json(res, 503, { title: 'Service Unavailable' });
    });
    const eng = engine(source);
    const { runId } = await eng.start({ omsBaseUrl: oms.url, rate: 200, durationSec: 1, requestTimeoutMs: 10_000 });
    let live = eng.snapshot()!.summary;
    while (live.issues!.createErrors < 199) {
      await new Promise((r) => setTimeout(r, 20));
      live = eng.snapshot()!.summary;
    }
    expect(live.status).toBe('RUNNING');
    expect(live.createErrors).toHaveLength(100);
    release();
    await eng.idle();
    const { summary } = (await new RunStore(dir).get(runId))!;
    expect(summary.createErrors).toHaveLength(200);
    expect(summary.issues).toEqual({ createErrors: 200, rejected: 0, incomplete: 0 });
  }, 15_000);

  it('reports a run that cannot be stored as FAILED (SPEC-0196 AC-3)', async () => {
    const source = new InMemoryEventSource();
    oms = await fillingOms(source, 'A');
    writeFileSync(join(dir, 'file'), ''); // a file where the run folders should be
    const eng = engine(source, undefined, { store: new RunStore(join(dir, 'file')) });
    const { runId } = await eng.start({ omsBaseUrl: oms.url, rate: 10, durationSec: 1 });
    await eng.idle();

    expect(eng.activeRunId()).toBeNull();
    const failed = eng.failedRun(runId)!;
    expect(failed.summary).toMatchObject({ runId, status: 'FAILED', failure: expect.stringMatching(/ENOTDIR|EEXIST/), sent: 10, created: 10, endedAt: expect.any(Number) });
    expect(failed.config.rate).toBe(10);
    expect(failed.series.length).toBeGreaterThan(0);
    expect(source.stopped).toBe(1);
    expect(eng.stop(runId)).toBe(false);

    // The slot is free. Only the last 10 failed runs are kept.
    for (let i = 0; i < 10; i++) {
      await eng.start({ omsBaseUrl: oms.url, rate: 200, durationSec: 1 });
      eng.stop(eng.activeRunId()!);
      await eng.idle();
    }
    expect(eng.failedRuns()).toHaveLength(10);
    expect(eng.failedRun(runId)).toBeNull();
  }, 15_000);

  it('shows a run as ended only once it is stored (SPEC-0196 AC-3)', async () => {
    const source = new InMemoryEventSource();
    oms = await fillingOms(source, 'A');
    let saving = false;
    let failSave!: (e: Error) => void;
    const save = () => ((saving = true), new Promise<void>((_, reject) => (failSave = reject)));
    const eng = engine(source, undefined, { store: { save } as unknown as RunStore });
    const { runId } = await eng.start({ omsBaseUrl: oms.url, rate: 10, durationSec: 1 });
    while (!saving) await new Promise((r) => setTimeout(r, 10));
    expect(eng.snapshot()!.summary.status).toBe('DRAINING');
    failSave(new Error('disk'));
    await eng.idle();
    expect(eng.failedRun(runId)!.summary).toMatchObject({ status: 'FAILED', failure: 'disk', created: 10 });
  }, 15_000);

  it('lists the open orders of a run that fails before its end (SPEC-0196 AC-3)', async () => {
    const broken = () => {
      throw new Error('broken client');
    };
    const eng = engine(new InMemoryEventSource(), undefined, { client: () => ({ create: broken, close: async () => {} }) });
    const { runId } = await eng.start({ rate: 10, durationSec: 1 });
    await eng.idle();
    expect(eng.failedRun(runId)!.summary).toMatchObject({
      status: 'FAILED',
      failure: 'broken client',
      incomplete: [{ clOrdId: `${runId}-0` }],
      issues: { createErrors: 0, rejected: 0, incomplete: 1 },
    });
  });

  it('refuses a run whose preflight fails and sends nothing', async () => {
    const source = new InMemoryEventSource();
    oms = await scriptedOms(source);
    const eng = engine(source, async () => ({ check: 'schema-registry', detail: 'connect ECONNREFUSED' }));
    await expect(eng.start({ omsBaseUrl: oms.url, rate: 10, durationSec: 1 })).rejects.toMatchObject({ refusal: { check: 'schema-registry' } });
    expect(oms.requests).toHaveLength(0);
    expect(source.started).toEqual([]);
    expect(eng.snapshot()).toBeNull();
  });

  it('refuses a run when the consumer group cannot join', async () => {
    const source = new InMemoryEventSource(true);
    oms = await scriptedOms(source);
    const err = await engine(source).start({ omsBaseUrl: oms.url, rate: 10, durationSec: 1 }).catch((e) => e);
    expect(err).toBeInstanceOf(RunRefusedError);
    expect(err.refusal.check).toBe('kafka');
    expect(oms.requests).toHaveLength(0);
  });

  it('allows one active run at a time and stops on request', async () => {
    const source = new InMemoryEventSource();
    oms = await scriptedOms(source);
    const eng = engine(source);
    const { runId } = await eng.start({ omsBaseUrl: oms.url, rate: 20, durationSec: 30, completionTimeoutSec: 1 });
    await expect(eng.start({ omsBaseUrl: oms.url, rate: 1, durationSec: 1 })).rejects.toBeInstanceOf(ActiveRunError);
    await new Promise((r) => setTimeout(r, 300));
    expect(eng.stop(runId)).toBe(true);
    await eng.idle();
    const run = (await new RunStore(dir).get(runId))!;
    expect(run.summary.status).toBe('STOPPED');
    expect(run.summary.sent).toBeLessThan(600);
    expect(eng.stop(runId)).toBe(false);
  }, 15_000);

  it('reports sends per account (SPEC-0144 AC-1)', async () => {
    const source = new InMemoryEventSource();
    oms = await fillingOms(source, 'A');
    const eng = engine(source);
    const { runId } = await eng.start({ omsBaseUrl: oms.url, rate: 20, durationSec: 1, accounts: ['A1', 'A2', 'A3', 'A4'] });
    await eng.idle();
    const run = (await new RunStore(dir).get(runId))!;
    expect(run.summary.accounts).toEqual(['A1', 'A2', 'A3', 'A4'].map((account) => ({ account, sent: 5 })));
    expect(oms.requests.map((r) => JSON.parse(r.body).order.account).slice(0, 5)).toEqual(['A1', 'A2', 'A3', 'A4', 'A1']);
    expect(run.samples[1]).toMatchObject({ account: 'A2', target: 0 });
    expect(run.summary.executions).toBe(40);
    expect(run.summary.sendEndedAt!).toBeGreaterThan(run.summary.startedAt);
    // The fills of the last orders arrive after sending ended, so the rate is at most the two fills per order.
    expect(run.summary.achievedExecutionRate!).toBeGreaterThan(20);
    expect(run.summary.achievedExecutionRate!).toBeLessThanOrEqual(45);
  }, 15_000);

  it('reports sends per target (SPEC-0144 AC-2)', async () => {
    const source = new InMemoryEventSource();
    oms = await fillingOms(source, 'A');
    const failing = await stubHttp((_req, res) => json(res, 503, { title: 'Service Unavailable' }));
    const closed: string[] = [];
    const eng = engine(source, undefined, {
      client: (url, timeoutMs) => {
        const c = new OmsClient(url, { timeoutMs });
        return { create: (cmd) => c.create(cmd), close: async () => (closed.push(url), c.close()) };
      },
    });
    try {
      const { runId } = await eng.start({ targets: [oms.url, failing.url], rate: 20, durationSec: 1 });
      await eng.idle();
      const run = (await new RunStore(dir).get(runId))!;
      expect(run.summary.targets).toEqual([
        { baseUrl: oms.url, sent: 10, created: 10, errors: 0 },
        { baseUrl: failing.url, sent: 10, created: 0, errors: 10 },
      ]);
      expect(closed).toEqual([oms.url, failing.url]);
    } finally {
      await failing.close();
    }
  }, 15_000);

  it('stores the stack figures with the run (SPEC-0144 AC-3)', async () => {
    const source = new InMemoryEventSource();
    oms = await fillingOms(source, 'A');
    let release!: () => void;
    const held = new Promise<void>((r) => (release = r));
    const windows: { start: number; end: number }[] = [];
    const eng = engine(source, undefined, {
      figures: async (w) => {
        windows.push(w);
        await held;
        return FIGURES;
      },
      figuresSettleMs: 0,
    });
    const { runId } = await eng.start({ omsBaseUrl: oms.url, rate: 20, durationSec: 1 });
    while (!windows.length) await new Promise((r) => setTimeout(r, 20));

    // The finished run is stored at once, and stays active until its figures are read.
    const store = new RunStore(dir);
    const before = (await store.get(runId))!;
    expect(before.summary.status).toBe('COMPLETED');
    expect(before.summary.stack).toBeUndefined();
    await expect(eng.start({ omsBaseUrl: oms.url, rate: 1, durationSec: 1 })).rejects.toBeInstanceOf(ActiveRunError);

    release();
    await eng.idle();
    const run = (await store.get(runId))!;
    expect(run.summary.stack).toEqual(FIGURES);
    expect(windows).toEqual([{ start: run.summary.startedAt, end: run.summary.sendEndedAt }]);
  }, 15_000);

  it('keeps the finished run when the stack figures cannot be read', async () => {
    const source = new InMemoryEventSource();
    oms = await fillingOms(source, 'A');
    const eng = engine(source, undefined, { figures: async () => Promise.reject(new Error('mimir')), figuresSettleMs: 0 });
    const { runId } = await eng.start({ omsBaseUrl: oms.url, rate: 10, durationSec: 1 });
    await eng.idle();
    expect((await new RunStore(dir).get(runId))!.summary).toMatchObject({ status: 'COMPLETED', created: 10 });
  }, 15_000);
});
