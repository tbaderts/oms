import { randomBytes } from 'node:crypto';
import { accountsOf, runConfig, targetsOf, type RunConfig, type RunConfigInput, type RunStatus, type RunSummary, type Snapshot, type StackFigures } from '../../shared/types.js';
import type { Clock } from '../clock.js';
import type { EventSource, Topics } from '../kafka/EventConsumer.js';
import { silentLogger, type Logger } from '../log.js';
import type { OmsClient } from '../oms/OmsClient.js';
import { LoadGenerator } from './LoadGenerator.js';
import { OrderTracker, type LiveOrders } from './OrderTracker.js';
import type { Refusal } from './Preflight.js';
import { RunStats } from './RunStats.js';
import type { RunStore, StoredRun } from './RunStore.js';
import type { FigureWindow } from './StackFigures.js';
import { toTrackerEvent } from './trackerEvents.js';

/** A live snapshot lists at most this many create errors and rejected orders (SPEC-0196). */
const LIVE_LIST_MAX = 100;
const FAILED_RUNS_KEPT = 10;

export class RunRefusedError extends Error {
  constructor(readonly refusal: Refusal) {
    super(`run refused by ${refusal.check}: ${refusal.detail}`);
  }
}

export class ActiveRunError extends Error {
  constructor(readonly runId: string) {
    super(`run ${runId} is still active`);
  }
}

export interface EngineDeps {
  clock: Clock;
  store: RunStore;
  eventSource: () => EventSource;
  /** Which of the source's topics hold orders and executions. */
  topics: Topics;
  /** Called once per target. */
  client: (baseUrl: string, timeoutMs: number) => Pick<OmsClient, 'create' | 'close'>;
  preflight: (config: RunConfig) => Promise<Refusal | null>;
  log?: Logger;
  drainPollMs?: number;
  /** Reads the stack figures of a finished run's send window; without it a run has none (SPEC-0144). */
  figures?: (window: FigureWindow) => Promise<StackFigures>;
  /** How long after the last send the figures are read, so that the last metrics are exported. */
  figuresSettleMs?: number;
}

/** A run that ended on an error. It has no samples and is gone after a restart. */
export type FailedRun = Omit<StoredRun, 'formatVersion' | 'samples'>;

interface ActiveRun {
  runId: string;
  config: RunConfig;
  status: RunStatus;
  startedAt: number;
  endedAt?: number;
  stats: RunStats;
  tracker: OrderTracker;
  generator: LoadGenerator;
  source: EventSource;
  clients: Pick<OmsClient, 'create' | 'close'>[];
  stopRequested: boolean;
  createErrors: RunSummary['createErrors'];
  sentByAccount: Map<string, number>;
  targets: NonNullable<RunSummary['targets']>;
  sendEndedAt?: number;
  executionsAtSendEnd: number;
  stack?: StackFigures;
  /** The report of a run that ended, computed once from every sample. */
  final?: RunSummary;
  done: Promise<void>;
}

/** A sortable, path-safe run id: UTC timestamp plus a random suffix. */
export function newRunId(now: number): string {
  const iso = new Date(now).toISOString().replace(/[-:]/g, '').replace('T', '-').slice(0, 15);
  return `${iso}-${randomBytes(2).toString('hex')}`;
}

/**
 * One run at a time: PREFLIGHT → RUNNING → DRAINING → COMPLETED, or STOPPED on request, or
 * REFUSED before anything is sent (design: Run lifecycle). An error on the way ends it as FAILED, and
 * the engine keeps that report itself, because it may be the store that failed (SPEC-0196). A finished run is saved at once and stays
 * the active one until its stack figures are read and saved too (SPEC-0144 D3).
 */
export class RunEngine {
  private active: ActiveRun | null = null;
  /** Newest first. */
  private failed: FailedRun[] = [];
  private readonly log: Logger;

  constructor(private readonly d: EngineDeps) {
    this.log = d.log ?? silentLogger;
  }

