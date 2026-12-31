import { z } from 'zod';

/** Order states published by oms-core (`State.avsc`). */
export const ORDER_STATES = ['NEW', 'UNACK', 'LIVE', 'FILLED', 'CXL', 'REJ', 'CLOSED', 'EXP'] as const;
export type OrderState = (typeof ORDER_STATES)[number];
export const TERMINAL_STATES: ReadonlySet<string> = new Set(['FILLED', 'CXL', 'REJ', 'CLOSED', 'EXP']);

/** The latency figures of a run, all measured on Mission Control's clock from the scheduled send time. */
export const FIGURES = ['toOmsAck', 'toMarket', 'toLive', 'toFirstFill', 'toFilled'] as const;
export type Figure = (typeof FIGURES)[number];
export const FIGURE_LABELS: Record<Figure, string> = {
  toOmsAck: 'Time to OMS ack',
  toMarket: 'Time to market',
  toLive: 'Time to order live (market ack)',
  toFirstFill: 'Time to first fill',
  toFilled: 'Time to filled',
};

/** Server-side checkpoint deltas taken from the OrderMessage SLA fields, in ms. */
export const DELTAS = ['omsAck', 'omsToMarket', 'marketRoundTrip'] as const;
export type Delta = (typeof DELTAS)[number];

export const MAX_RATE = 200;
export const MAX_DURATION_SEC = 600;

export const orderTemplate = z.object({
  symbol: z.string().min(1).default('AAPL'),
  side: z.enum(['BUY', 'SELL', 'SELL_SHORT']).default('BUY'),
  ordType: z.enum(['MARKET', 'LIMIT']).default('MARKET'),
  orderQty: z.number().positive().default(100),
  price: z.number().positive().optional(),
  timeInForce: z.string().min(1).default('DAY'),
  securityId: z.string().min(1).default('US0378331005'),
  securityIdSource: z.string().min(1).default('ISIN'),
  account: z.string().min(1).default('mc-account'),
  exDestination: z.string().min(1).default('XSIM'),
  settlCurrency: z.string().min(1).default('USD'),
  handlInst: z.string().min(1).default('AUTO'),
  priceType: z.string().min(1).default('PER_UNIT'),
});
export type OrderTemplate = z.infer<typeof orderTemplate>;

export const runConfig = z.object({
  omsBaseUrl: z.url().default('http://localhost:8090'),
  /** oms-core instances sent to in turn; without it the run goes to omsBaseUrl (SPEC-0144). */
  targets: z.array(z.url()).min(1).max(4).optional(),
  /** Accounts used in turn; without it every order carries template.account (SPEC-0144). */
  accounts: z.array(z.string().min(1)).min(1).max(500).optional(),
  rate: z.number().min(1).max(MAX_RATE),
  durationSec: z.number().int().min(1).max(MAX_DURATION_SEC),
  template: orderTemplate.default(orderTemplate.parse({})),
  requestTimeoutMs: z.number().int().min(100).max(60_000).default(5000),
  completionTimeoutSec: z.number().int().min(1).max(600).default(30),
  label: z.string().max(200).optional(),
});
export type RunConfig = z.infer<typeof runConfig>;
export type RunConfigInput = z.input<typeof runConfig>;

export const targetsOf = (c: RunConfig): string[] => c.targets ?? [c.omsBaseUrl];
export const accountsOf = (c: RunConfig): string[] => c.accounts ?? [c.template.account];

export type RunStatus = 'PREFLIGHT' | 'RUNNING' | 'DRAINING' | 'COMPLETED' | 'STOPPED' | 'REFUSED' | 'FAILED';

export interface TimelineEntry {
  state: string;
  seenAt: number;
  version: number | null;
}

/** One order created by a run. Times are epoch ms on Mission Control's clock. */
export interface OrderSample {
  seq: number;
  clOrdId: string;
  orderId?: string;
  scheduledAt: number;
  sentAt?: number;
  ackAt?: number;
  error?: { status: number | null; message: string; body?: string };
  timeline: TimelineEntry[];
  figures: Partial<Record<Figure, number>>;
  deltas: Partial<Record<Delta, number>>;
  finalState?: string;
  account?: string;
  /** Index into the run's targets. */
  target?: number;
  rejectReason?: string;
}

