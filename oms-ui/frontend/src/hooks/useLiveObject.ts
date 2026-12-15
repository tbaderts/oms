// useLiveObject.ts - The object a detail dialog shows, kept current by the stream (SPEC-0128). An
// order follows its orderId, an execution its orderId and execId. The stream's snapshot gives the
// object as it is now on every (re)subscribe, so a reconnect catches up. Streamed fields win over
// the loaded ones; fields the stream does not carry keep their loaded values. An older version
// never replaces a newer one.
import { useCallback, useMemo, useState } from 'react';
import { useLiveSubscription } from './useLiveSubscription';
import { DomainObjectType } from '../types/types';
import { ExecutionEvent, OrderEvent, StreamFilterCondition } from '../types/streaming';

type Row = Record<string, any>;

const eq = (field: string, value: string): StreamFilterCondition => ({ field, operator: 'EQ', value });

/** The streamed fields that have a value (null included: the stream says the field is empty). */
function definedFields(update: Row): Row {
  return Object.fromEntries(Object.entries(update).filter(([, value]) => value !== undefined));
}

/** `current` with `update` over it, unless the update is older (both versions known). */
export function mergeNewer(current: Row, update: Row, versionOf: (row: Row) => number | null | undefined): Row {
  const have = versionOf(current);
  const got = versionOf(update);
  if (have != null && got != null && got < have) return current;
  return { ...current, ...definedFields(update) };
}

const orderVersion = (row: Row) => row.eventId ?? row.txNr;
const executionVersion = (row: Row) => row.orderVersion;

/**
 * An order with a streamed update over it. A REST-loaded order shows its version as `txNr`, which
 * follows the event's `eventId` (the same number) so the two never disagree.
 */
export function mergeOrder(current: Row, update: Row): Row {
  const merged = mergeNewer(current, update, orderVersion);
  if (merged !== current && 'txNr' in current && update.eventId != null) {
    return { ...merged, txNr: update.eventId };
  }
  return merged;
}

/**
 * An execution with a streamed update over it. A bust or correction is published with FIX ExecType
 * H or G, but the stored execution keeps the type the venue reported, which a REST read shows; a
 * known execution keeps its exec type, and its status says what happened to it.
 */
export function mergeExecution(current: Row, update: Row): Row {
  const merged = mergeNewer(current, update, executionVersion);
  if (merged !== current && current.execType != null) {
    return { ...merged, execType: current.execType };
  }
  return merged;
}

export function useLiveObject<T extends Row | null | undefined>(domainObject: DomainObjectType | undefined, data: T): T {
  const [live, setLive] = useState<T>(data);
  const [loaded, setLoaded] = useState<T>(data);
  // A new object from the opener starts over (React's "adjust state on a prop change").
  if (data !== loaded) {
    setLoaded(data);
    setLive(data);
  }

  const orderId: string | undefined = data?.orderId ?? undefined;
  const execId: string | undefined = data?.execId ?? undefined;
  const kind = domainObject === 'Order' && orderId ? 'order'
    : domainObject === 'Execution' && orderId && execId ? 'execution'
    : null;

  const conditions = useMemo(() => {
    if (kind === 'order') return [eq('orderId', orderId!)];
    if (kind === 'execution') return [eq('execId', execId!), eq('orderId', orderId!)];
    return null;
  }, [kind, orderId, execId]);

  const onEvent = useCallback((event: OrderEvent | ExecutionEvent) => {
    if (event.eventType === 'SNAPSHOT_END') return;
    if (kind === 'order') {
      const { order, eventId } = event as OrderEvent;
      if (!order || order.orderId !== orderId) return;
      const update = { ...order, eventId: eventId ?? order.eventId };
      setLive(current => mergeOrder(current ?? {}, update) as T);
    } else if (kind === 'execution') {
      const { execution } = event as ExecutionEvent;
      if (!execution || execution.orderId !== orderId || execution.execId !== execId) return;
      setLive(current => mergeExecution(current ?? {}, execution) as T);
    }
  }, [kind, orderId, execId]);

  useLiveSubscription<OrderEvent | ExecutionEvent>({
    stream: kind === 'execution' ? 'executions' : 'orders',
    conditions,
    includeSnapshot: true,
    snapshotLimit: 1,
    onEvent,
  });

  return live;
}