  /** Validates, preflights, subscribes and starts sending; resolves once sending has begun. */
  async start(input: RunConfigInput): Promise<{ runId: string }> {
    const config = runConfig.parse(input);
    if (this.active) throw new ActiveRunError(this.active.runId);
    // Reserve the slot before the first await so two concurrent starts cannot both pass.
    const placeholder = { runId: 'pending' } as ActiveRun;
    this.active = placeholder;
    try {
      const refusal = await this.d.preflight(config);
      if (refusal) throw new RunRefusedError(refusal);

      const startedAt = this.d.clock.now();
      const runId = newRunId(startedAt);
      const sessionId = `mc-${runId}`;
      const log = this.log.child({ runId });
      const source = this.d.eventSource();
      const stats = new RunStats(startedAt);
      const tracker = new OrderTracker(sessionId, this.d.clock, stats);
      try {
        await source.start(`mission-control-${runId}`, (record) => {
          const event = toTrackerEvent(record, this.d.topics);
          if (event) tracker.onEvent(event);
        });
      } catch (e) {
        await source.stop().catch(() => {});
        throw new RunRefusedError({ check: 'kafka', detail: (e as Error).message });
      }

      const targets = targetsOf(config);
      const accounts = accountsOf(config);
      const clients = targets.map((t) => this.d.client(t, config.requestTimeoutMs));
      const run: ActiveRun = {
        runId,
        config,
        status: 'RUNNING',
        startedAt,
        stats,
        tracker,
        source,
        clients,
        stopRequested: false,
        createErrors: [],
        sentByAccount: new Map(accounts.map((a) => [a, 0])),
        targets: targets.map((baseUrl) => ({ baseUrl, sent: 0, created: 0, errors: 0 })),
        executionsAtSendEnd: 0,
        done: Promise.resolve(),
        generator: undefined as unknown as LoadGenerator,
      };
      run.generator = new LoadGenerator({
        runId,
        sessionId,
        rate: config.rate,
        durationSec: config.durationSec,
        template: config.template,
        clients,
        accounts,
        clock: this.d.clock,
        events: {
          onSend: (seq, clOrdId, scheduledAt, sentAt, target, account) => {
            tracker.register(seq, clOrdId, scheduledAt, { account, target });
            tracker.markSent(clOrdId, sentAt);
            stats.recordSubmitted(sentAt);
            run.sentByAccount.set(account, (run.sentByAccount.get(account) ?? 0) + 1);
            run.targets[target].sent++;
          },
          onAck: (clOrdId, orderId, at, target) => {
            run.targets[target].created++;
            tracker.markAck(clOrdId, orderId, at);
          },
          onError: (clOrdId, error, target) => {
            run.targets[target].errors++;
            run.createErrors.push({ clOrdId, ...error });
            tracker.markError(clOrdId, error);
            log.warn('create failed', { clOrdId, status: error.status, error: error.message, target: targets[target] });
          },
          onSendingEnded: (at) => {
            run.sendEndedAt = at;
            run.executionsAtSendEnd = tracker.executionCount();
          },
        },
      });
      this.active = run;
      log.info('run started', { rate: config.rate, durationSec: config.durationSec, targets, accounts: accounts.length });
      run.done = this.drive(run, log);
      return { runId };
    } catch (e) {
      if (this.active === placeholder) this.active = null;
      throw e;
    }
  }

  stop(runId: string): boolean {
    const run = this.active;
    if (!run || run.runId !== runId || run.final) return false;
    run.stopRequested = true;
    run.generator.stop();
    return true;
  }

  activeRunId(): string | null {
    return this.active && this.active.runId !== 'pending' ? this.active.runId : null;
  }

  activeConfig(): RunConfig | null {
    return this.activeRunId() ? this.active!.config : null;
  }

  /** Samples of the active run so far (the API serves them while it runs). */
  activeSamples() {
    return this.activeRunId() ? this.active!.tracker.samples() : null;
  }

  /** The live view of the active run, or null when idle. */
  snapshot(): Snapshot | null {
    const run = this.active;
    if (!run || run.runId === 'pending') return null;
    const summary = run.final ? { ...run.final, status: run.status, stack: run.stack } : this.summary(run, true);
    return { summary, series: run.stats.series(run.endedAt ?? this.d.clock.now()) };
  }

  failedRuns(): readonly FailedRun[] {
    return this.failed;
  }

  failedRun(runId: string): FailedRun | null {
    return this.failed.find((r) => r.summary.runId === runId) ?? null;
  }

  /** Resolves when no run is active. */
  async idle(): Promise<void> {
    while (this.active) await (this.active.runId === 'pending' ? new Promise((r) => setTimeout(r, 10)) : this.active.done);
  }

  private async drive(run: ActiveRun, log: Logger): Promise<void> {
    try {
      await run.generator.run();
      if (!run.stopRequested) {
        run.status = 'DRAINING';
        const deadline = this.d.clock.now() + run.config.completionTimeoutSec * 1000;
        while (!run.stopRequested && !run.tracker.allTerminal() && this.d.clock.now() < deadline) {
          await new Promise((r) => setTimeout(r, this.d.drainPollMs ?? 100));
        }
      }
      run.endedAt = this.d.clock.now();
      run.final = { ...this.summary(run, false), status: run.stopRequested ? 'STOPPED' : 'COMPLETED' };
      const stored: StoredRun = {
        formatVersion: 1,
        config: run.config,
        summary: run.final,
        series: run.stats.series(run.endedAt),
        samples: run.tracker.samples(),
      };
      await this.d.store.save(stored);
      run.status = run.final.status; // only now: whoever sees it can rely on the stored run
      log.info('run finished', { status: run.status, sent: stored.summary.sent, created: stored.summary.created, incomplete: stored.summary.incomplete.length });
      await this.addFigures(run, stored, log);
    } catch (e) {
      log.error('run failed', { err: e });
      this.fail(run, e);
    } finally {
      await run.source.stop().catch((e) => log.warn('consumer stop failed', { err: e }));
      await Promise.all(run.clients.map((c) => c.close().catch(() => {})));
      this.active = null;
    }
  }

