// RSocketStreamingService.ts - RSocket client for real-time order/execution streaming
import {
  RSocketClient,
  BufferEncoders,
  MESSAGE_RSOCKET_COMPOSITE_METADATA,
  MESSAGE_RSOCKET_ROUTING,
  MESSAGE_RSOCKET_AUTHENTICATION,
  encodeBearerAuthMetadata,
  encodeCompositeMetadata,
  encodeRoute,
} from 'rsocket-core';
import { AuthService } from './AuthService';
import RSocketWebSocketClient from 'rsocket-websocket-client';
import {
  StreamFilter,
  StreamFilterCondition,
  OrderEvent,
  ExecutionEvent,
  StreamingConnectionState,
  StreamingConfig,
  StreamingCallbacks,
  StreamSubscription,
  DEFAULT_STREAMING_CONFIG,
  StreamError,
  StreamingOrderDto,
} from '../types/streaming';
import { FilterCondition } from '../types/types';
import { resolveRelativeFilters } from './dateFilter';
import { hasValue } from './filterUtils';
import { backoffDelay } from './backoff';

// Import Buffer for browser environment
import { Buffer } from 'buffer';

/**
 * Events requested from the server at a time (SPEC-0057). The client asks for more, half a batch at
 * a time, only after it has processed that many, so at most one batch is outstanding: a slow blotter
 * applies back-pressure instead of the stream being buffered without limit.
 */
export const STREAM_BATCH = 256;

/** Requests the first batch and returns the hook to call after each event has been processed. */
function boundedDemand(sub: { request: (n: number) => void }): () => void {
  let processedSinceRequest = 0;
  sub.request(STREAM_BATCH);
  return () => {
    processedSinceRequest++;
    if (processedSinceRequest >= STREAM_BATCH / 2) {
      processedSinceRequest = 0;
      sub.request(STREAM_BATCH / 2);
    }
  };
}

/** The current access token, or null when signed out (SPEC-0105). */
export type TokenProvider = () => Promise<string | null>;

const signedInUsersToken: TokenProvider = () => AuthService.getInstance().getAccessToken();

/**
 * RSocket streaming service for real-time order and execution updates
 * Implements the filtered streaming protocol described in oms-streaming-service/README.md
 */
export class RSocketStreamingService {
  private static instance: RSocketStreamingService | null = null;
  private client: RSocketClient<any, any> | null = null;
  private socket: any = null;
  private config: StreamingConfig;
  private connectionState: StreamingConnectionState = 'disconnected';
  private connectionStateListeners: Set<(state: StreamingConnectionState) => void> = new Set();
  private reconnectAttempts = 0;
  private reconnectTimeout: ReturnType<typeof setTimeout> | null = null;
  /** The connect in progress: concurrent callers (two blotters) share it instead of opening two. */
  private connecting: Promise<void> | null = null;
  /** Set by disconnect(): a connection the user closed is not re-established. */
  private closedByUser = false;

  /**
   * Where each stream request gets its bearer token (SPEC-0105): the signed-in user's, fetched fresh
   * for every subscription, so a retry after expiry sends a new one.
   */
  private readonly tokenProvider: TokenProvider;

  private constructor(config?: Partial<StreamingConfig>, tokenProvider: TokenProvider = signedInUsersToken) {
    this.config = { ...DEFAULT_STREAMING_CONFIG, ...config };
    this.tokenProvider = tokenProvider;
  }

  public static getInstance(config?: Partial<StreamingConfig>, tokenProvider?: TokenProvider): RSocketStreamingService {
    if (!RSocketStreamingService.instance) {
      RSocketStreamingService.instance = new RSocketStreamingService(config, tokenProvider);
    }
    return RSocketStreamingService.instance;
  }

  /**
   * Update streaming configuration (e.g., WebSocket URL)
   */
  public updateConfig(config: Partial<StreamingConfig>): void {
    this.config = { ...this.config, ...config };
  }

  /**
   * Get current connection state
   */
  public getConnectionState(): StreamingConnectionState {
    return this.connectionState;
  }

