// streaming.ts - Types for RSocket streaming with OMS Streaming Service

import { Execution } from './types';

/**
 * Filter operator types matching the streaming service spec
 */
export type StreamFilterOperator = 'EQ' | 'LIKE' | 'GT' | 'GTE' | 'LT' | 'LTE' | 'BETWEEN' | 'IN';

/**
 * Logical operator for combining multiple filter conditions
 */
export type LogicalOperator = 'AND' | 'OR';

/**
 * Filter condition for streaming subscriptions
 * Matches the format expected by oms-streaming-service
 */
export interface StreamFilterCondition {
  field: string;
  operator: StreamFilterOperator;
  value: string;
  value2?: string;  // Used with BETWEEN operator
}

/**
 * Stream filter configuration sent to RSocket endpoints
 */
export interface StreamFilter {
  logicalOperator?: LogicalOperator;
  filters: StreamFilterCondition[];
  includeSnapshot: boolean;
  /** At most this many snapshot rows, the newest; omitted means unbounded (SPEC-0057). */
  snapshotLimit?: number;
}

/**
 * Event types from the streaming service
 */
// LEAVE (SPEC-0169): the row no longer matches the subscription's filter. The event names the row and its
// version only: `order` and `execution` are null.
export type OrderEventType = 'SNAPSHOT' | 'SNAPSHOT_END' | 'UPDATE' | 'CREATE' | 'CACHE' | 'LEAVE';
export type ExecutionEventType = 'NEW' | 'CORRECT' | 'BUST' | 'SNAPSHOT' | 'SNAPSHOT_END' | 'LEAVE';

/**
 * Order event wrapper from streaming service
 */
export interface OrderEvent {
  eventType: OrderEventType;
  orderId: string;
  /** The order's version. */
  version: number;
  timestamp: string;
  order: StreamingOrderDto;
  /** On the SNAPSHOT_END marker only: how many orders match on the server (SPEC-0057). */
  snapshotTotal?: number;
}

/**
 * Execution event wrapper from streaming service
 */
export interface ExecutionEvent {
  eventType: ExecutionEventType;
  execId: string;
  orderId: string;
  /** The order's version at the fill's last change. */
  orderVersion: number;
  timestamp: string;
  execution: StreamingExecutionDto;
  /** On the SNAPSHOT_END marker only: how many executions match on the server (SPEC-0057). */
  snapshotTotal?: number;
}

/**
 * Order DTO from streaming service (includes streaming-specific fields)
 */
/** Something the OMS recorded about an order (SPEC-0094); never the client's text. */
export interface OrderNotice {
  /** A free code: EXPIRY, VENUE_REJECT, CANCEL_REJECT, REPLACE_REJECT, ... */
  type: string;
  severity: 'INFO' | 'WARNING' | 'ERROR';
  text: string;
  /** ISO-8601 instant. */
  time: string;
}

export interface StreamingOrderDto {
  id?: string;
  orderId: string;
  version?: number;
  eventTime?: string;
  parentOrderId?: string | null;
  rootOrderId?: string;
  clOrdId?: string;
  account?: string;
  symbol: string;
  side: string;
  ordType?: string;
  state?: string;
  ordStatus?: string;
  cancelState?: string | null;
  orderQty?: number;
  cumQty?: number;
  leavesQty?: number;
  price?: number | null;
  avgPx?: number | null;
  stopPx?: number | null;
  timeInForce?: string;
  securityId?: string;
  securityType?: string;
  exDestination?: string;
  text?: string | null;
  /** Latest reason the venue refused the order or a cancel request; `text` is the client's. */
  rejectReason?: string | null;
  /** What the OMS recorded about the order, oldest first: expiries and refusals (SPEC-0094). */
  notices?: OrderNotice[] | null;
  sendingTime?: string;
  transactTime?: string;
  expireTime?: string | null;
  cashOrderQty?: number | null;
  currency?: string;
  [key: string]: any;
}

/**
 * Execution DTO from streaming service
 */
export interface StreamingExecutionDto extends Execution {
  /** The root of the fill's order tree (SPEC-0128). */
  rootOrderId?: string;
  lastMkt?: string;
  lastCapacity?: string;
  creationDate?: string;
  eventTime?: string;
}

/**
 * Connection state for streaming
 */
export type StreamingConnectionState = 
  | 'disconnected' 
  | 'connecting' 
  | 'connected' 
  | 'reconnecting' 
  | 'error';

/**
 * Streaming configuration
 */
export interface StreamingConfig {
  wsUrl: string;
  reconnectDelayMs: number;
  maxReconnectAttempts: number;
  heartbeatIntervalMs: number;
}

/**
 * Default streaming configuration
 */
export const DEFAULT_STREAMING_CONFIG: StreamingConfig = {
  wsUrl: 'ws://localhost:7000/trade-blotter/stream',
  reconnectDelayMs: 3000,
  // Never give up: after about 5 minutes of 10 failed attempts the blotters used to stay
  // disconnected until the user pressed Connect. Retries back off to one every 48 s.
  maxReconnectAttempts: Number.POSITIVE_INFINITY,
  heartbeatIntervalMs: 30000,
};

/** Why a stream ended (SPEC-0174): the server's text and, when the server ended it, its RSocket error code. */
export class StreamError extends Error {
  constructor(message: string, public readonly code?: number) {
    super(message);
  }
}

/** The code oms-streaming-service ends a stream with when it refuses the filter (`TradeBlotterController`). */
const REFUSED_FILTER = 0x301;

/** Whether the server refused the filter: the same filter would be refused again. */
export function isRefusedFilter(error: { code?: number }): boolean {
  return error.code === REFUSED_FILTER;
}

/**
 * Callback types for streaming subscriptions
 */
export interface StreamingCallbacks<T> {
  onNext: (event: T) => void;
  onError: (error: Error & { code?: number }) => void;
  onComplete: () => void;
  /** The request has gone out, after its token was fetched. It says nothing about the server's answer. */
  onOpen?: () => void;
  onConnectionStateChange?: (state: StreamingConnectionState) => void;
}

/**
 * Subscription handle for managing active subscriptions
 */
export interface StreamSubscription {
  unsubscribe: () => void;
  isActive: () => boolean;
}