  /** The live report plus the orders that will now stay open. */
  private unfinished(run: ActiveRun): RunSummary {
    const live = this.summary(run, true);
    const incomplete = run.tracker.incomplete();
    return { ...live, incomplete, issues: { ...live.issues!, incomplete: incomplete.length } };
  }

  private fail(run: ActiveRun, error: unknown): void {
    run.status = 'FAILED';
    run.endedAt ??= this.d.clock.now();
    run.final = { ...(run.final ?? this.unfinished(run)), status: run.status, endedAt: run.endedAt, failure: error instanceof Error ? error.message : String(error) };
    this.failed = [{ config: run.config, summary: run.final, series: run.stats.series(run.endedAt) }, ...this.failed].slice(0, FAILED_RUNS_KEPT);
  }

  /** Waits for the last metric export, reads the stack figures and saves the run again with them. */
  private async addFigures(run: ActiveRun, stored: StoredRun, log: Logger): Promise<void> {
    if (!this.d.figures || run.sendEndedAt === undefined) return;
    try {
      const wait = run.sendEndedAt + (this.d.figuresSettleMs ?? 0) - this.d.clock.now();
      if (wait > 0) await new Promise((r) => setTimeout(r, wait));
      run.stack = await this.d.figures({ start: run.startedAt, end: run.sendEndedAt });
      await this.d.store.save({ ...stored, summary: { ...stored.summary, stack: run.stack } });
    } catch (e) {
      log.warn('stack figures not stored', { err: e });
    }
  }

  /**
   * A live summary reads running counters, so that a snapshot never holds up the sending; the final
   * one is computed exactly from every sample (SPEC-0196).
   */
  private summary(run: ActiveRun, live: boolean): RunSummary {
    const g = run.generator.result(live);
    const createErrors = (live ? run.createErrors.slice(0, LIVE_LIST_MAX) : [...run.createErrors]).sort((a, b) => seqOf(a.clOrdId) - seqOf(b.clOrdId));
    const orders = live ? run.tracker.live(LIVE_LIST_MAX) : exactOrders(run.tracker);
    // While the run is live every open order is simply in flight; only a finished run has incomplete orders.
    const incomplete = live ? [] : run.tracker.incomplete();
    return {
      runId: run.runId,
      label: run.config.label,
      status: run.status,
      startedAt: run.startedAt,
      endedAt: run.endedAt,
      targetRate: g.targetRate,
      achievedRate: g.achievedRate,
      p99LatenessMs: g.p99LatenessMs,
      generatorLimited: g.generatorLimited,
      scheduled: g.scheduled,
      sent: g.sent,
      created: run.targets.reduce((n, t) => n + t.created, 0),
      createErrors,
      rejected: orders.rejected,
      incomplete,
      issues: { createErrors: run.createErrors.length, rejected: orders.rejectedCount, incomplete: incomplete.length },
      stateCounts: orders.stateCounts,
      decodeErrors: run.source.decodeErrors,
      figures: live ? run.stats.liveFigureStats() : run.stats.figureStats(),
      deltas: orders.deltas,
      sendEndedAt: run.sendEndedAt,
      executions: run.tracker.executionCount(),
      achievedExecutionRate:
        run.sendEndedAt !== undefined && run.sendEndedAt > run.startedAt
          ? Math.round((run.executionsAtSendEnd / (run.sendEndedAt - run.startedAt)) * 1000 * 1000) / 1000
          : null,
      accounts: [...run.sentByAccount].map(([account, sent]) => ({ account, sent })),
      targets: run.targets.map((t) => ({ ...t })),
      stack: run.stack,
    };
  }
}

function exactOrders(tracker: OrderTracker): LiveOrders {
  const rejected = tracker.rejected();
  return { stateCounts: tracker.stateCounts(), rejected, rejectedCount: rejected.length, deltas: tracker.deltaStats() };
}

function seqOf(clOrdId: string): number {
  return Number(clOrdId.slice(clOrdId.lastIndexOf('-') + 1));
}