  /**
   * Add listener for connection state changes
   */
  public addConnectionStateListener(listener: (state: StreamingConnectionState) => void): void {
    this.connectionStateListeners.add(listener);
  }

  /**
   * Remove connection state listener
   */
  public removeConnectionStateListener(listener: (state: StreamingConnectionState) => void): void {
    this.connectionStateListeners.delete(listener);
  }

  private setConnectionState(state: StreamingConnectionState): void {
    this.connectionState = state;
    this.connectionStateListeners.forEach(listener => listener(state));
  }

  /**
   * Connect to the RSocket streaming server
   */
  public connect(): Promise<void> {
    this.closedByUser = false;
    if (this.socket) {
      return Promise.resolve();
    }
    if (!this.connecting) {
      // An explicit connect replaces a pending retry.
      this.clearReconnectTimer();
      this.connecting = this.openConnection().finally(() => {
        this.connecting = null;
      });
    }
    return this.connecting;
  }

  private async openConnection(): Promise<void> {
    this.setConnectionState('connecting');
    console.info(`[RSocketStreamingService] Connecting to ${this.config.wsUrl}`);

    try {
      this.client = new RSocketClient({
        setup: {
          keepAlive: this.config.heartbeatIntervalMs,
          lifetime: 180000,
          dataMimeType: 'application/json',
          metadataMimeType: MESSAGE_RSOCKET_COMPOSITE_METADATA.string,
        },
        transport: new RSocketWebSocketClient(
          { url: this.config.wsUrl },
          BufferEncoders
        ),
      });

      this.socket = await new Promise((resolve, reject) => {
        this.client!.connect().subscribe({
          onComplete: (socket: any) => {
            this.reconnectAttempts = 0;
            resolve(socket);
          },
          onError: (error: Error) => {
            console.error('[RSocketStreamingService] Connection failed:', error);
            reject(error);
          },
          onSubscribe: (_cancel: any) => {
            // Connection in progress
          },
        });
      });

      if (this.closedByUser) {
        // Disconnected while connecting: close what just opened.
        const opened = this.socket;
        this.socket = null;
        this.client = null;
        opened?.close?.();
        return;
      }
      this.setConnectionState('connected');
      this.watchConnection(this.socket);
    } catch (error) {
      console.error('[RSocketStreamingService] Failed to connect:', error);
      this.client = null;
      this.setConnectionState('error');
      if (!this.closedByUser) {
        this.scheduleReconnect();
      }
      throw error;
    }
  }

  /**
   * Notices when the connection goes away without disconnect(): the server restarted or closed it,
   * the network dropped, or keep-alives stopped. The streams on it have ended with an error; the
   * connection is opened again, and the blotters re-subscribe when it reports connected.
   */
  private watchConnection(socket: any): void {
    socket.connectionStatus?.().subscribe({
      onNext: (status: { kind: string; error?: Error }) => {
        if (status.kind !== 'CLOSED' && status.kind !== 'ERROR') return;
        // A late status from a connection already replaced or closed on purpose changes nothing.
        if (this.socket !== socket || this.closedByUser) return;
        console.warn('[RSocketStreamingService] Connection lost:', status.error?.message ?? status.kind);
        this.socket = null;
        this.client = null;
        this.scheduleReconnect();
      },
      onSubscribe: (subscription: any) => subscription.request(Number.MAX_SAFE_INTEGER),
    });
  }

  /**
   * Retries with exponential backoff, capped at 16 times the base delay, until it connects (or the
   * configured attempts run out). A successful connect starts from the first delay again.
   */
  private scheduleReconnect(): void {
    if (this.reconnectAttempts >= this.config.maxReconnectAttempts) {
      console.error('[RSocketStreamingService] Max reconnect attempts reached');
      this.setConnectionState('error');
      return;
    }

    this.clearReconnectTimer();
    this.reconnectAttempts++;
    const delay = backoffDelay(this.reconnectAttempts, this.config.reconnectDelayMs);
    console.warn(`[RSocketStreamingService] Scheduling reconnect attempt ${this.reconnectAttempts} in ${delay}ms`);

    this.setConnectionState('reconnecting');
    this.reconnectTimeout = setTimeout(() => {
      this.reconnectTimeout = null;
      this.connect().catch(err => {
        console.error('[RSocketStreamingService] Reconnect failed:', err);
      });
    }, delay);
  }

