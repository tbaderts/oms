// useLiveSubscription.ts - One filtered subscription held by a live dialog (SPEC-0128), following the
// streaming blotter's pattern (SPEC-0056): it joins the shared connection, connecting it if needed,
// and subscribes again when the connection comes back. A failure is only logged: the dialog keeps
// the data it has.
import { useEffect, useRef } from 'react';
import { getLiveStream, LiveStream } from '../services/liveStream';
import { StreamFilter, StreamFilterCondition, StreamingConnectionState, StreamSubscription } from '../types/streaming';

export interface LiveSubscriptionOptions<E> {
  stream: 'orders' | 'executions';
  /** The filter's conditions, ANDed; null subscribes to nothing. */
  conditions: StreamFilterCondition[] | null;
  /** Whether the server first sends the matching rows as they are now. */
  includeSnapshot: boolean;
  snapshotLimit?: number;
  onEvent: (event: E) => void;
  /**
   * Called each time a subscription becomes active: `first` for the first one, false for one made
   * again after the connection came back.
   */
  onSubscribed?: (first: boolean) => void;
  /** Called when the first attempt finds no stream (no connection, or the subscription failed). */
  onUnavailable?: () => void;
}

export function useLiveSubscription<E>(options: LiveSubscriptionOptions<E>): void {
  const { stream: streamName, conditions, includeSnapshot, snapshotLimit } = options;
  // Callbacks through refs: a new callback on every render does not resubscribe.
  const onEventRef = useRef(options.onEvent);
  onEventRef.current = options.onEvent;
  const onSubscribedRef = useRef(options.onSubscribed);
  onSubscribedRef.current = options.onSubscribed;
  const onUnavailableRef = useRef(options.onUnavailable);
  onUnavailableRef.current = options.onUnavailable;

  const key = conditions === null ? null : JSON.stringify([streamName, conditions, includeSnapshot, snapshotLimit]);

  useEffect(() => {
    if (key === null || conditions === null) return;
    let disposed = false;
    let service: LiveStream | null = null;
    let subscription: StreamSubscription | null = null;
    let everActive = false;
    // read through a function: TypeScript would narrow the variable to null after the closure call
    const running = () => subscription?.isActive() === true;
    const filter: StreamFilter = {
      logicalOperator: 'AND',
      filters: conditions,
      includeSnapshot,
      ...(snapshotLimit !== undefined ? { snapshotLimit } : {}),
    };

    // Subscribes unless a stream is running, and says so when the new one is active.
    const ensureSubscribed = () => {
      if (disposed || !service || running()) return;
      subscription?.unsubscribe();
      const callbacks = {
        onNext: (event: any) => onEventRef.current(event as E),
        onError: (error: Error) => console.warn(`[useLiveSubscription] ${streamName} stream ended:`, error.message),
        onComplete: () => {},
      };
      subscription = streamName === 'orders'
        ? service.subscribeToOrders(filter, callbacks)
        : service.subscribeToExecutions(filter, callbacks);
      if (subscription.isActive()) {
        const first = !everActive;
        everActive = true;
        onSubscribedRef.current?.(first);
      }
    };

    const onConnectionState = (state: StreamingConnectionState) => {
      if (state === 'connected') ensureSubscribed();
    };

    (async () => {
      try {
        const resolved = await getLiveStream();
        if (disposed) return;
        service = resolved;
        service.addConnectionStateListener(onConnectionState);
        if (service.getConnectionState() !== 'connected') {
          await service.connect();
        }
        ensureSubscribed();
        if (!disposed && !running()) onUnavailableRef.current?.();
      } catch (error) {
        // Not connected now: the listener subscribes when the connection comes.
        console.warn('[useLiveSubscription] no stream yet:', error instanceof Error ? error.message : error);
        if (!disposed) onUnavailableRef.current?.();
      }
    })();

    return () => {
      disposed = true;
      subscription?.unsubscribe();
      service?.removeConnectionStateListener(onConnectionState);
    };
    // key stands for the filter's content
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [key]);
}
