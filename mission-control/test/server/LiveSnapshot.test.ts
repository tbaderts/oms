import { RunEngine } from '../../src/server/run/RunEngine';
import type { RunStats } from '../../src/server/run/RunStats';
import type { TrackerEvent } from '../../src/shared/types';
import { FakeClock } from '../support/FakeClock';
import { InMemoryEventSource, TOPICS, execEvent, orderEvent } from '../support/InMemoryEventSource';

const RATE = 200;
const DURATION_SEC = 600;
const TOTAL = RATE * DURATION_SEC;
const HELD = 100;

describe('Live snapshot (SPEC-0196 AC-1)', () => {
  it('takes under 20 ms with 120,000 orders', async () => {
    const clock = new FakeClock();
    const source = new InMemoryEventSource();
    const created: { sessionId: string; clOrdId: string; id: string }[] = [];
    let release!: () => void;
    const open = new Promise<void>((r) => (release = r));
    const create = async (cmd: { order: Record<string, unknown> }) => {
      const id = `O${created.length}`;
      created.push({ sessionId: String(cmd.order.sessionId), clOrdId: String(cmd.order.clOrdId), id });
      if (created.length === TOTAL) await open; // the last answer is missing, so the run stays active
      return { ok: true as const, orderId: id };
    };
    const engine = new RunEngine({
      clock,
      store: { save: async () => {} } as never,
      topics: TOPICS,
      eventSource: () => source,
      client: () => ({ create, close: async () => {} }) as never,
      preflight: async () => null,
      drainPollMs: 1,
    });
    const startAt = clock.now();
    const { runId } = await engine.start({ rate: RATE, durationSec: DURATION_SEC, completionTimeoutSec: 1 });

    const play = (o: (typeof created)[number], i: number, held: boolean) => {
      const times = { orderReceivedTime: 1_000_000, ackTime: 1_000_000 + (i % 997) * 13, marketSendTime: 1_020_000 + (i % 991) * 31, marketAckTime: 1_060_000 + (i % 983) * 41 };
      const order = (version: number, state: string) => ({ ...orderEvent(o.sessionId, o.clOrdId, o.id, version, state), ...times }) as TrackerEvent;
      source.push(order(1, 'UNACK'));
      source.push(order(2, i % 50 === 7 ? 'REJ' : 'LIVE'));
      if (held || i % 50 === 7) return;
      source.push(execEvent(o.sessionId, o.clOrdId, o.id, 'F1', 3));
      source.push(order(3, 'FILLED'));
    };
    let played = 0;
    for (let second = 1; second <= DURATION_SEC; second++) {
      clock.t = startAt + second * 1000;
      const due = Math.min(TOTAL, second * RATE + 1);
      while (created.length < due) await new Promise((r) => setImmediate(r));
      for (; played < due - 1; played++) {
        clock.t = startAt + second * 1000 + (played % 200) * 4;
        play(created[played], played, played >= TOTAL - HELD);
      }
    }

    const held = created.slice(-HELD, -1);
    // Nobody has watched the run so far: the first snapshot must not make up for all its seconds.
    expect((engine as unknown as { active: { stats: RunStats } }).active.stats.unfinishedSeconds()).toBeLessThanOrEqual(2);
    const medianOf7 = () => {
      const ms: number[] = [];
      for (let n = 0; n < 7; n++) {
        // A value for the current second before each snapshot, as in a real run.
        const o = held.pop()!;
        source.push(execEvent(o.sessionId, o.clOrdId, o.id, 'F1', 3));
        const t0 = performance.now();
        const snapshot = engine.snapshot()!;
        JSON.stringify(snapshot);
        ms.push(performance.now() - t0);
        expect(snapshot.summary).toMatchObject({ runId, status: 'RUNNING', sent: TOTAL });
      }
      return ms.sort((a, b) => a - b)[3];
    };
    // About 3 ms on an idle laptop, and 900 ms before SPEC-0196. Another program that takes the CPU can
    // slow down one round of 7, not the code, so a slow round is measured again.
    const medians = [medianOf7()];
    while (medians.at(-1)! >= 20 && medians.length < 5) {
      await new Promise((r) => setTimeout(r, 500));
      medians.push(medianOf7());
    }
    expect(medians.at(-1), `medians of 7 in ms: ${medians.map((m) => m.toFixed(1)).join(', ')}`).toBeLessThan(20);

    const { summary, series } = engine.snapshot()!;
    expect(summary.figures.toMarket.count).toBeGreaterThan(TOTAL - 10);
    expect(series.length).toBeGreaterThanOrEqual(DURATION_SEC);
    // The long lists are cut in a live snapshot; their full numbers are always there.
    expect(summary.rejected).toHaveLength(100);
    expect(summary.issues).toEqual({ createErrors: 0, rejected: TOTAL / 50, incomplete: 0 });

    engine.stop(runId);
    release();
    await engine.idle();
  }, 60_000);
});