  private clearReconnectTimer(): void {
    if (this.reconnectTimeout) {
      clearTimeout(this.reconnectTimeout);
      this.reconnectTimeout = null;
    }
  }

  /**
   * Disconnect from the streaming server. The connection stays closed until connect() is called.
   */
  public disconnect(): void {
    this.closedByUser = true;
    this.clearReconnectTimer();
    this.reconnectAttempts = 0;

    const socket = this.socket;
    this.socket = null;
    this.client = null;
    socket?.close();

    this.setConnectionState('disconnected');
  }

  /**
   * Convert UI FilterCondition to StreamFilterCondition
   */
  public convertToStreamFilter(
    uiFilters: FilterCondition[],
    includeSnapshot: boolean = true,
    snapshotLimit?: number
  ): StreamFilter {
    // A relative Today becomes this local day's midnights, from the clock at subscribe (SPEC-0132)
    const conditions: StreamFilterCondition[] = resolveRelativeFilters(uiFilters)
      .filter(f => f.field && hasValue(f.operation, f.value, f.value2))
      .map(f => this.convertFilterCondition(f));

    return {
      logicalOperator: 'AND',
      filters: conditions,
      includeSnapshot,
      // At most this many snapshot rows, the newest (SPEC-0057); omitted: unbounded
      ...(snapshotLimit !== undefined ? { snapshotLimit } : {}),
    };
  }

  private convertFilterCondition(filter: FilterCondition): StreamFilterCondition {
    // Map UI operation format to streaming operator format
    const operatorMap: { [key: string]: StreamFilterCondition['operator'] } = {
      '': 'EQ',
      '__like': 'LIKE',
      '__gt': 'GT',
      '__gte': 'GTE',
      '__lt': 'LT',
      '__lte': 'LTE',
      '__between': 'BETWEEN',
      '__in': 'IN',
    };

    const operator = operatorMap[filter.operation] || 'EQ';
    
    // As typed: the service reads a value as the query API does, a % at either end included (SPEC-0170)
    const condition: StreamFilterCondition = {
      field: filter.field,
      operator,
      value: String(filter.value ?? ''),
    };

    // A bound that is not set is sent empty
    if (operator === 'BETWEEN') {
      condition.value2 = String(filter.value2 ?? '');
    }

    return condition;
  }

  /**
   * Create metadata with routing information and, for the streams, the bearer token
   * (`message/x.rsocket.authentication.v0`), which orders.stream and executions.stream require
   * (SPEC-0105). Without a token only the route is sent; the server then ends the stream with an error.
   */
  private createMetadata(route: string, token: string | null = null): Buffer {
    const entries: any[] = [[MESSAGE_RSOCKET_ROUTING, encodeRoute(route)]];
    if (token) {
      entries.push([MESSAGE_RSOCKET_AUTHENTICATION, encodeBearerAuthMetadata(token)]);
    }
    return encodeCompositeMetadata(entries);
  }

