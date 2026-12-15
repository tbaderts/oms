// OrderExecutions.tsx - The order detail's Executions tab: the order's fills in an AG Grid, each
// opening its own execution detail over the order (SPEC-0125). Streamed fills are added and updated
// live (SPEC-0128).
import React, { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { AgGridReact } from 'ag-grid-react';
import { CellKeyDownEvent, ColDef, GetRowIdParams, RowClickedEvent } from 'ag-grid-community';
import { OMSApiService } from '../services/OMSApiService';
import { dateTimeService } from '../services/DateTimeService';
import { execTypeLabel, formatNumber, formatPrice, ID_COLUMN_WIDTH } from '../services/fieldFormat';
import { rowIdOf } from '../services/rowId';
import { omsGridTheme } from '../theme/agGridTheme';
import { FILLS_DEFAULT_COL_DEF } from '../theme/gridOptions';
import { FIT_COLUMNS_TO_WIDTH, fitColumnsOnResize } from '../theme/gridSizing';
import { Execution } from '../types/types';
import { ExecutionEvent, StreamFilterCondition } from '../types/streaming';
import { useLiveSubscription } from '../hooks/useLiveSubscription';
import { mergeExecution } from '../hooks/useLiveObject';
import DetailModal from './DetailModal';
import EnumCellRenderer from './EnumCellRenderer';
import IdCell from './IdCell';
import Icon from './icons/Icon';
import './OrderExecutions.scss';

interface OrderExecutionsProps {
  /** The order whose executions are shown: its id, and its root when it is a child order. */
  order: { orderId: string; rootOrderId?: string | null };
}

type Load =
  | { status: 'loading' }
  | { status: 'error'; message: string }
  | { status: 'loaded' };

const idColumn = (field: string, headerName: string): ColDef =>
  ({ field, headerName, cellRenderer: IdCell, width: ID_COLUMN_WIDTH, minWidth: ID_COLUMN_WIDTH });

const numberColumn = (field: string, headerName: string, format: (v: number | null | undefined) => string): ColDef =>
  ({ field, headerName, type: 'rightAligned', filter: 'agNumberColumnFilter', valueFormatter: (p) => format(p.value) });

/**
 * The columns of the Executions tab, formatted as the blotters format them (ColumnConfigService).
 * Fixed, not from the metamodel, so the tab needs no metamodel load. Exported for gridModules.test.tsx.
 */
export const ORDER_EXECUTION_COLUMNS: ColDef[] = [
  idColumn('execId', 'Exec ID'),
  idColumn('orderId', 'Order ID'),
  { field: 'symbol', headerName: 'Symbol' },
  {
    field: 'execType', headerName: 'Exec Type', cellRenderer: EnumCellRenderer,
    valueFormatter: (p) => (p.value == null ? '' : execTypeLabel(p.value)),
  },
  numberColumn('lastQty', 'Last Qty', formatNumber),
  numberColumn('lastPx', 'Last Px', formatPrice),
  numberColumn('cumQty', 'Cum Qty', formatNumber),
  numberColumn('leavesQty', 'Leaves Qty', formatNumber),
  numberColumn('avgPx', 'Avg Px', formatPrice),
  { field: 'lastMkt', headerName: 'Last Mkt' },
  {
    field: 'transactTime', headerName: 'Transact Time',
    valueFormatter: (p) => dateTimeService.formatForDisplay(p.value),
  },
];

const getRowId = (params: GetRowIdParams<Execution>) => rowIdOf('Execution', params.data);

/** How long the first fetch waits for the live subscription before going ahead without it. */
const STREAM_WAIT_MS = 1000;

/** Newest first by transact time (SPEC-0131); ISO-8601 UTC strings order as text. */
const newestFirst = (a: Execution, b: Execution) =>
  String(b.transactTime ?? '').localeCompare(String(a.transactTime ?? ''));

/**
 * `rows` with `execution` in it: a new one in its place, newest first, a known one updated unless the
 * update is older (SPEC-0128). The same array when nothing changed.
 */
function upsert(rows: Execution[], execution: Execution): Execution[] {
  const id = rowIdOf('Execution', execution);
  const index = rows.findIndex((row) => rowIdOf('Execution', row) === id);
  if (index < 0) return [...rows, execution].sort(newestFirst);
  const merged = mergeExecution(rows[index], execution) as Execution;
  if (merged === rows[index]) return rows;
  const next = [...rows];
  next[index] = merged;
  return next;
}

/**
 * The order's executions, newest first (a root order's whole tree, a child order's own), fetched when
 * the tab is first shown. A click or Enter on a row opens that execution's details over the order.
 */
const OrderExecutions: React.FC<OrderExecutionsProps> = ({ order }) => {
  const [load, setLoad] = useState<Load>({ status: 'loading' });
  // The last executions loaded: they stay in view while a refresh loads, so nothing flashes.
  const [rows, setRows] = useState<Execution[]>([]);
  const [everLoaded, setEverLoaded] = useState(false);
  // The search's total and how many rows it returned: rows the stream added count on top of it.
  const [loaded, setLoaded] = useState({ total: 0, count: 0 });
  const total = loaded.total + (rows.length - loaded.count);
  const [selected, setSelected] = useState<Execution | null>(null);
  const [attempt, setAttempt] = useState(0);
  const reload = useCallback(() => setAttempt((n) => n + 1), []);

  // A root order's tab shows its whole tree's fills, a child order's its own (as getOrderExecutions).
  const isRoot = !order.rootOrderId || order.rootOrderId === order.orderId;
  const conditions = useMemo<StreamFilterCondition[]>(
    () => [{ field: isRoot ? 'rootOrderId' : 'orderId', operator: 'EQ', value: order.orderId }],
    [isRoot, order.orderId]);
  // Every fill streamed while the tab is open: a load that completes later keeps them.
  const streamedRef = useRef(new Map<string, Execution>());
  useEffect(() => {
    streamedRef.current = new Map();
  }, [order.orderId, order.rootOrderId]);

  const onExecutionEvent = useCallback((event: ExecutionEvent) => {
    const execution = event.execution as Execution | undefined;
    if (event.eventType === 'SNAPSHOT_END' || !execution?.execId) return;
    const ours = isRoot
      ? execution.rootOrderId === order.orderId || execution.orderId === order.orderId
      : execution.orderId === order.orderId;
    if (!ours) return;
    const id = rowIdOf('Execution', execution);
    const known = streamedRef.current.get(id);
    streamedRef.current.set(id, known ? mergeExecution(known, execution) as Execution : execution);
    setRows((current) => upsert(current, execution));
  }, [isRoot, order.orderId]);

  // The first fetch waits for the subscription (or its failure, or STREAM_WAIT_MS), so a fill made
  // between the two is streamed, not lost. A subscription that becomes active after the fetch started
  // (the stream came back, or came late) fetches again: fills made while it was down are not streamed.
  const [fetchAllowed, setFetchAllowed] = useState(false);
  const fetchAllowedRef = useRef(false);
  const allowFetch = useCallback(() => {
    fetchAllowedRef.current = true;
    setFetchAllowed(true);
  }, []);
  useEffect(() => {
    const timer = setTimeout(allowFetch, STREAM_WAIT_MS);
    return () => clearTimeout(timer);
  }, [allowFetch]);

  useLiveSubscription<ExecutionEvent>({
    stream: 'executions',
    conditions,
    includeSnapshot: false,
    onEvent: onExecutionEvent,
    onSubscribed: () => {
      if (fetchAllowedRef.current) reload();
      else allowFetch();
    },
    onUnavailable: allowFetch,
  });

  useEffect(() => {
    if (!fetchAllowed) return;
    let current = true;
    setLoad({ status: 'loading' });
    (async () => {
      try {
        const api = await OMSApiService.getInstance();
        const result = await api.getOrderExecutions(order);
        if (current) {
          const merged = [...streamedRef.current.values()].reduce(upsert, [...result.content].sort(newestFirst));
          setRows(merged);
          setLoaded({ total: result.page?.totalElements ?? result.content.length, count: result.content.length });
          setEverLoaded(true);
          setLoad({ status: 'loaded' });
        }
      } catch (error) {
        if (current) {
          const message = error instanceof Error && error.message ? error.message : 'Could not load executions';
          setLoad({ status: 'error', message });
        }
      }
    })();
    return () => {
      current = false;
    };
    // the order's identity decides what is fetched; a streamed update of its other fields does not
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [order.orderId, order.rootOrderId, attempt, fetchAllowed]);

  const onRowClicked = useCallback((event: RowClickedEvent<Execution>) => {
    if (event.data) setSelected(event.data);
  }, []);

  const onCellKeyDown = useCallback((event: CellKeyDownEvent<Execution>) => {
    const key = (event.event as KeyboardEvent | null | undefined)?.key;
    if (key === 'Enter' && event.data) setSelected(event.data);
  }, []);

  return (
    <section className="order-executions" aria-label="Order executions">
      <div className="order-executions-toolbar">
        <span className="order-executions-title">Executions, newest first</span>
        <button type="button" className="order-executions-refresh" onClick={reload} aria-label="Refresh executions"
          disabled={load.status === 'loading'}>
          <Icon name="refresh" size={14} />
          <span>Refresh</span>
        </button>
      </div>

      {load.status === 'loading' && (
        <p className="order-executions-status" role="status">{everLoaded ? 'Refreshing…' : 'Loading executions…'}</p>
      )}

      {load.status === 'error' && (
        <div className="order-executions-error" role="alert">
          <span>Could not load the executions: {load.message}</span>
          <button type="button" onClick={reload}>Retry</button>
        </div>
      )}

      {load.status === 'loaded' && rows.length === 0 && (
        <p className="order-executions-status">No executions for this order</p>
      )}

      {rows.length > 0 && (
        <>
          {total > rows.length && (
            <p className="order-executions-note">
              {rows.length > loaded.count
                // rows streamed in since the fetch: no longer the first N
                ? `Showing ${rows.length} of ${total} executions`
                : `Showing the newest ${rows.length} of ${total} executions`}
            </p>
          )}
          <div className="order-executions-grid">
            <AgGridReact<Execution>
              theme={omsGridTheme}
              rowData={rows}
              columnDefs={ORDER_EXECUTION_COLUMNS}
              defaultColDef={FILLS_DEFAULT_COL_DEF}
              getRowId={getRowId}
              autoSizeStrategy={FIT_COLUMNS_TO_WIDTH}
              onGridSizeChanged={fitColumnsOnResize}
              onNewColumnsLoaded={fitColumnsOnResize}
              onRowClicked={onRowClicked}
              onCellKeyDown={onCellKeyDown}
            />
          </div>
        </>
      )}

      {selected && (
        <DetailModal data={selected} title="Execution details" domainObject="Execution" onClose={() => setSelected(null)} />
      )}
    </section>
  );
};

export default OrderExecutions;
