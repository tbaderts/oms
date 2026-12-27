// StreamingBlotter.tsx - Real-time blotter component with RSocket streaming
import React, { useState, useEffect, useCallback, useRef, useMemo } from 'react';
import { AgGridReact } from 'ag-grid-react';
import { GridApi, GridReadyEvent, RowDoubleClickedEvent, GetRowIdParams, CellKeyDownEvent } from 'ag-grid-community';
import { omsGridTheme } from '../theme/agGridTheme';
import { FIT_COLUMNS_TO_WIDTH, fitColumnsOnResize } from '../theme/gridSizing';
import Icon from './icons/Icon';
import '../theme/agGridModules';
import { LIVE_DEFAULT_COL_DEF, sortNewestFirst } from '../theme/gridOptions';
import { DomainObjectType, FilterCondition } from '../types/types';
import {
  StreamFilter,
  OrderEvent,
  ExecutionEvent,
  StreamingConnectionState,
  StreamSubscription,
  DEFAULT_STREAMING_CONFIG,
  isRefusedFilter,
} from '../types/streaming';
import { backoffDelay } from '../services/backoff';
import { RSocketStreamingService } from '../services/RSocketStreamingService';
import { ConfigService, DEFAULT_STREAMING_URL, DEFAULT_MAX_STREAMING_ROWS, getMaxStreamingRows } from '../services/ConfigService';
import { RowStore } from '../services/rowStore';
import { scheduleFrame } from '../services/frameScheduler';
import { ColumnConfigService } from '../services/ColumnConfigService';
import { BlotterStateService } from '../services/BlotterStateService';
import { MetamodelService } from '../services/MetamodelService';
import { sameFilters } from '../services/filterUtils';
import { rowIdOf, rowVersionOf } from '../services/rowId';
import FilterBuilder from './FilterBuilder';
import ColumnSelector from './ColumnSelector';
import { mergeLiveSelection, splitColumns, streamedFieldsOf } from '../services/streamedFields';
import DetailModal from './DetailModal';
import BlotterToolbar from './BlotterToolbar';
import { useShortcuts } from '../hooks/useKeyboard';
import './Blotter.scss';

interface StreamingBlotterProps {
  domainObject: DomainObjectType;
  streamingUrl?: string;
  maxRows?: number;
  /**
   * Whether this blotter's view is the one shown (SPEC-0056). Views are kept mounted while hidden;
   * a hidden blotter keeps streaming but does not save its state, and re-reads the shared saved
   * columns and filters when it is shown again, since the paging blotter may have changed them.
   */
  active?: boolean;
  /**
   * The stream to read (SPEC-0057). Defaults to the shared RSocket connection; the load harness
   * passes a synthetic one, so its events take the same path as real ones.
   */
  streamingService?: StreamingServiceLike;
  /** Called after each grid transaction with the number of events it now reflects (load harness). */
  onFlush?: (eventsApplied: number) => void;
  /** Whether column and filter choices are saved (default true); the load harness saves none. */
  persistState?: boolean;
}

/** What the blotter needs from a stream: the RSocket service, or the load harness's synthetic one. */
export type StreamingServiceLike = Pick<RSocketStreamingService,
  | 'addConnectionStateListener'
  | 'removeConnectionStateListener'
  | 'getConnectionState'
  | 'connect'
  | 'disconnect'
  | 'convertToStreamFilter'
  | 'subscribeToOrders'
  | 'subscribeToExecutions'>;

/**
 * The grid's initial rows: none. AG Grid shows its loading overlay and renders no rows until it is
 * given rowData once, so it gets this empty array, the same on every render, and every row after it
 * by transaction (SPEC-0057).
 */
const NO_ROWS: any[] = [];

/**
 * Without a SNAPSHOT_END marker (an older server), the snapshot counts as complete once no snapshot
 * row has arrived for this long (SPEC-0057).
 */
const SNAPSHOT_QUIET_MS = 1000;

/**
 * The wait before the first try after a stream has ended (SPEC-0174), as for a lost connection. A
 * subscription without a snapshot counts as working when it has been open for this long.
 */
const RETRY_BASE_MS = DEFAULT_STREAMING_CONFIG.reconnectDelayMs;

/** The most snapshot rows the server sends, whatever the client asks for (`StreamFilter.MAX_SNAPSHOT_LIMIT`). */
const SERVER_SNAPSHOT_LIMIT = 100_000;

/** The most keys kept to tell which rows "Showing N of M" does not count (SPEC-0169). */
const MAX_ROWS_NOT_IN_TOTAL = 100_000;

/** A performance mark, where the browser supports them (SPEC-0057 AC-11). */
function markPerformance(name: string): void {
  try {
    performance.mark?.(name);
  } catch {
    // Marks are diagnostics only.
  }
}

/** Records how long the snapshot took from subscribing until it was in the grid (SPEC-0057 AC-11). */
function recordSnapshotShown(domainObject: string, startedAt: number, rows: number): void {
  markPerformance(`oms:snapshot-shown:${domainObject}`);
  try {
    performance.measure?.(`oms:snapshot:${domainObject}`, `oms:subscribe:${domainObject}`, `oms:snapshot-shown:${domainObject}`);
  } catch {
    // The subscribe mark may be missing (cleared by the browser); the log below still has the time.
  }
  const elapsed = Math.round(performance.now() - startedAt);
  console.info(`[StreamingBlotter] ${domainObject} snapshot shown: ${rows} rows in ${elapsed} ms`);
}