export interface FigureStats {
  count: number;
  p50: number | null;
  p95: number | null;
  p99: number | null;
  max: number | null;
  /** Upper bound in ms; null is the overflow bucket (+Inf), so the shape survives JSON. */
  histogram: { le: number | null; count: number }[];
}

export interface SeriesPoint {
  /** Seconds since the run started. */
  t: number;
  submitted: number;
  completed: number;
  p: Partial<Record<Figure, { p50: number; p95: number; p99: number }>>;
}

/** The metric export interval of oms-core and of Alloy's scrapes. */
export const EXPORT_INTERVAL_SEC = 15;

/**
 * What the stack did during the send window, read from Mimir (SPEC-0144). null is a missing figure:
 * no series, no value or a failed query. It is never 0. Rates are per second.
 */
export interface StackFigures {
  relayPublishRate: number | null;
  relayPublishRateByTopic: Record<string, number> | null;
  dbCommitRate: number | null;
  /** Wait for the account's limit row plus its re-read. */
  accountLockMs: { p50: number | null; p99: number | null };
  /** By topic. */
  outboxDwellMs: Record<string, { p50: number | null; p99: number | null }> | null;
  executionsAppliedRate: number | null;
  /** Records of the command topic, largest value of the window. */
  commandLagMax: number | null;
}

export interface RunSummary {
  runId: string;
  label?: string;
  status: RunStatus;
  startedAt: number;
  endedAt?: number;
  targetRate: number;
  achievedRate: number | null;
  p99LatenessMs: number | null;
  generatorLimited: boolean;
  scheduled: number;
  sent: number;
  created: number;
  createErrors: { clOrdId: string; status: number | null; message: string; body?: string }[];
  rejected: { clOrdId: string; orderId?: string; reason?: string }[];
  incomplete: { clOrdId: string; orderId?: string; lastState?: string }[];
  stateCounts: Record<string, number>;
  decodeErrors: number;
  figures: Record<Figure, FigureStats>;
  deltas: Record<Delta, FigureStats>;
  refusal?: { check: string; detail: string };
  // The fields below are absent in runs stored before SPEC-0144.
  /** When the last order was sent. */
  sendEndedAt?: number;
  /** Distinct executions seen on Kafka. */
  executions?: number;
  /** Executions seen until sendEndedAt, per second of sending. */
  achievedExecutionRate?: number | null;
  accounts?: { account: string; sent: number }[];
  targets?: { baseUrl: string; sent: number; created: number; errors: number }[];
  stack?: StackFigures;
  /** Why the run ended as FAILED. */
  failure?: string;
  /** Full numbers; a live snapshot lists at most the first 100 of each. Absent in runs stored before SPEC-0196. */
  issues?: { createErrors: number; rejected: number; incomplete: number };
}

export interface Snapshot {
  summary: RunSummary;
  series: SeriesPoint[];
}

/** An order or execution record, reduced to what the tracker needs. Timestamps are epoch µs. */
export type TrackerEvent =
  | {
      kind: 'order';
      sessionId: string | null;
      clOrdId: string | null;
      orderId: string;
      version: number | null;
      state: string | null;
      rejectReason: string | null;
      orderReceivedTime: number | null;
      ackTime: number | null;
      marketSendTime: number | null;
      marketAckTime: number | null;
    }
  | {
      kind: 'execution';
      sessionId: string | null;
      clOrdId: string | null;
      orderId: string;
      execId: string;
      orderVersion: number | null;
      state: string | null;
    };

export type AiEvent =
  | { type: 'ai:message'; invId: string; text: string }
  | { type: 'ai:tool-call'; invId: string; toolCallId: string; name: string; input: Record<string, unknown> }
  | { type: 'ai:tool-result'; invId: string; toolCallId: string; name: string; output: string }
  | { type: 'ai:done'; invId: string; aborted: boolean; incomplete: boolean }
  | { type: 'ai:error'; invId: string; kind: 'configuration' | 'provider' | 'validation'; message: string };

export interface AiStatus {
  available: boolean;
  provider: string;
  model?: string;
  reason?: string;
}
