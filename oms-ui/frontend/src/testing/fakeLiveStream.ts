// fakeLiveStream.ts - A stream for tests (SPEC-0128). setupTests.ts makes services/liveStream return
// it, so no test opens a real connection; a test drives it: connection state, events, failures.
import { ExecutionEvent, OrderEvent, StreamFilter, StreamingCallbacks, StreamingConnectionState, StreamSubscription } from '../types/streaming';
import type { LiveStream } from '../services/liveStream';

export interface FakeSubscription {
  stream: 'orders' | 'executions';
  filter: StreamFilter;
  callbacks: StreamingCallbacks<any>;
  active: boolean;
  unsubscribed: boolean;
}

export class FakeLiveStream implements LiveStream {
  state: StreamingConnectionState = 'disconnected';
  /** Whether connect() succeeds (it sets the state to connected) or rejects. */
  connectSucceeds = true;
  subscriptions: FakeSubscription[] = [];
  private listeners = new Set<(state: StreamingConnectionState) => void>();

  reset(): void {
    this.state = 'disconnected';
    this.connectSucceeds = true;
    this.subscriptions = [];
    this.listeners.clear();
  }

  addConnectionStateListener(listener: (state: StreamingConnectionState) => void): void {
    this.listeners.add(listener);
  }

  removeConnectionStateListener(listener: (state: StreamingConnectionState) => void): void {
    this.listeners.delete(listener);
  }

  get listenerCount(): number {
    return this.listeners.size;
  }

  getConnectionState(): StreamingConnectionState {
    return this.state;
  }

  async connect(): Promise<void> {
    if (!this.connectSucceeds) {
      this.setState('error');
      throw new Error('Connection refused');
    }
    this.setState('connected');
  }

  setState(state: StreamingConnectionState): void {
    this.state = state;
    this.listeners.forEach(listener => listener(state));
  }

  /** The connection drops: every open stream dies with it. */
  drop(): void {
    this.subscriptions.filter(s => s.active).forEach(s => {
      s.active = false;
      s.callbacks.onError(new Error('Connection closed'));
    });
    this.setState('reconnecting');
  }

  subscribeToOrders(filter: StreamFilter, callbacks: StreamingCallbacks<OrderEvent>): StreamSubscription {
    return this.subscribe('orders', filter, callbacks);
  }

  subscribeToExecutions(filter: StreamFilter, callbacks: StreamingCallbacks<ExecutionEvent>): StreamSubscription {
    return this.subscribe('executions', filter, callbacks);
  }

  private subscribe(stream: FakeSubscription['stream'], filter: StreamFilter, callbacks: StreamingCallbacks<any>): StreamSubscription {
    const sub: FakeSubscription = { stream, filter, callbacks, active: this.state === 'connected', unsubscribed: false };
    this.subscriptions.push(sub);
    if (!sub.active) {
      callbacks.onError(new Error('Not connected to streaming server'));
    }
    return {
      unsubscribe: () => {
        sub.active = false;
        sub.unsubscribed = true;
      },
      isActive: () => sub.active,
    };
  }

  /** The open subscriptions of a stream. */
  open(stream: FakeSubscription['stream']): FakeSubscription[] {
    return this.subscriptions.filter(s => s.stream === stream && s.active);
  }

  /** Sends an event to every open subscription of the stream (the server's filter is the test's business). */
  emit(stream: FakeSubscription['stream'], event: OrderEvent | ExecutionEvent): void {
    this.open(stream).forEach(s => s.callbacks.onNext(event));
  }
}

export const fakeLiveStream = new FakeLiveStream();
