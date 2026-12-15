// OrderExecutions.tsx - The order detail's Executions tab: the order's fills in an AG Grid, each
// opening its own execution detail over the order (SPEC-0125).
import React, { useCallback, useEffect, useState } from 'react';
import { AgGridReact } from 'ag-grid-react';
import { CellKeyDownEvent, ColDef, GetRowIdParams, RowClickedEvent } from 'ag-grid-community';
import { OMSApiService } from '../services/OMSApiService';
import { dateTimeService } from '../services/DateTimeService';
import { execTypeLabel, formatNumber, formatPrice, ID_COLUMN_WIDTH } from '../services/fieldFormat';
import { rowIdOf } from '../services/rowId';
import { omsGridTheme } from '../theme/agGridTheme';
import { HISTORY_DEFAULT_COL_DEF } from '../theme/gridOptions';
import { FIT_COLUMNS_TO_WIDTH, fitColumnsOnResize } from '../theme/gridSizing';
import { Execution } from '../types/types';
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

/**
 * The order's executions, oldest first (a root order's whole tree, a child order's own), fetched when
 * the tab is first shown. A click or Enter on a row opens that execution's details over the order.
 */
const OrderExecutions: React.FC<OrderExecutionsProps> = ({ order }) => {
  const [load, setLoad] = useState<Load>({ status: 'loading' });
  // The last executions loaded: they stay in view while a refresh loads, so nothing flashes.
  const [rows, setRows] = useState<Execution[]>([]);
  const [everLoaded, setEverLoaded] = useState(false);
  const [total, setTotal] = useState(0);
  const [selected, setSelected] = useState<Execution | null>(null);
  const [attempt, setAttempt] = useState(0);
  const reload = useCallback(() => setAttempt((n) => n + 1), []);

  useEffect(() => {
    let current = true;
    setLoad({ status: 'loading' });
    (async () => {
      try {
        const api = await OMSApiService.getInstance();
        const result = await api.getOrderExecutions(order);
        if (current) {
          setRows(result.content);
          setTotal(result.page?.totalElements ?? result.content.length);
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
  }, [order.orderId, order.rootOrderId, attempt]);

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
        <span className="order-executions-title">Executions, oldest first</span>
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
            <p className="order-executions-note">{`Showing the first ${rows.length} of ${total} executions`}</p>
          )}
          <div className="order-executions-grid">
            <AgGridReact<Execution>
              theme={omsGridTheme}
              rowData={rows}
              columnDefs={ORDER_EXECUTION_COLUMNS}
              defaultColDef={HISTORY_DEFAULT_COL_DEF}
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