const StreamingBlotter: React.FC<StreamingBlotterProps> = ({
  domainObject,
  streamingUrl,
  maxRows: maxRowsProp,
  active = true,
  streamingService: streamingServiceProp,
  onFlush,
  persistState = true,
}) => {
  // The rows live outside React state (SPEC-0057): an event costs O(1) and renders nothing; once per
  // frame the grid gets what changed as one transaction and the counters are rendered once.
  const storeRef = useRef(new RowStore<any>(DEFAULT_MAX_STREAMING_ROWS, row => rowVersionOf(domainObject, row)));
  const eventCountRef = useRef(0);
  const lastEventTimeRef = useRef<number | null>(null);
  const framePendingRef = useRef(false);
  // The snapshot (SPEC-0057): the server's matching count from its end marker, and when this
  // subscription started, for the time until the snapshot is shown (AC-11).
  const snapshotTotalRef = useRef<number | null>(null);
  // For M in "Showing N of M": how many rows came to match the filter since the snapshot, less those
  // that stopped matching (SPEC-0169).
  const enteredLessLeftRef = useRef(0);
  // The snapshot held every matching row, so a live row that was never held was not counted.
  const snapshotCompleteRef = useRef(false);
  // Rows known not to be in M: 'left' it, and count again when they come back, or 'uncounted' when they
  // came, because M may hold them already; those are not subtracted when they leave.
  const notInTotalRef = useRef(new Map<string, 'left' | 'uncounted'>());
  const subscribeStartRef = useRef(0);
  const snapshotShownPendingRef = useRef(false);
  const snapshotQuietTimerRef = useRef<ReturnType<typeof setTimeout> | null>(null);
  // The quiet fallback showed the snapshot before its marker: later snapshot rows are late rows.
  const snapshotShownEarlyRef = useRef(false);
  const [view, setView] = useState({
    rowCount: 0, eventCount: 0, lastEventTime: null as number | null, pending: 0, total: null as number | null,
  });
  /** M in "Showing N of M": matching on the server at the snapshot, plus rows that entered since, less
   *  those that left. Never below N: beyond the snapshot limit not every entry can be told (SPEC-0169). */
  const matchingTotal = () => snapshotTotalRef.current === null ? null
    : Math.max(storeRef.current.size, snapshotTotalRef.current + enteredLessLeftRef.current);
  // Held: the grid is not updated while the user paused it, or while its view is hidden (SPEC-0056).
  // Events keep going into the bounded store; on release one transaction catches up (SPEC-0057).
  const [paused, setPaused] = useState(false);
  const heldRef = useRef(false);
  const eventCountAtHoldRef = useRef(0);
  const [loading, setLoading] = useState(false);
  /** What is not about a stream: the metadata or the connection. */
  const [error, setError] = useState<string | null>(null);
  /**
   * The rows on screen are not live (SPEC-0174): the stream ended for `reason`, and no later one has
   * delivered yet. Without a reason the next one was asked for by the user. `refused`: the server does
   * not accept the filter, so it is not tried again until it changes. Null while live.
   */
  const [notLive, setNotLive] = useState<{ reason: string | null; refused: boolean } | null>(null);
  const [filters, setFilters] = useState<FilterCondition[]>([]);
  const [visibleColumns, setVisibleColumns] = useState<string[]>([]);
  const [showFilterBuilder, setShowFilterBuilder] = useState(false);
  const [showColumnSelector, setShowColumnSelector] = useState(false);
  const [selectedItem, setSelectedItem] = useState<any>(null);
  const [showDetailModal, setShowDetailModal] = useState(false);
  const [initialized, setInitialized] = useState(false);
  const [serviceReady, setServiceReady] = useState(false);
  
  // Streaming state
  const [connectionState, setConnectionState] = useState<StreamingConnectionState>('disconnected');
  const [includeSnapshot, setIncludeSnapshot] = useState(true);
  // Rolling-window cap (SPEC-0054): resolved from config, bounded memory
  const [maxRows, setMaxRows] = useState(DEFAULT_MAX_STREAMING_ROWS);
  // Bumped on manual reconnect so the subscribe effect re-runs and re-subscribes (AC-7)
  const [reconnectTick, setReconnectTick] = useState(0);

  const gridRef = useRef<AgGridReact>(null);
  const gridApiRef = useRef<GridApi | null>(null);
  const subscriptionRef = useRef<StreamSubscription | null>(null);
  // SPEC-0056: re-subscribe when the shared connection comes back (see handleConnectionStateChange).
  const lastConnectionStateRef = useRef<StreamingConnectionState | undefined>(undefined);
  const needsResubscribeRef = useRef(false);
  const reconnectingRef = useRef(false);
  // SPEC-0174: recovery from a stream that ended. What the rows on screen were asked for with; tries
  // since a subscription last delivered; the timer of the next one, and of one without a snapshot.
  const rowsForRef = useRef<{ filters: FilterCondition[]; includeSnapshot: boolean } | null>(null);
  const attemptRef = useRef(0);
  const retryTimerRef = useRef<ReturnType<typeof setTimeout> | null>(null);
  const openTimerRef = useRef<ReturnType<typeof setTimeout> | null>(null);
  const deliveredRef = useRef(false);
  const refusedRef = useRef(false);
  // The rows and counters on screen are an earlier subscription's, until this one delivers; its events
  // are counted here meanwhile.
  const replacingRef = useRef(false);
  const arrivedRef = useRef({ events: 0, lastEventTime: null as number | null });
  const streamingServiceRef = useRef<StreamingServiceLike | null>(null);
  const onFlushRef = useRef(onFlush);
  onFlushRef.current = onFlush;
  const connectionStateHandlerRef = useRef<((state: StreamingConnectionState) => void) | null>(null);
  
  const metamodelService = MetamodelService.getInstance();
  const columnConfigService = ColumnConfigService.getInstance();
  const stateService = BlotterStateService.getInstance();

  // The rolling-window cap (SPEC-0054) bounds the store; a lower cap evicts at once.
  useEffect(() => {
    storeRef.current.setCap(maxRows);
  }, [maxRows]);

  /**
   * Applies what changed since the last frame (SPEC-0057): one grid transaction, then one render
   * for the counters. Without a grid yet, the store keeps the delta until the grid is ready.
   */
  const flush = useCallback(() => {
    framePendingRef.current = false;
    const store = storeRef.current;
    if (heldRef.current) {
      // Paused: only the counters move. Hidden: nothing to show at all.
      if (activeRef.current) {
        setView({
          rowCount: store.size,
          eventCount: eventCountRef.current,
          lastEventTime: lastEventTimeRef.current,
          pending: eventCountRef.current - eventCountAtHoldRef.current,
          total: matchingTotal(),
        });
      }
      return;
    }
    const api = gridApiRef.current;
    if (api) {
      const delta = store.takeDelta();
      const changed = delta.add.length > 0 || delta.update.length > 0 || delta.remove.length > 0;
      // AG Grid returns nothing when it cannot apply a transaction (e.g. its module is not
      // registered): then nothing reached the grid, and the load harness must not count it.
      if (changed && !api.applyTransaction(delta)) {
        // The grid holds what it held: the store puts the delta back for the next flush.
        store.rejectLastDelta();
        console.error('[StreamingBlotter] The grid did not apply the transaction; are the AG Grid modules registered?');
      } else {
        onFlushRef.current?.(eventCountRef.current);
      }
      if (snapshotShownPendingRef.current) {
        snapshotShownPendingRef.current = false;
        recordSnapshotShown(domainObject, subscribeStartRef.current, store.size);
      }
    }
    setView({
      rowCount: store.size, eventCount: eventCountRef.current, lastEventTime: lastEventTimeRef.current,
      pending: 0, total: matchingTotal(),
    });
    // matchingTotal reads refs only.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [domainObject]);

  /** At most one flush per frame, however many events arrive. A hidden blotter schedules none: it
   *  catches up in one flush when shown (the hold effect). */
  const requestFlush = useCallback(() => {
    if (heldRef.current && !activeRef.current) {
      return;
    }
    if (!framePendingRef.current) {
      framePendingRef.current = true;
      scheduleFrame(flush);
    }
  }, [flush]);

  const clearQuietTimer = useCallback(() => {
    if (snapshotQuietTimerRef.current !== null) {
      clearTimeout(snapshotQuietTimerRef.current);
      snapshotQuietTimerRef.current = null;
    }
  }, []);

  /** Neither a next try nor a subscription waiting to count as working (SPEC-0174). */
  const clearRecoveryTimers = useCallback(() => {
    [retryTimerRef, openTimerRef].forEach(timer => {
      if (timer.current !== null) {
        clearTimeout(timer.current);
        timer.current = null;
      }
    });
  }, []);

  const resetCounters = useCallback(() => {
    eventCountRef.current = 0;
    eventCountAtHoldRef.current = 0;
    lastEventTimeRef.current = null;
    snapshotTotalRef.current = null;
    enteredLessLeftRef.current = 0;
    snapshotCompleteRef.current = false;
    notInTotalRef.current.clear();
  }, []);

  /** A subscription for something else starts from no rows and no events. */
  const resetRows = useCallback(() => {
    storeRef.current.clear();
    resetCounters();
    snapshotShownPendingRef.current = false;
    requestFlush();
  }, [requestFlush, resetCounters]);

  /** The counters of an earlier subscription give way to this one's, and so do its rows (SPEC-0174). */
  const takeOver = useCallback(() => {
    if (!replacingRef.current) return;
    replacingRef.current = false;
    resetCounters();
    eventCountRef.current = arrivedRef.current.events;
    lastEventTimeRef.current = arrivedRef.current.lastEventTime;
    // With a snapshot the store swaps the rows itself, when the snapshot ends.
    if (!storeRef.current.inSnapshot) {
      storeRef.current.clear();
    }
  }, [resetCounters]);

  /** This subscription works: its rows are live, and a later end waits from the first delay again. */
  const delivered = useCallback(() => {
    if (deliveredRef.current) return;
    deliveredRef.current = true;
    attemptRef.current = 0;
    clearRecoveryTimers();
    takeOver();
    setNotLive(null);
    requestFlush();
  }, [clearRecoveryTimers, takeOver, requestFlush]);

  /**
   * The snapshot is over: its end marker arrived (with the server's matching count), or a live event
   * did, from a server without the marker. Its rows reach the grid in one transaction (AC-5).
   */
  const endSnapshot = useCallback((matching?: number) => {
    clearQuietTimer();
    const store = storeRef.current;
    if (store.inSnapshot) {
      takeOver();
      store.endSnapshot();
      snapshotShownPendingRef.current = true;
      setLoading(false);
    }
    // The marker's count is always taken, even after the quiet fallback already showed the snapshot.
    if (matching !== undefined) {
      snapshotTotalRef.current = matching;
      // By the limit, not by the rows held: a row may slip between two pages of the snapshot.
      snapshotCompleteRef.current = matching <= Math.min(store.capacity, SERVER_SNAPSHOT_LIMIT);
    }
    requestFlush();
  }, [requestFlush, clearQuietTimer, takeOver]);

  // Get row ID for AG Grid (enables efficient updates): the row's business key
  const getRowId = useCallback((params: GetRowIdParams) => {
    return rowIdOf(domainObject, params.data);
  }, [domainObject]);

  // Initialize streaming service with config
  useEffect(() => {
    const initService = async () => {
      // Resolve streaming URL: explicit prop > backend config > default
      let wsUrl = streamingUrl;
      if (!wsUrl && !streamingServiceProp) {
        try {
          const config = await ConfigService.getConfig();
          wsUrl = config.streamingUrl || DEFAULT_STREAMING_URL;
        } catch (e) {
          console.warn('[StreamingBlotter] Failed to get config, using default URL');
          wsUrl = DEFAULT_STREAMING_URL;
        }
      }

      const service = streamingServiceProp ?? RSocketStreamingService.getInstance({ wsUrl });
      streamingServiceRef.current = service;

      // Resolve the rolling-window limit: explicit prop > backend config > default
      if (maxRowsProp !== undefined) {
        setMaxRows(maxRowsProp);
      } else {
        try {
          await ConfigService.getConfig();
          setMaxRows(getMaxStreamingRows());
        } catch (e) {
          console.warn('[StreamingBlotter] Failed to get config for maxStreamingRows, using default');
          setMaxRows(DEFAULT_MAX_STREAMING_ROWS);
        }
      }

      const handleConnectionStateChange = (state: StreamingConnectionState) => {
        const previous = lastConnectionStateRef.current;
        lastConnectionStateRef.current = state;
        setConnectionState(state);
        // The shared connection came back (another blotter's Connect, or a reconnect): a stream that
        // died with the old connection, or one the user disconnected here, subscribes again, so the
        // status never shows Connected over an idle blotter (SPEC-0056). A Connect in this blotter
        // re-subscribes by itself.
        const subscription = subscriptionRef.current;
        const streamDead = (subscription !== null && !subscription.isActive()) || needsResubscribeRef.current;
        if (state === 'connected' && previous !== undefined && previous !== 'connected' && streamDead
            && !reconnectingRef.current && !refusedRef.current) {
          needsResubscribeRef.current = false;
          setReconnectTick(t => t + 1);
        }
        if (state === 'error') {
          setError('Connection to streaming server failed');
        } else if (state === 'connected') {
          setError(null);
        }
      };

      connectionStateHandlerRef.current = handleConnectionStateChange;
      service.addConnectionStateListener(handleConnectionStateChange);
      // The connection is shared: a blotter mounted after a tab or mode switch joins it as it is,
      // so take its current state now instead of waiting for a change that may never come (SPEC-0056).
      handleConnectionStateChange(service.getConnectionState());
      setServiceReady(true);
    };

    initService();

    return () => {
      // Remove the exact handler that was registered (fixes listener leak)
      const service = streamingServiceRef.current;
      const handler = connectionStateHandlerRef.current;
      if (service && handler) {
        service.removeConnectionStateListener(handler);
      }
      connectionStateHandlerRef.current = null;
    };
  }, [streamingUrl, streamingServiceProp]);

  // Initialize metadata and restore state
  useEffect(() => {
    const initializeBlotter = async () => {
      try {
        await metamodelService.getMetamodelAsync(domainObject);
        const metadata = metamodelService.getMetamodel(domainObject);
        
        // Try to restore saved state from base domain object state
        const savedState = stateService.getState(domainObject);
        
        // Each part on its own: without columns that can be read, the filter still holds (SPEC-0171).
        setVisibleColumns(savedState?.visibleColumns.length ? savedState.visibleColumns : metadata.defaultColumns);
        if (savedState) setFilters(savedState.filters);
        
        setInitialized(true);
      } catch (err: any) {
        setError(err.message);
      }
    };

    initializeBlotter();
  }, [domainObject]);

  // Shown again: take the columns and filters the paging blotter may have saved meanwhile
  // (SPEC-0056). Only differing values are applied, so an unchanged filter does not re-subscribe.
  const activeRef = useRef(active);
  useEffect(() => {
    const wasActive = activeRef.current;
    activeRef.current = active;
    if (!active || wasActive || !initialized) return;
    const savedState = stateService.getState(domainObject);
    if (savedState) {
      if (savedState.visibleColumns.length > 0 && JSON.stringify(savedState.visibleColumns) !== JSON.stringify(visibleColumns)) {
        setVisibleColumns(savedState.visibleColumns);
      }
      if (!sameFilters(filters, savedState.filters)) {
        setFilters(savedState.filters);
      }
    }
    // Only the transition matters; the current columns and filters are compared, not watched.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [active]);

  // Hold the grid while paused or hidden; release it with one catch-up flush (SPEC-0057 AC-7).
  useEffect(() => {
    const wasHeld = heldRef.current;
    heldRef.current = paused || !active;
    if (!wasHeld && heldRef.current) {
      eventCountAtHoldRef.current = eventCountRef.current;
    } else if (wasHeld && !heldRef.current) {
      requestFlush();
    }
  }, [paused, active, requestFlush]);

  // Save state when it changes (use same key as REST blotter for shared state), only while shown:
  // a hidden blotter's copy may be stale (SPEC-0056).
  // Only filters and columns are written: the streaming blotter has no paging, so
  // writing pageSize/currentPage here would clobber the REST blotter's persisted values.
  useEffect(() => {
    if (initialized && activeRef.current && persistState) {
      const saved = stateService.getState(domainObject);
      stateService.saveState(domainObject, {
        filters,
        visibleColumns,
        sortModel: saved?.sortModel || [],
        pageSize: saved?.pageSize || 0,
        // The page belongs to the filter it was reached with (SPEC-0171).
        currentPage: saved && sameFilters(filters, saved.filters) ? saved.currentPage : 0,
      });
    }
  }, [filters, visibleColumns, domainObject, initialized, persistState]);

  // Connect and subscribe when initialized, service ready, or filters change
  useEffect(() => {
    if (!initialized || !serviceReady || !streamingServiceRef.current) return;
    // This run subscribes, so a connect it makes is not "the connection came back" (SPEC-0056);
    // a run superseded while awaiting the connection does not subscribe at all.
    needsResubscribeRef.current = false;
    refusedRef.current = false;
    deliveredRef.current = false;
    const store = storeRef.current;
    let cancelled = false;
    let ended = false;

    /** The stream ended, with an error or without (SPEC-0174): the rows stay, marked as not live. */
    const streamEnded = (reason: string, refused: boolean) => {
      if (cancelled || ended) return;
      ended = true;
      clearQuietTimer();
      clearRecoveryTimers();
      store.abandonSnapshot();
      replacingRef.current = false;
      setLoading(false);
      setNotLive({ reason, refused });
      refusedRef.current = refused;
      if (refused) return;
      attemptRef.current++;
      retryTimerRef.current = setTimeout(() => {
        retryTimerRef.current = null;
        // Without the connection, its return subscribes (see handleConnectionStateChange).
        if (streamingServiceRef.current?.getConnectionState() === 'connected') {
          setReconnectTick(t => t + 1);
        }
      }, backoffDelay(attemptRef.current, RETRY_BASE_MS));
      needsResubscribeRef.current = true;
    };
    const callbacks = {
      onError: (err: Error & { code?: number }) => {
        console.error('[StreamingBlotter] Stream error:', err);
        streamEnded(err.message, isRefusedFilter(err));
      },
      onComplete: () => streamEnded('The server ended the stream', false),
      onOpen: () => {
        // Without a snapshot, a quiet market sends nothing, so a stream that stays open counts as working.
        if (cancelled || ended || includeSnapshot) return;
        openTimerRef.current = setTimeout(delivered, RETRY_BASE_MS);
      },
      onConnectionStateChange: setConnectionState,
    };

    const connectAndSubscribe = async () => {
      const service = streamingServiceRef.current!;

      setLoading(true);
      setError(null);
      const rowsFor = rowsForRef.current;
      const sameRows = rowsFor !== null && rowsFor.includeSnapshot === includeSnapshot
        && sameFilters(rowsFor.filters, filters);
      rowsForRef.current = { filters, includeSnapshot };
      snapshotShownEarlyRef.current = false;
      if (sameRows) {
        // The rows on screen stay until this subscription delivers; they are not live before that.
        replacingRef.current = store.size > 0;
        arrivedRef.current = { events: 0, lastEventTime: null };
        setNotLive(was => was ?? { reason: null, refused: false });
      } else {
        attemptRef.current = 0;
        setNotLive(was => was && { reason: null, refused: false });
      }
      if (!replacingRef.current) {
        resetRows();
      }

      try {
        // Connect if not connected
        if (service.getConnectionState() !== 'connected') {
          await service.connect();
        }
        if (cancelled) return;

        // Create filter from UI filters. The server sends at most as many snapshot rows as the
        // blotter keeps, the newest (SPEC-0057).
        const streamFilter: StreamFilter = service.convertToStreamFilter(
          filters, includeSnapshot, store.capacity);
        if (includeSnapshot) {
          store.beginSnapshot({ replace: replacingRef.current });
          subscribeStartRef.current = performance.now();
          markPerformance(`oms:subscribe:${domainObject}`);
        }

        // Subscribe to order events
        if (domainObject === 'Order') {
          subscriptionRef.current = service.subscribeToOrders(streamFilter, {
            ...callbacks, onNext: event => { if (!cancelled) handleOrderEvent(event); },
          });
        } else if (domainObject === 'Execution') {
          subscriptionRef.current = service.subscribeToExecutions(streamFilter, {
            ...callbacks, onNext: event => { if (!cancelled) handleExecutionEvent(event); },
          });
        }

        // With a snapshot, "Loading snapshot..." stays until its end marker.
        if (!includeSnapshot) {
          setLoading(false);
        }
      } catch (err: any) {
        if (cancelled) return;
        // Subscribe when the shared connection comes back (SPEC-0056).
        needsResubscribeRef.current = true;
        setError(err.message);
        setLoading(false);
      }
    };

    connectAndSubscribe();

    return () => {
      cancelled = true;
      clearRecoveryTimers();
      clearQuietTimer();
      store.abandonSnapshot();
      replacingRef.current = false;
      if (subscriptionRef.current) {
        subscriptionRef.current.unsubscribe();
        subscriptionRef.current = null;
      }
    };
  }, [initialized, serviceReady, filters, includeSnapshot, domainObject, reconnectTick, resetRows]);

  /** Remembers why a row is not in M, the oldest forgotten first. */
  const noteNotInTotal = useCallback((key: string, reason: 'left' | 'uncounted') => {
    const notInTotal = notInTotalRef.current;
    notInTotal.set(key, reason);
    if (notInTotal.size > MAX_ROWS_NOT_IN_TOTAL) {
      notInTotal.delete(notInTotal.keys().next().value as string);
    }
  }, []);

  /** Counts an event. A live one says that the snapshot, if there was one, is over and the stream works. */
  const countEvent = useCallback((isSnapshot: boolean) => {
    if (!isSnapshot) {
      if (storeRef.current.inSnapshot) {
        endSnapshot(); // from a server without the marker
      }
      delivered();
    }
    const now = Date.now();
    if (replacingRef.current) {
      arrivedRef.current.events++;
      arrivedRef.current.lastEventTime = now;
    } else {
      eventCountRef.current++;
      lastEventTimeRef.current = now;
    }
  }, [endSnapshot, delivered]);

  /**
   * One row from the stream: a snapshot row is held back until the snapshot ends (SPEC-0057). A live
   * row that came to match since the snapshot adds to M in "Showing N of M": one created on the server
   * since (`isNewRow`), one seen leaving, or any row not held when every match is known (SPEC-0169).
   */
  const takeRow = useCallback((isSnapshot: boolean, key: string, row: any, isNewRow: boolean) => {
    const store = storeRef.current;
    countEvent(isSnapshot);
    if (isSnapshot && !store.inSnapshot && snapshotShownEarlyRef.current) {
      // A late snapshot row (see RowStore.putOldest): older than everything shown.
      store.putOldest(key, row);
      requestFlush();
      return;
    }
    if (isSnapshot && store.inSnapshot) {
      store.putSnapshot(key, row);
      // A server without the SNAPSHOT_END marker, in a quiet market, would leave the snapshot
      // unshown until the next live event: show it once no snapshot row has come for a while. A
      // recovery has rows to show meanwhile, and half a snapshot must not replace them (SPEC-0174).
      clearQuietTimer();
      if (replacingRef.current) {
        return;
      }
      snapshotQuietTimerRef.current = setTimeout(() => {
        snapshotShownEarlyRef.current = true;
        endSnapshot();
      }, SNAPSHOT_QUIET_MS);
      return;
    }
    // A row already held is an update (a Kafka redelivery, say), not a new one: the server no longer
    // drops redeliveries between snapshots (SPEC-0071).
    // One that only made room for others is as counted, or not, as it was.
    if (!isSnapshot && !store.has(key) && !store.wasEvicted(key)) {
      const isLeft = notInTotalRef.current.get(key) === 'left';
      if (isNewRow || isLeft || (snapshotCompleteRef.current && !store.forgotEvicted)) {
        enteredLessLeftRef.current++;
        notInTotalRef.current.delete(key);
      } else {
        noteNotInTotal(key, 'uncounted');
      }
    }
    store.put(key, row);
    requestFlush();
  }, [requestFlush, endSnapshot, noteNotInTotal, countEvent, clearQuietTimer]);

  /** The server says this row no longer matches the filter (SPEC-0169): it goes with the next flush. */
  const dropRow = useCallback((key: string) => {
    const store = storeRef.current;
    countEvent(false);
    store.remove(key);
    // The server sends this only for a row it sent, so it is in M unless noted otherwise.
    if (!notInTotalRef.current.delete(key)) {
      enteredLessLeftRef.current--;
      noteNotInTotal(key, 'left');
    }
    requestFlush();
  }, [requestFlush, noteNotInTotal, countEvent]);

  /** The end marker: the snapshot is complete, and what follows is live. */
  const handleSnapshotEnd = useCallback((matching?: number) => {
    endSnapshot(matching);
    delivered();
  }, [endSnapshot, delivered]);

  const handleOrderEvent = useCallback((event: OrderEvent) => {
    if (event.eventType === 'SNAPSHOT_END') {
      handleSnapshotEnd(event.snapshotTotal);
      return;
    }
    if (event.eventType === 'LEAVE') {
      dropRow(event.orderId);
      return;
    }
    const order = RSocketStreamingService.normalizeOrderEvent(event);
    const orderId = order.orderId || order.id;
    
    if (!orderId) {
      console.warn('[StreamingBlotter] Order event missing orderId:', event);
      return;
    }

    // Updated cells flash through the column default enableCellChangeFlash when the grid applies
    // the update, so there is no per-event flash.
    // An order's first event version is its creation (`OrderEventAppender`: version = txNr + 1).
    takeRow(event.eventType === 'SNAPSHOT', orderId, order, event.eventId === 1);
  }, [takeRow, dropRow, handleSnapshotEnd]);

  const handleExecutionEvent = useCallback((event: ExecutionEvent) => {
    const execution = event.execution;

    if (event.eventType === 'SNAPSHOT_END') {
      handleSnapshotEnd(event.snapshotTotal);
      return;
    }
    if (event.eventType === 'LEAVE') {
      dropRow(rowIdOf('Execution', event));
      return;
    }
    if (!execution || !execution.execId || !execution.orderId) {
      console.warn('[StreamingBlotter] Execution event missing orderId or execId:', event);
      return;
    }

    // Keyed like the grid rows: execId is unique per order only
    // A live fill is a new row unless it is already shown: the server drops what the snapshot showed
    // (SPEC-0057), takeRow skips keys already held (a redelivery, SPEC-0071). A bust or a correction
    // changes a fill that existed before (SPEC-0169).
    const isNewFill = execution.status !== 'BUSTED' && execution.status !== 'CORRECTED';
    takeRow(event.eventType === 'SNAPSHOT', rowIdOf('Execution', execution), execution, isNewFill);
  }, [takeRow, dropRow, handleSnapshotEnd]);

  const onGridReady = useCallback((params: GridReadyEvent) => {
    gridApiRef.current = params.api;
    // Columns fit the grid's width (autoSizeStrategy, SPEC-0058); auto-sizing here would size them
    // to the headers of a grid with no rows yet.
    // Rows that arrived before the grid existed
    flush();
  }, [flush]);

  const onRowDoubleClicked = useCallback((event: RowDoubleClickedEvent) => {
    setSelectedItem(event.data);
    setShowDetailModal(true);
  }, []);

  // Enter on a focused row opens its details, like a double click (SPEC-0059)
  const onCellKeyDown = useCallback((event: CellKeyDownEvent) => {
    if ((event.event as KeyboardEvent | undefined)?.key === 'Enter' && event.data) {
      setSelectedItem(event.data);
      setShowDetailModal(true);
    }
  }, []);

  useShortcuts(active, {
    f: () => setShowFilterBuilder(true),
    c: () => setShowColumnSelector(true),
    p: () => setPaused(p => !p),
  });

  const handleApplyFilters = (newFilters: FilterCondition[]) => {
    setFilters(newFilters);
    setShowFilterBuilder(false);
  };

  const handleApplyColumns = (newColumns: string[]) => {
    // A live selection keeps the history-only columns of the saved choice in place (SPEC-0056).
    setVisibleColumns(mergeLiveSelection(domainObject, visibleColumns, newColumns));
    setShowColumnSelector(false);
  };

  const handleReconnect = async () => {
    if (streamingServiceRef.current) {
      reconnectingRef.current = true;
      streamingServiceRef.current.disconnect();
      try {
        await streamingServiceRef.current.connect();
        // Re-subscribe: the subscribe effect re-runs on the tick change
        needsResubscribeRef.current = false;
        setReconnectTick(t => t + 1);
      } catch (err) {
        console.error('[StreamingBlotter] Reconnect failed:', err);
      } finally {
        reconnectingRef.current = false;
      }
    }
  };

  /** This blotter only; the shared connection is up (SPEC-0174). */
  const handleRetry = () => {
    attemptRef.current = 0;
    setReconnectTick(t => t + 1);
  };

  const handleDisconnect = () => {
    clearRecoveryTimers();
    // A snapshot that was loading will not end any more; unsubscribing reports nothing.
    clearQuietTimer();
    storeRef.current.abandonSnapshot();
    replacingRef.current = false;
    setLoading(false);
    setNotLive(was => was ?? { reason: null, refused: false });
    if (subscriptionRef.current) {
      subscriptionRef.current.unsubscribe();
      subscriptionRef.current = null;
    }
    // Disconnect closes the shared connection; when any blotter connects it again, this one
    // subscribes again too (SPEC-0056).
    needsResubscribeRef.current = true;
    if (streamingServiceRef.current) {
      streamingServiceRef.current.disconnect();
    }
  };

  const handleAutoSize = () => {
    gridApiRef.current?.autoSizeAllColumns();
  };

  const getConnectionStatusClass = (): string => {
    switch (connectionState) {
      case 'connected': return !notLive ? 'status-connected' : notLive.refused ? 'status-error' : 'status-connecting';
      case 'connecting': 
      case 'reconnecting': return 'status-connecting';
      case 'error': return 'status-error';
      default: return 'status-disconnected';
    }
  };

  // The same column definitions until the columns change (SPEC-0057): the blotter renders once per
  // frame, and new definitions would make AG Grid rebuild its columns every frame, costing frame
  // time and memory. Rows are sorted by transactTime, newest on top, until the user sorts otherwise.
  const visibleColumnsKey = visibleColumns.join(',');
  const columnDefs = useMemo(
    () => (initialized
      ? sortNewestFirst(columnConfigService.getColumnConfig(domainObject, splitColumns(domainObject, visibleColumns).live))
      : []),
    // visibleColumnsKey stands for visibleColumns; the service is a singleton.
    // eslint-disable-next-line react-hooks/exhaustive-deps
    [initialized, domainObject, visibleColumnsKey]
  );

  // The same grid element until one of its inputs changes (SPEC-0057 AC-9): the counters render once
  // per frame, and React skips an identical element, so those renders never reach AG Grid. Row
  // animation is off: under churn every eviction would animate every row below it.
  const grid = useMemo(() => (
    <AgGridReact
      ref={gridRef}
      theme={omsGridTheme}
      rowData={NO_ROWS}
      columnDefs={columnDefs}
      getRowId={getRowId}
      defaultColDef={LIVE_DEFAULT_COL_DEF}
      autoSizeStrategy={FIT_COLUMNS_TO_WIDTH}
      onGridSizeChanged={fitColumnsOnResize}
      onNewColumnsLoaded={fitColumnsOnResize}
      animateRows={false}
      onGridReady={onGridReady}
      onRowDoubleClicked={onRowDoubleClicked}
      onCellKeyDown={onCellKeyDown}
    />
  ), [columnDefs, getRowId, onGridReady, onRowDoubleClicked, onCellKeyDown]);

  if (!initialized) {
    return (
      <div className="blotter-container">
        <div className="loading-overlay">Loading metadata...</div>
      </div>
    );
  }

  // Live mode shows only the columns the stream can fill; the others stay saved for History mode
  // and are named in a note (SPEC-0056).
  const { live: liveColumns, historyOnly } = splitColumns(domainObject, visibleColumns);
  const metadata = metamodelService.getMetamodel(domainObject);
  const connected = connectionState === 'connected';
  // While the connection is down its state says what goes on; the user may have closed it.
  const trying = connected || connectionState === 'connecting' || connectionState === 'reconnecting';
  const historyOnlyNames = historyOnly.map(name => metadata.fields.find(f => f.name === name)?.displayName ?? name);

  return (
    <div className="blotter-container streaming-blotter">
      <BlotterToolbar
        mode="live"
        title={metadata.displayName}
        recordCount={view.rowCount}
        filterCount={filters.length}
        onFilters={() => setShowFilterBuilder(true)}
        onColumns={() => setShowColumnSelector(true)}
        onAutoSize={handleAutoSize}
        status={
          <span className={`streaming-status ${getConnectionStatusClass()}`}>
            <span className="status-dot" aria-hidden="true" />
            {connected && notLive ? 'not live' : connectionState}
          </span>
        }
        actions={
          <>
            <button
              onClick={() => setPaused(p => !p)}
              className={paused ? 'resume-button' : 'pause-button'}
              aria-pressed={paused}
              title={paused ? 'Resume (P)' : 'Pause (P)'}
              aria-keyshortcuts="P"
            >
              <Icon name={paused ? 'play' : 'pause'} />
              {paused ? 'Resume' : 'Pause'}
            </button>
            {connected ? (
              <button onClick={handleDisconnect} className="disconnect-button">
                <Icon name="disconnect" />
                Disconnect
              </button>
            ) : (
              <button onClick={handleReconnect} className="connect-button">
                <Icon name="connect" />
                Connect
              </button>
            )}
            <label className="toolbar-toggle snapshot-toggle">
              <input
                type="checkbox"
                checked={includeSnapshot}
                onChange={(e) => setIncludeSnapshot(e.target.checked)}
              />
              Include Snapshot
            </label>
          </>
        }
      />

      {/* Streaming Info Bar */}
      <div className="streaming-info-bar">
        <span className="event-count">Events: {view.eventCount}</span>
        <span className="showing-count">
          Showing {view.rowCount.toLocaleString('en-US')}
          {view.total !== null && ` of ${view.total.toLocaleString('en-US')}`}
        </span>
        {paused && (
          <span className="paused-note">Paused — {view.pending.toLocaleString('en-US')} updates pending</span>
        )}
        {historyOnly.length > 0 && (
          <span className="history-only-note">History only: {historyOnlyNames.join(', ')}</span>
        )}
        {view.lastEventTime !== null && (
          <span className="last-event">
            Last event: {new Date(view.lastEventTime).toLocaleTimeString()}
          </span>
        )}
        {loading && <span className="loading-indicator">Loading snapshot...</span>}
      </div>

      {/* Error Display */}
      {error && (
        <div className="error-message">
          {error}
          <button onClick={handleReconnect} className="retry-button">Connect</button>
        </div>
      )}

      {/* The stream ended, and no later one has delivered yet (SPEC-0174) */}
      {notLive?.reason && (
        <div className="error-message not-live-note" role="alert">
          {notLive.refused
            ? `${notLive.reason}. Change the filter to continue.`
            : `These rows are not live: ${notLive.reason}.${trying ? ' Trying again.' : ''}`}
          {!notLive.refused && connected && (
            <button onClick={handleRetry} className="retry-button">Retry</button>
          )}
          {!notLive.refused && !connected && !error && (
            <button onClick={handleReconnect} className="retry-button">Connect</button>
          )}
        </div>
      )}

      {/* AG Grid */}
      <div className="blotter-grid">
        {grid}
      </div>

      {/* Modals */}
      {showFilterBuilder && (
        <FilterBuilder
          domainObject={domainObject}
          currentFilters={filters}
          onApply={handleApplyFilters}
          onClose={() => setShowFilterBuilder(false)}
        />
      )}

      {showColumnSelector && (
        <ColumnSelector
          domainObject={domainObject}
          currentColumns={liveColumns}
          availableFields={streamedFieldsOf(domainObject)}
          onApply={handleApplyColumns}
          onClose={() => setShowColumnSelector(false)}
        />
      )}

      {showDetailModal && selectedItem && (
        <DetailModal
          data={selectedItem}
          title={`${domainObject} details`}
          domainObject={domainObject}
          onClose={() => setShowDetailModal(false)}
        />
      )}
    </div>
  );
};

export default StreamingBlotter;