  /**
   * Requests a stream on `route` with a fresh token (SPEC-0105), in bounded batches (SPEC-0057).
   * The token is awaited first, so the request goes out asynchronously; an unsubscribe before then
   * means it is never sent.
   */
  private openStream<T>(
    route: string,
    filter: StreamFilter,
    callbacks: StreamingCallbacks<T>,
    label: string
  ): StreamSubscription {
    let active = true;
    let cancelled = false;
    let subscription: any = null;
    let demand: (() => void) | null = null;

    const send = (token: string | null) => {
      if (cancelled) {
        return;
      }
      if (!this.socket) {
        active = false;
        callbacks.onError(new Error('Not connected to streaming server'));
        return;
      }
      this.socket.requestStream({
        data: Buffer.from(JSON.stringify(filter)),
        metadata: this.createMetadata(route, token),
      }).subscribe({
        onComplete: () => {
          active = false;
          callbacks.onComplete();
        },
        onError: (error: Error) => {
          console.error(`[RSocketStreamingService] ${label} stream error:`, error);
          active = false;
          // The library wraps the server's message in a text for developers and keeps it in `source`
          const source = (error as { source?: { message?: string; code?: number } }).source;
          callbacks.onError(source ? new StreamError(source.message || error.message, source.code) : error);
        },
        onNext: (payload: any) => {
          try {
            const event = JSON.parse(payload.data.toString()) as T;
            callbacks.onNext(event);
          } catch (e) {
            console.error(`[RSocketStreamingService] Failed to parse ${label.toLowerCase()} event:`, e);
          } finally {
            demand?.();
          }
        },
        onSubscribe: (sub: any) => {
          subscription = sub;
          demand = boundedDemand(sub);
          callbacks.onOpen?.();
        },
      });
    };

    this.tokenProvider().then(send, (error) => {
      console.error('[RSocketStreamingService] No access token for the stream:', error);
      send(null);
    });

    return {
      unsubscribe: () => {
        cancelled = true;
        if (subscription) {
          subscription.cancel();
        }
        active = false;
      },
      isActive: () => active,
    };
  }

  /**
   * Subscribe to order events stream
   */
  public subscribeToOrders(
    filter: StreamFilter,
    callbacks: StreamingCallbacks<OrderEvent>
  ): StreamSubscription {
    if (!this.socket) {
      callbacks.onError(new Error('Not connected to streaming server'));
      return { unsubscribe: () => {}, isActive: () => false };
    }

    console.info('[RSocketStreamingService] Subscribing to orders.stream');
    return this.openStream('orders.stream', filter, callbacks, 'Orders');
  }

  /**
   * Subscribe to execution events stream
   */
  public subscribeToExecutions(
    filter: StreamFilter,
    callbacks: StreamingCallbacks<ExecutionEvent>
  ): StreamSubscription {
    if (!this.socket) {
      callbacks.onError(new Error('Not connected to streaming server'));
      return { unsubscribe: () => {}, isActive: () => false };
    }

    console.info('[RSocketStreamingService] Subscribing to executions.stream');
    return this.openStream('executions.stream', filter, callbacks, 'Executions');
  }

  /**
   * Health check
   */
  public async healthCheck(): Promise<boolean> {
    if (!this.socket) {
      return false;
    }

    return new Promise((resolve) => {
      this.socket.requestResponse({
        data: null,  // Empty data for health check
        metadata: this.createMetadata('health'),
      }).subscribe({
        onComplete: (payload: any) => {
          const response = typeof payload.data === 'string' 
            ? payload.data 
            : payload.data?.toString?.() || '';
          resolve(response === 'OK');
        },
        onError: () => resolve(false),
        onSubscribe: () => {},
      });
    });
  }

  /**
   * Helper to create a simple filter for a single field
   */
  public static createSymbolFilter(symbol: string, includeSnapshot = true): StreamFilter {
    return {
      filters: [{ field: 'symbol', operator: 'EQ', value: symbol }],
      includeSnapshot,
    };
  }

  /**
   * Helper to create a filter for side
   */
  public static createSideFilter(side: 'BUY' | 'SELL', includeSnapshot = true): StreamFilter {
    return {
      filters: [{ field: 'side', operator: 'EQ', value: side }],
      includeSnapshot,
    };
  }

  /**
   * Helper to create a filter for order state
   */
  public static createStateFilter(state: string, includeSnapshot = true): StreamFilter {
    return {
      filters: [{ field: 'state', operator: 'EQ', value: state }],
      includeSnapshot,
    };
  }

  /**
   * Create empty filter (all orders with snapshot)
   */
  public static createEmptyFilter(includeSnapshot = true): StreamFilter {
    return {
      filters: [],
      includeSnapshot,
    };
  }

  /**
   * Convert StreamingOrderDto to Order for grid compatibility
   */
  public static normalizeOrderEvent(event: OrderEvent): StreamingOrderDto {
    const order = event.order;
    // Map streaming fields to grid-expected fields
    return {
      ...order,
      id: order.orderId || order.id,
      ordStatus: order.state || order.ordStatus,
    };
  }
}

export default RSocketStreamingService;
