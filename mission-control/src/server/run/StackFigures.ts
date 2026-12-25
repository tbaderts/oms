import type { StackFigures } from '../../shared/types.js';

export interface FigureWindow {
  /** Epoch ms. */
  start: number;
  end: number;
}

export interface FigureOptions {
  /** The database whose commits are counted (MC_DB_NAME). */
  dbName?: string;
  /** The consumer group of the command topic (MC_COMMAND_GROUP). */
  commandGroup?: string;
  timeoutMs?: number;
}

export const DEFAULT_DB_NAME = 'postgres';
export const DEFAULT_COMMAND_GROUP = 'orders-group';

type Vector = { metric: Record<string, string>; value: [number, string] }[];

/**
 * The stack's figures over a run's send window: instant queries to Mimir at the window's end, with its
 * length as range (SPEC-0144). A figure without a value is null, never 0.
 */
export async function stackFigures(mimirUrl: string, window: FigureWindow, opts: FigureOptions = {}): Promise<StackFigures> {
  const w = `${Math.max(1, Math.round((window.end - window.start) / 1000))}s`;
  const query = (promql: string) => instant(mimirUrl, promql, window.end / 1000, opts.timeoutMs ?? 10_000);
  const oms = 'service_name="oms-core"';
  const published = `rate(oms_outbox_publish_count{${oms}}[${w}])`;
  const lock = (q: number) => `histogram_quantile(${q}, sum by (le) (rate(oms_limits_account_lock_bucket{${oms}}[${w}])))`;
  const dwell = (q: number) => `histogram_quantile(${q}, sum by (le, topic) (rate(oms_outbox_dwell_bucket{${oms}}[${w}])))`;

  const [publish, publishByTopic, commits, lock50, lock99, dwell50, dwell99, applied, lag] = await Promise.all([
    query(`sum(${published})`),
    query(`sum by (topic) (${published})`),
    query(`sum(rate(pg_stat_database_xact_commit{service_name="postgres",datname="${opts.dbName ?? DEFAULT_DB_NAME}"}[${w}]))`),
    query(lock(0.5)),
    query(lock(0.99)),
    query(dwell(0.5)),
    query(dwell(0.99)),
    query(`sum(rate(oms_execution_processor_process_count{${oms},error="none"}[${w}]))`),
    query(`max_over_time(sum(kafka_consumergroup_lag{consumergroup="${opts.commandGroup ?? DEFAULT_COMMAND_GROUP}"})[${w}:15s])`),
  ]);

  const p50 = byTopic(dwell50);
  const p99 = byTopic(dwell99);
  const topics = [...new Set([...Object.keys(p50 ?? {}), ...Object.keys(p99 ?? {})])];
  return {
    relayPublishRate: single(publish),
    relayPublishRateByTopic: byTopic(publishByTopic),
    dbCommitRate: single(commits),
    accountLockMs: { p50: single(lock50), p99: single(lock99) },
    outboxDwellMs: topics.length ? Object.fromEntries(topics.map((t) => [t, { p50: p50?.[t] ?? null, p99: p99?.[t] ?? null }])) : null,
    executionsAppliedRate: single(applied),
    commandLagMax: single(lag),
  };
}

/** The query's vector, or empty when it failed. */
async function instant(mimirUrl: string, promql: string, at: number, timeoutMs: number): Promise<Vector> {
  try {
    const res = await fetch(`${mimirUrl}/api/v1/query?${new URLSearchParams({ query: promql, time: String(at) })}`, { signal: AbortSignal.timeout(timeoutMs) });
    const body = (await res.json()) as { data?: { result?: unknown } };
    return res.ok && Array.isArray(body.data?.result) ? (body.data.result as Vector) : [];
  } catch {
    return [];
  }
}

function number(v: Vector[number] | undefined): number | null {
  const n = v ? Number(v.value[1]) : NaN;
  return Number.isFinite(n) ? n : null;
}

const single = (v: Vector) => number(v[0]);

function byTopic(v: Vector): Record<string, number> | null {
  const rows = v.map((r) => [r.metric.topic ?? '', number(r)] as const).filter((r): r is readonly [string, number] => r[1] !== null);
  return rows.length ? Object.fromEntries(rows) : null;
}
