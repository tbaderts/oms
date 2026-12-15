import React from 'react';
import { act, render, waitFor } from '@testing-library/react';
import Blotter from './Blotter';
import StreamingBlotter from './StreamingBlotter';

// SPEC-0131 AC-5: the executions blotter shows the symbol, in REST and in streaming mode, with the
// default layout oms-core's metamodel serves. Unlike the other blotter tests, the column service is
// the real one, so the columns are those a user without a saved layout gets.

/**
 * oms-core's execution metamodel: MetamodelService.EXECUTION_DEFAULT_COLUMNS and the fields it
 * offers (EXECUTION_FIELDS). A copy, as oms-streaming-service's ExecutionMessageMapperTest keeps
 * one; MetamodelServiceTest pins the original.
 */
const EXECUTION_DEFAULT_COLUMNS = [
  'execId', 'orderId', 'symbol', 'execType', 'lastQty', 'lastPx', 'lastMkt', 'cumQty', 'leavesQty', 'avgPx', 'transactTime',
];
const EXECUTION_METAMODEL = {
  displayName: 'Executions',
  primaryKey: 'execId',
  defaultColumns: EXECUTION_DEFAULT_COLUMNS,
  defaultSort: 'transactTime,DESC',
  fields: [
    ...EXECUTION_DEFAULT_COLUMNS.map((name) => ({
      name,
      displayName: name === 'symbol' ? 'Symbol' : name,
      type: ['lastQty', 'lastPx', 'cumQty', 'leavesQty', 'avgPx'].includes(name) ? 'number'
        : name === 'transactTime' ? 'datetime' : 'string',
      sortable: true,
    })),
    { name: 'securityId', displayName: 'Security Id', type: 'string', sortable: true },
    { name: 'status', displayName: 'Status', type: 'string', sortable: true },
  ],
};

vi.mock('../services/MetamodelService', () => ({
  MetamodelService: {
    getInstance: () => ({
      getMetamodelAsync: async () => EXECUTION_METAMODEL,
      getMetamodel: () => EXECUTION_METAMODEL,
      getFilterableFields: () => [],
    }),
  },
}));
vi.mock('../services/BlotterStateService', () => ({
  BlotterStateService: { getInstance: () => ({ getState: () => null, saveState: () => undefined }) },
}));
vi.mock('../theme/agGridTheme', () => ({ omsGridTheme: {} }));
vi.mock('../services/frameScheduler', () => ({ scheduleFrame: (callback: () => void) => setTimeout(callback, 0) }));

const execution = { id: 1, orderId: 'O-1', execId: 'E-1', symbol: 'AAPL', execType: 'F', lastQty: 100, lastPx: 170.01, transactTime: '2026-12-15T09:00:00Z' };

vi.mock('../services/OMSApiService', () => ({
  OMSApiService: {
    getInstance: async () => ({
      getExecutions: async () => ({ content: [execution], page: { totalElements: 1, totalPages: 1, size: 100, number: 0 } }),
      getOrders: async () => ({ content: [], page: { totalElements: 0, totalPages: 0, size: 100, number: 0 } }),
    }),
  },
}));

// The grid: its props, and for live mode the rows applied through its API.
let mockGridProps: any = null;
let mockLiveRows: any[] = [];
vi.mock('ag-grid-react', async () => {
  const mockReact = await import('react');
  return {
    AgGridReact: (props: any) => {
      mockGridProps = props;
      mockReact.useEffect(() => {
        props.onGridReady?.({
          api: {
            applyTransaction: (t: any) => { mockLiveRows.push(...(t.add || []), ...(t.update || [])); return {}; },
            autoSizeAllColumns: () => undefined,
            sizeColumnsToFit: () => undefined,
            getRowNode: () => undefined,
            flashCells: () => undefined,
          },
        });
      }, []);
      return null;
    },
  };
});

let mockExecutionCallbacks: any = null;
vi.mock('../services/RSocketStreamingService', () => ({
  RSocketStreamingService: {
    getInstance: () => ({
      addConnectionStateListener: () => undefined,
      removeConnectionStateListener: () => undefined,
      getConnectionState: () => 'connected',
      connect: async () => undefined,
      disconnect: () => undefined,
      convertToStreamFilter: (_filters: any, includeSnapshot: boolean) => ({ filters: [], includeSnapshot }),
      subscribeToOrders: () => ({ unsubscribe: () => undefined, isActive: () => true }),
      subscribeToExecutions: (_filter: any, callbacks: any) => {
        mockExecutionCallbacks = callbacks;
        return { unsubscribe: () => undefined, isActive: () => true };
      },
    }),
    normalizeOrderEvent: (event: any) => event.order,
  },
}));
vi.mock('../services/ConfigService', () => ({
  ConfigService: { getConfig: async () => ({ streamingUrl: 'ws://test', maxStreamingRows: 2000 }) },
  DEFAULT_STREAMING_URL: 'ws://test',
  DEFAULT_MAX_STREAMING_ROWS: 2000,
  getMaxStreamingRows: () => 2000,
}));

const columnFields = () => (mockGridProps?.columnDefs ?? []).map((col: any) => col.field);

/** The symbol column as the grid would show it: no formatter or getter that changes the value. */
const expectPlainSymbolColumn = () => {
  const symbol = mockGridProps.columnDefs.find((col: any) => col.field === 'symbol');
  expect(symbol).toMatchObject({ field: 'symbol', headerName: 'Symbol' });
  expect(symbol.valueGetter).toBeUndefined();
  expect(symbol.valueFormatter).toBeUndefined();
  expect(symbol.hide).toBeFalsy();
};

beforeEach(() => {
  mockGridProps = null;
  mockLiveRows = [];
  mockExecutionCallbacks = null;
});

describe('executions blotter symbol (SPEC-0131 AC-5)', () => {
  it('the REST executions blotter shows the symbol', async () => {
    render(<Blotter domainObject="Execution" />);

    await waitFor(() => expect(mockGridProps?.rowData).toHaveLength(1));
    expect(columnFields()).toContain('symbol');
    expectPlainSymbolColumn();
    expect(mockGridProps.rowData[0].symbol).toBe('AAPL');
  });

  it('the live executions blotter shows the symbol', async () => {
    render(<StreamingBlotter domainObject="Execution" />);
    await waitFor(() => expect(mockExecutionCallbacks).not.toBeNull());

    expect(columnFields()).toContain('symbol');
    expectPlainSymbolColumn();
    expect(document.querySelector('.history-only-note')).toBeNull();

    act(() => {
      mockExecutionCallbacks.onNext({
        eventType: 'NEW', execId: 'E-1', orderId: 'O-1', sequenceNumber: 1, timestamp: '', execution,
      });
    });
    await waitFor(() => expect(mockLiveRows).toHaveLength(1));
    expect(mockLiveRows[0].symbol).toBe('AAPL');
  });
});
