import React from 'react';
import { act, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { fakeLiveStream } from '../testing/fakeLiveStream';
import { StreamError } from '../types/streaming';
import StreamingBlotter from './StreamingBlotter';

// AG Grid is stubbed by a fake grid that applies the blotter's transactions (SPEC-0057), keyed with
// the getRowId the blotter hands it; the test reads the rows it holds.
let mockGridProps: any = null;
let mockAutoSizeCalls = 0;
// How often the fake grid rendered: the blotter's per-frame counter renders must not reach it.
let mockGridRenders = 0;
let mockGrid: { rows: Map<string, any>; transactions: any[]; api: any } | null = null;
const mockCreateGrid = (getRowId: (params: any) => string) => {
  const rows = new Map<string, any>();
  const transactions: any[] = [];
  const api = {
    applyTransaction: (t: any) => {
      transactions.push(t);
      (t.remove || []).forEach((data: any) => rows.delete(getRowId({ data })));
      (t.update || []).forEach((data: any) => rows.set(getRowId({ data }), data));
      (t.add || []).forEach((data: any) => rows.set(getRowId({ data }), data));
      return {};
    },
    autoSizeAllColumns: () => { mockAutoSizeCalls++; },
    getRowNode: () => undefined,
    flashCells: () => undefined,
  };
  return { rows, transactions, api };
};
vi.mock('ag-grid-react', async () => {
  const mockReact = await import('react');
  return {
    AgGridReact: (props: any) => {
      mockGridProps = props;
      mockGridRenders++;
      mockReact.useEffect(() => {
        mockGrid = mockCreateGrid(props.getRowId);
        props.onGridReady?.({ api: mockGrid.api });
        // eslint-disable-next-line react-hooks/exhaustive-deps
      }, []);
      return null;
    },
  };
});
/** The rows the fake grid holds, in the order it received them. */
const gridRows = () => Array.from(mockGrid?.rows.values() ?? []);

// Frames: by default each scheduled frame runs on the next tick; a test can hold them and run them
// itself to see what one frame does (SPEC-0057).
let mockManualFrames = false;
let mockFrames: Array<() => void> = [];
vi.mock('../services/frameScheduler', () => ({
  scheduleFrame: (callback: () => void) => {
    if (mockManualFrames) {
      mockFrames.push(callback);
    } else {
      setTimeout(callback, 0);
    }
  },
}));
const runFrames = () => {
  const frames = mockFrames;
  mockFrames = [];
  frames.forEach(frame => frame());
};
vi.mock('../theme/agGridTheme', () => ({ omsGridTheme: {} }));

// Plain functions, not vi.fn: mocks are reset before each test (mockReset in vite.config.mts).
let mockExecutionCallbacks: any = null;
let mockStateListener: ((state: string) => void) | null = null;
// The shared connection: connect and disconnect change its state and tell the listener.
let mockConnectionState = 'connected';
let mockConnectFailures = 0;
let mockSnapshotArgs: boolean[] = [];
let mockStreamFilterArgs: any[] = [];
let mockSnapshotLimits: Array<number | undefined> = [];
const mockSetConnectionState = (state: string) => {
  mockConnectionState = state;
  mockStateListener?.(state);
};
const mockStreamingService = {
  addConnectionStateListener: (listener: (state: string) => void) => { mockStateListener = listener; },
  removeConnectionStateListener: () => undefined,
  getConnectionState: () => mockConnectionState,
  connect: async () => {
    if (mockConnectFailures > 0) {
      mockConnectFailures--;
      throw new Error('connection refused');
    }
    mockSetConnectionState('connected');
  },
  disconnect: () => mockSetConnectionState('disconnected'),
  convertToStreamFilter: (filters: any, includeSnapshot: boolean, snapshotLimit?: number) => {
    mockStreamFilterArgs.push(filters);
    mockSnapshotArgs.push(includeSnapshot);
    mockSnapshotLimits.push(snapshotLimit);
    return { filters: [], includeSnapshot, snapshotLimit };
  },
  subscribeToOrders: (_filter: any, callbacks: any) => {
    mockOrderCallbacks = callbacks;
    mockSubscribeCalls++;
    return { unsubscribe: () => { mockUnsubscribeCalls++; }, isActive: () => mockSubscriptionActive };
  },
  subscribeToExecutions: (_filter: any, callbacks: any) => {
    mockExecutionCallbacks = callbacks;
    mockSubscribeCalls++;
    return { unsubscribe: () => { mockUnsubscribeCalls++; }, isActive: () => mockSubscriptionActive };
  },
};
vi.mock('../services/RSocketStreamingService', () => ({
  RSocketStreamingService: {
    getInstance: () => mockStreamingService,
    normalizeOrderEvent: (event: any) => ({ ...event.order, id: event.order.orderId }),
  },
}));
let mockOrderCallbacks: any = null;
vi.mock('../services/ConfigService', () => ({
  ConfigService: { getConfig: async () => ({ streamingUrl: 'ws://test', maxStreamingRows: mockMaxStreamingRows }) },
  DEFAULT_STREAMING_URL: 'ws://test',
  DEFAULT_MAX_STREAMING_ROWS: 2000,
  getMaxStreamingRows: () => (typeof mockMaxStreamingRows === 'number' && mockMaxStreamingRows > 0 ? mockMaxStreamingRows : 2000),
}));
let mockMaxStreamingRows: number | undefined = 2000;
let mockFilterableFields: any[] = [];
vi.mock('../services/MetamodelService', () => ({
  MetamodelService: {
    getInstance: () => ({
      getMetamodelAsync: async () => undefined,
      getMetamodel: () => ({
        displayName: 'Executions',
        defaultColumns: ['execId', 'orderId'],
        fields: [
          { name: 'execId', displayName: 'Exec Id', type: 'string' },
          { name: 'orderId', displayName: 'Order Id', type: 'string' },
          { name: 'id', displayName: 'Id', type: 'number' },
          { name: 'status', displayName: 'Status', type: 'string' },
        ],
        primaryKey: 'execId',
      }),
      getFilterableFields: () => mockFilterableFields,
    }),
  },
}));
vi.mock('../services/ColumnConfigService', () => ({
  ColumnConfigService: {
    getInstance: () => ({
      getColumnConfig: (_domain: string, columns: string[]) => {
        mockColumnArgs.push(columns);
        return [];
      },
    }),
  },
}));
vi.mock('../services/BlotterStateService', () => ({
  BlotterStateService: {
    getInstance: () => ({
      getState: () => mockSavedState,
      saveState: (_domain: string, state: any) => {
        mockSavedColumns = state.visibleColumns;
        mockSaveCount++;
        mockSavedState = state; // persists like the real service
      },
    }),
  },
}));

const withPx = (event: any, avgPx: number) => ({ ...event, execution: { ...event.execution, avgPx } });
const fill = (orderId: string, execId: string) => ({
  eventType: 'NEW',
  execId,
  orderId,
  orderVersion: 1,
  timestamp: '2026-11-03T10:00:00Z',
  execution: { orderId, execId, avgPx: 10 },
});

let mockUnsubscribeCalls = 0;
let mockSubscribeCalls = 0;
let mockColumnArgs: string[][] = [];
let mockSavedState: any = null;
let mockSavedColumns: string[] | null = null;
let mockSaveCount = 0;
let mockSubscriptionActive = true;

beforeEach(() => {
  mockConnectionState = 'connected';
  mockConnectFailures = 0;
  mockSubscriptionActive = true;
  mockSnapshotArgs = [];
  mockStreamFilterArgs = [];
  mockFilterableFields = [];
  mockSnapshotLimits = [];
  mockOrderCallbacks = null;
});

/** Lets pending connects, subscribes and re-renders finish, so extra subscriptions would show. */
const settle = () => act(async () => { await new Promise(resolve => setTimeout(resolve, 50)); });

// SPEC-0132 AC-3: the live blotter's only filter is Filters (the Filter Builder), sent with the
// subscription; the grid has no column filter of its own.
describe('StreamingBlotter filters (SPEC-0132)', () => {
  beforeEach(() => {
    mockColumnArgs = [];
    mockSavedState = null;
    mockSubscribeCalls = 0;
  });
  const lastStreamFilters = () => mockStreamFilterArgs[mockStreamFilterArgs.length - 1];

  it("subscribes with the Filter Builder's filters (SPEC-0132)", async () => {
    mockFilterableFields = [{ name: 'orderId', displayName: 'Order Id', type: 'string', required: false }];
    mockSavedState = { filters: [{ field: 'transactTime', operation: '__today', value: 'today' }], visibleColumns: ['execId'], sortModel: [], pageSize: 100, currentPage: 1 };
    render(<StreamingBlotter domainObject="Execution" />);

    // The saved Today goes to the subscription as the relative operator; the stream service resolves it.
    await waitFor(() => expect(lastStreamFilters()).toEqual([{ field: 'transactTime', operation: '__today', value: 'today' }]));
    expect(mockGridProps.onFilterChanged).toBeUndefined();

    fireEvent.click(screen.getByRole('button', { name: /^Filters/ }));
    fireEvent.click(screen.getByRole('button', { name: 'Clear All' }));
    fireEvent.change(screen.getByLabelText('Field'), { target: { value: 'orderId' } });
    fireEvent.change(screen.getByLabelText('Operator'), { target: { value: '__like' } });
    fireEvent.change(screen.getByLabelText('Value'), { target: { value: 'O-1' } });
    fireEvent.click(screen.getByRole('button', { name: 'Apply Filters' }));

    await waitFor(() => expect(lastStreamFilters()).toEqual([
      { field: 'orderId', operation: '__like', value: 'O-1', value2: undefined },
    ]));
  });

  // SPEC-0175 AC-6
  it('a One of filter survives a reload', async () => {
    mockFilterableFields = [{ name: 'status', displayName: 'Status', type: 'enum', required: false, filterOperations: ['eq', 'in'],
      enumValues: ['APPLIED', 'BUSTED', 'CORRECTED'].map(value => ({ value, label: value })) }];
    const { unmount } = render(<StreamingBlotter domainObject="Execution" />);
    await waitFor(() => expect(mockSubscribeCalls).toBe(1));
    fireEvent.click(screen.getByRole('button', { name: /^Filters/ }));
    fireEvent.change(screen.getByLabelText('Field'), { target: { value: 'status' } });
    fireEvent.change(screen.getByLabelText('Operator'), { target: { value: '__in' } });
    ['CORRECTED', 'BUSTED'].forEach(name => fireEvent.click(screen.getByRole('checkbox', { name })));
    fireEvent.click(screen.getByRole('button', { name: 'Apply Filters' }));
    const rule = expect.objectContaining({ field: 'status', operation: '__in', value: 'BUSTED,CORRECTED' });
    await waitFor(() => expect(lastStreamFilters()).toEqual([rule]));

    unmount();
    mockStreamFilterArgs = [];
    render(<StreamingBlotter domainObject="Execution" />);
    await waitFor(() => expect(lastStreamFilters()).toEqual([rule]));
    fireEvent.click(screen.getByRole('button', { name: /^Filters/ }));
    const ticked = (screen.getAllByRole('checkbox') as HTMLInputElement[]).filter(box => box.closest('fieldset') && box.checked);
    expect(ticked.map(box => box.closest('label')!.textContent)).toEqual(['BUSTED', 'CORRECTED']);
  });

  // SPEC-0170 AC-8
  it('shows why a filter was refused, and loads the next one', async () => {
    vi.spyOn(console, 'error').mockImplementation(() => {});
    mockFilterableFields = [{ name: 'orderId', displayName: 'Order Id', type: 'string', required: false }];
    const reason = 'Filter not accepted: orderQty LIKE "10": operator not available for this field';
    render(<StreamingBlotter domainObject="Execution" />);
    await waitFor(() => expect(mockSubscribeCalls).toBe(1));

    act(() => mockExecutionCallbacks.onError(new StreamError(reason, 0x301)));
    expect(screen.getByRole('alert').textContent).toBe(`${reason}. Change the filter to continue.`);
    expect(screen.queryByText('Loading snapshot...')).toBeNull();

    fireEvent.click(screen.getByRole('button', { name: /^Filters/ }));
    fireEvent.change(screen.getByLabelText('Field'), { target: { value: 'orderId' } });
    fireEvent.change(screen.getByLabelText('Value'), { target: { value: 'O-1' } });
    fireEvent.click(screen.getByRole('button', { name: 'Apply Filters' }));
    await waitFor(() => expect(mockSubscribeCalls).toBe(2));
    expect(screen.queryByRole('alert')).toBeNull();

    act(() => {
      mockExecutionCallbacks.onNext({ ...fill('O-1', 'E-1'), eventType: 'SNAPSHOT' });
      mockExecutionCallbacks.onNext({ eventType: 'SNAPSHOT_END', snapshotTotal: 1 });
    });
    act(() => runFrames());
    await waitFor(() => expect(document.querySelector('.showing-count')?.textContent).toBe('Showing 1 of 1'));
    expect(screen.queryByRole('alert')).toBeNull();
  });
});

// SPEC-0056 AC-5 and AC-6: live mode shows the columns it can fill; the rest stay saved for History.
describe('StreamingBlotter columns (SPEC-0056)', () => {
  beforeEach(() => {
    mockColumnArgs = [];
    mockSavedState = null;
    mockSavedColumns = null;
  });

  it('live and paging blotters show the same default columns', async () => {
    render(<StreamingBlotter domainObject="Execution" />);

    // The paging blotter shows the metamodel's defaults; the live one asks for exactly the same.
    await waitFor(() => expect(mockColumnArgs[mockColumnArgs.length - 1]).toEqual(['execId', 'orderId']));
    expect(document.querySelector('.history-only-note')).toBeNull();
  });

  it.each(['Order', 'Execution'] as const)('sorts %s rows by transactTime, newest on top, by default', async (domainObject) => {
    render(<StreamingBlotter domainObject={domainObject} />);

    await waitFor(() => expect(mockGridProps?.columnDefs).toBeDefined());
    // The stubbed column service returns no columns, so a hidden transactTime column carries the sort.
    const sortColumns = mockGridProps.columnDefs.filter((col: any) => col.initialSort);
    expect(sortColumns).toEqual([expect.objectContaining({ field: 'transactTime', initialSort: 'desc' })]);
  });

  // The live blotter stays mounted while the paging one is shown; they share the saved choice.
  it('re-reads the shared saved columns when it becomes active, and saves only while active', async () => {
    mockSavedState = { filters: [], visibleColumns: ['execId'], sortModel: [], pageSize: 100, currentPage: 1 };
    const { rerender } = render(<StreamingBlotter domainObject="Execution" active />);
    await waitFor(() => expect(mockColumnArgs[mockColumnArgs.length - 1]).toEqual(['execId']));

    rerender(<StreamingBlotter domainObject="Execution" active={false} />);
    const savesWhileHidden = mockSaveCount;
    mockSavedState = { ...mockSavedState, visibleColumns: ['execId', 'orderId'] }; // changed in paging mode
    rerender(<StreamingBlotter domainObject="Execution" active={false} />);
    expect(mockSaveCount).toBe(savesWhileHidden);

    rerender(<StreamingBlotter domainObject="Execution" active />);
    await waitFor(() => expect(mockColumnArgs[mockColumnArgs.length - 1]).toEqual(['execId', 'orderId']));
  });

  // SPEC-0056 (second review): the filter path of the re-read. An unchanged saved filter does not
  // re-subscribe; one changed in paging mode does.
  it('re-subscribes on activation only when the saved filters changed', async () => {
    mockSubscribeCalls = 0;
    mockSavedState = { filters: [{ field: 'orderId', operation: '__like', value: 'O-1' }], visibleColumns: ['execId'], sortModel: [], pageSize: 100, currentPage: 1 };
    const { rerender } = render(<StreamingBlotter domainObject="Execution" active />);
    await waitFor(() => expect(mockSubscribeCalls).toBe(1));

    rerender(<StreamingBlotter domainObject="Execution" active={false} />);
    rerender(<StreamingBlotter domainObject="Execution" active />);
    await settle();
    expect(mockSubscribeCalls).toBe(1);

    rerender(<StreamingBlotter domainObject="Execution" active={false} />);
    mockSavedState = { ...mockSavedState, filters: [{ field: 'orderId', operation: '__like', value: 'O-2' }] }; // changed in paging mode
    rerender(<StreamingBlotter domainObject="Execution" active />);
    await waitFor(() => expect(mockSubscribeCalls).toBe(2));
  });

  it('hides history-only columns with a note', async () => {
    mockSavedState = { filters: [], visibleColumns: ['execId', 'id', 'orderId', 'status'], sortModel: [], pageSize: 100, currentPage: 1 };
    render(<StreamingBlotter domainObject="Execution" />);

    // status is streamed since SPEC-0071; id stays history-only.
    await waitFor(() => expect(mockColumnArgs[mockColumnArgs.length - 1]).toEqual(['execId', 'orderId', 'status']));
    expect(document.querySelector('.history-only-note')?.textContent).toBe('History only: Id');
    await waitFor(() => expect(mockSavedColumns).toEqual(['execId', 'id', 'orderId', 'status']));

    fireEvent.click(screen.getByRole('button', { name: 'Columns' }));
    const offered = Array.from(document.querySelectorAll('.column-selector-modal .column-item .field-name')).map(e => e.textContent);
    expect(offered).toEqual(['Exec Id', 'Order Id', 'Status']);
  });
});

/** The row ids AG Grid would assign to the rows the blotter currently holds. */
const rowIds = () => Array.from(mockGrid?.rows.keys() ?? []);

describe('StreamingBlotter executions (SPEC-0041)', () => {
  beforeEach(() => {
    mockGridProps = null;
    mockExecutionCallbacks = null;
    mockMaxStreamingRows = 2000;
  });

  const renderAndSubscribe = async () => {
    render(<StreamingBlotter domainObject="Execution" />);
    await waitFor(() => expect(mockExecutionCallbacks).not.toBeNull());
  };

  // AC-5
  it('shows every fill of one order as its own row', async () => {
    await renderAndSubscribe();

    act(() => {
      mockExecutionCallbacks.onNext(fill('O-1', 'E-1'));
      mockExecutionCallbacks.onNext(fill('O-1', 'E-2'));
    });

    await waitFor(() => expect(gridRows()).toHaveLength(2));
    expect(new Set(rowIds()).size).toBe(2);
  });

  // AC-6
  it('keeps fills with the same execId on two orders apart', async () => {
    await renderAndSubscribe();

    act(() => {
      mockExecutionCallbacks.onNext(fill('O-1', 'E-1'));
      mockExecutionCallbacks.onNext(fill('O-2', 'E-1'));
    });

    await waitFor(() => expect(gridRows()).toHaveLength(2));
    expect(new Set(rowIds()).size).toBe(2);
  });
});

describe('StreamingBlotter rolling window (SPEC-0054)', () => {
  beforeEach(() => {
    mockGridProps = null;
    mockExecutionCallbacks = null;
    mockMaxStreamingRows = 2000;
    mockUnsubscribeCalls = 0;
    mockSubscribeCalls = 0;
  });

  const renderAndSubscribe = async () => {
    render(<StreamingBlotter domainObject="Execution" />);
    await waitFor(() => expect(mockExecutionCallbacks).not.toBeNull());
  };

  // AC-1
  it('caps rows at maxStreamingRows, evicting the oldest', async () => {
    mockMaxStreamingRows = 3;
    await renderAndSubscribe();

    act(() => {
      for (let i = 1; i <= 5; i++) {
        mockExecutionCallbacks.onNext(fill(`O-${i}`, `E-${i}`));
      }
    });

    await waitFor(() => expect(gridRows()).toHaveLength(3));
    expect(rowIds()).toEqual(['O-3|E-3', 'O-4|E-4', 'O-5|E-5']);
    // The toolbar record count reflects the window, not the event count
    expect(screen.getByText('3 records')).toBeInTheDocument();
  });

  // AC-2
  it('reads maxStreamingRows from config', async () => {
    mockMaxStreamingRows = 2;
    await renderAndSubscribe();

    act(() => {
      for (let i = 1; i <= 4; i++) {
        mockExecutionCallbacks.onNext(fill(`O-${i}`, `E-${i}`));
      }
    });

    await waitFor(() => expect(gridRows()).toHaveLength(2));
    expect(rowIds()).toEqual(['O-3|E-3', 'O-4|E-4']);
  });

  // AC-2
  it('falls back to the default when config is missing or invalid', async () => {
    mockMaxStreamingRows = undefined;
    await renderAndSubscribe();

    act(() => {
      for (let i = 1; i <= 2001; i++) {
        mockExecutionCallbacks.onNext(fill(`O-${i}`, `E-${i}`));
      }
    });

    await waitFor(() => expect(gridRows()).toHaveLength(2000));
  });

  // SPEC-0057 AC-1: a frame's events reach the grid as one transaction with exactly what changed; the
  // events themselves render nothing, and the grid is never handed all rows.
  it("applies a frame's events as one delta transaction", async () => {
    mockMaxStreamingRows = 300;
    let commits = 0;
    render(
      <React.Profiler id="blotter" onRender={() => { commits++; }}>
        <StreamingBlotter domainObject="Execution" />
      </React.Profiler>
    );
    await waitFor(() => expect(mockExecutionCallbacks).not.toBeNull());
    act(() => {
      for (let i = 1; i <= 20; i++) {
        mockExecutionCallbacks.onNext(fill(`O-${i}`, `S-${i}`));
      }
    });
    await waitFor(() => expect(gridRows()).toHaveLength(20));
    const transactionsBefore = mockGrid!.transactions.length;
    const initialRowData = mockGridProps.rowData;

    mockManualFrames = true;
    try {
      commits = 0;
      act(() => {
        for (let i = 1; i <= 490; i++) {
          mockExecutionCallbacks.onNext(fill(`N-${i}`, `E-${i}`)); // 490 new rows
        }
        for (let i = 1; i <= 10; i++) {
          mockExecutionCallbacks.onNext({ ...fill(`O-${i}`, `S-${i}`), execution: { orderId: `O-${i}`, execId: `S-${i}`, avgPx: 11 } });
        }
      });
      expect(commits).toBe(0);
      expect(mockGrid!.transactions.length).toBe(transactionsBefore);

      act(() => runFrames());
    } finally {
      mockManualFrames = false;
    }

    expect(mockGrid!.transactions.length).toBe(transactionsBefore + 1);
    const transaction = mockGrid!.transactions[transactionsBefore];
    // Cap 300: 500 rows were touched; the 200 oldest are gone. Of the rows the grid held, S-11..S-20
    // went longest without an update and are removed; S-1..S-10 were updated and stay.
    expect(transaction.update.map((r: any) => r.execId)).toEqual(Array.from({ length: 10 }, (_, i) => `S-${i + 1}`));
    expect(transaction.update.every((r: any) => r.avgPx === 11)).toBe(true);
    expect(transaction.remove.map((r: any) => r.execId).sort()).toEqual(Array.from({ length: 10 }, (_, i) => `S-${i + 11}`).sort());
    expect(transaction.add).toHaveLength(290);
    expect(transaction.add[0].execId).toBe('E-201');
    expect(gridRows()).toHaveLength(300);
    expect(commits).toBeLessThanOrEqual(1);
    expect(screen.getByText('300 records')).toBeInTheDocument();
    expect(screen.getByText('Events: 520')).toBeInTheDocument();
    // AG Grid shows its loading overlay and renders no rows until it is given rowData once; the
    // blotter gives it one empty array, the same on every render, and feeds rows by transaction only.
    expect(mockGridProps.rowData).toEqual([]);
    expect(mockGridProps.rowData).toBe(initialRowData);
  });

  // SPEC-0057 AC-5: the snapshot (at most maxStreamingRows, newest first) is held back until its end
  // marker, then reaches the grid in one transaction, oldest first.
  it('adds the snapshot in one transaction at its end', async () => {
    mockMaxStreamingRows = 3;
    const info = vi.spyOn(console, 'info').mockImplementation(() => undefined);
    await renderAndSubscribe();
    expect(mockSnapshotLimits[mockSnapshotLimits.length - 1]).toBe(3);
    const transactionsBefore = mockGrid!.transactions.length;

    act(() => {
      ['S4', 'S3', 'S2', 'S1'].forEach(id => // newest first; S1 is beyond the cap
        mockExecutionCallbacks.onNext({ ...fill(`O-${id}`, id), eventType: 'SNAPSHOT' }));
    });
    await settle();
    expect(gridRows()).toHaveLength(0);
    expect(mockGrid!.transactions.slice(transactionsBefore).every((t: any) => t.add.length === 0)).toBe(true);

    act(() => mockExecutionCallbacks.onNext({ eventType: 'SNAPSHOT_END', snapshotTotal: 8300 }));
    await waitFor(() => expect(gridRows()).toHaveLength(3));

    const adds = mockGrid!.transactions.slice(transactionsBefore).filter((t: any) => t.add.length > 0);
    expect(adds).toHaveLength(1);
    expect(adds[0].add.map((r: any) => r.execId)).toEqual(['S2', 'S3', 'S4']);
    expect(screen.getByText('3 records')).toBeInTheDocument();
    expect(info.mock.calls.some(call => /Execution snapshot shown: 3 rows/.test(String(call[0])))).toBe(true);
    info.mockRestore();
  });

  // SPEC-0057 AC-5, an older server without the marker: the first live event ends the snapshot.
  it('a live event ends a snapshot that has no end marker', async () => {
    await renderAndSubscribe();

    act(() => {
      mockExecutionCallbacks.onNext({ ...fill('O-1', 'S1'), eventType: 'SNAPSHOT' });
      mockExecutionCallbacks.onNext(fill('O-2', 'L1'));
    });

    await waitFor(() => expect(rowIds()).toEqual(['O-1|S1', 'O-2|L1']));
  });

  // SPEC-0057 AC-5, an older server without the marker and no live events (a quiet market): the
  // snapshot is shown once no snapshot row has arrived for a while.
  it('shows a snapshot without an end marker once it goes quiet', async () => {
    await renderAndSubscribe();

    act(() => {
      mockExecutionCallbacks.onNext({ ...fill('O-2', 'S2'), eventType: 'SNAPSHOT' });
      mockExecutionCallbacks.onNext({ ...fill('O-1', 'S1'), eventType: 'SNAPSHOT' });
    });
    await settle();
    expect(gridRows()).toHaveLength(0);

    await waitFor(() => expect(rowIds()).toEqual(['O-1|S1', 'O-2|S2']), { timeout: 3000 });
    expect(document.querySelector('.showing-count')?.textContent).toBe('Showing 2');
  });

  // SPEC-0057 (review): a page of the order snapshot can take longer than the quiet fallback
  // (1 s). The snapshot is then shown early; the rows that come later are older than those shown and
  // must not evict them, and the late marker still sets M.
  it('a late marker and late rows after the quiet fallback keep the newest rows and M', async () => {
    mockMaxStreamingRows = 3;
    await renderAndSubscribe();
    const showing = () => document.querySelector('.showing-count')?.textContent;

    act(() => {
      mockExecutionCallbacks.onNext({ ...fill('O-5', 'S5'), eventType: 'SNAPSHOT' }); // newest first
      mockExecutionCallbacks.onNext({ ...fill('O-4', 'S4'), eventType: 'SNAPSHOT' });
    });
    await waitFor(() => expect(gridRows()).toHaveLength(2), { timeout: 3000 }); // the quiet fallback

    act(() => {
      ['S3', 'S2', 'S1'].forEach(id => mockExecutionCallbacks.onNext({ ...fill(`O-${id.slice(1)}`, id), eventType: 'SNAPSHOT' }));
      mockExecutionCallbacks.onNext({ eventType: 'SNAPSHOT_END', snapshotTotal: 8300 });
    });

    await waitFor(() => expect(showing()).toBe('Showing 3 of 8,300'));
    expect(rowIds().sort()).toEqual(['O-3|S3', 'O-4|S4', 'O-5|S5']);
  });

  it('asks for no snapshot rows when the snapshot is off', async () => {
    await renderAndSubscribe();
    fireEvent.click(screen.getByLabelText('Include Snapshot'));
    await waitFor(() => expect(mockSnapshotArgs[mockSnapshotArgs.length - 1]).toBe(false));

    act(() => mockExecutionCallbacks.onNext(fill('O-1', 'L1')));
    await waitFor(() => expect(rowIds()).toEqual(['O-1|L1']));
  });

  // SPEC-0057 AC-7: Pause freezes the grid while events keep arriving into the bounded store; Resume
  // shows each row's latest state in one transaction.
  it('pause holds the grid and resume applies the latest state', async () => {
    await renderAndSubscribe();
    act(() => mockExecutionCallbacks.onNext(withPx(fill('O-1', 'E-1'), 10)));
    await waitFor(() => expect(gridRows()).toHaveLength(1));

    fireEvent.click(screen.getByRole('button', { name: 'Pause' }));
    const transactionsAtPause = mockGrid!.transactions.length;
    act(() => {
      mockExecutionCallbacks.onNext(withPx(fill('O-1', 'E-1'), 11));
      mockExecutionCallbacks.onNext(withPx(fill('O-1', 'E-1'), 12));
      mockExecutionCallbacks.onNext(withPx(fill('O-1', 'E-1'), 13));
      mockExecutionCallbacks.onNext(withPx(fill('O-2', 'E-2'), 20));
    });
    await waitFor(() => expect(document.querySelector('.paused-note')?.textContent).toBe('Paused — 4 updates pending'));
    await settle();
    expect(mockGrid!.transactions.length).toBe(transactionsAtPause);
    expect(gridRows().map((r: any) => r.avgPx)).toEqual([10]);

    fireEvent.click(screen.getByRole('button', { name: 'Resume' }));
    await waitFor(() => expect(gridRows().map((r: any) => r.avgPx)).toEqual([13, 20]));
    expect(mockGrid!.transactions.length).toBe(transactionsAtPause + 1);
    expect(document.querySelector('.paused-note')).toBeNull();
    expect(screen.getByRole('button', { name: 'Pause' })).toBeTruthy();
  });

  it('stays within the cap while paused', async () => {
    mockMaxStreamingRows = 5;
    await renderAndSubscribe();
    fireEvent.click(screen.getByRole('button', { name: 'Pause' }));

    act(() => {
      for (let i = 1; i <= 1000; i++) {
        mockExecutionCallbacks.onNext(fill(`O-${i}`, `E-${i}`));
      }
    });
    await waitFor(() => expect(document.querySelector('.paused-note')?.textContent).toBe('Paused — 1,000 updates pending'));
    expect(screen.getByText('5 records')).toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: 'Resume' }));
    await waitFor(() => expect(rowIds()).toEqual(['O-996|E-996', 'O-997|E-997', 'O-998|E-998', 'O-999|E-999', 'O-1000|E-1000']));
  });

  // SPEC-0057 (review): a hidden blotter does not even schedule frames for its events.
  it('a hidden blotter schedules no frames', async () => {
    const { rerender } = render(<StreamingBlotter domainObject="Execution" active />);
    await waitFor(() => expect(mockExecutionCallbacks).not.toBeNull());
    rerender(<StreamingBlotter domainObject="Execution" active={false} />);
    await settle();

    mockManualFrames = true;
    try {
      act(() => mockExecutionCallbacks.onNext(fill('O-1', 'E-1')));
      expect(mockFrames).toHaveLength(0);
    } finally {
      mockManualFrames = false;
      mockFrames = [];
    }
  });

  // SPEC-0057 AC-7: a hidden view (SPEC-0056) behaves as paused and catches up when shown.
  it('a hidden blotter catches up when shown', async () => {
    const { rerender } = render(<StreamingBlotter domainObject="Execution" active />);
    await waitFor(() => expect(mockExecutionCallbacks).not.toBeNull());
    act(() => mockExecutionCallbacks.onNext(withPx(fill('O-1', 'E-1'), 10)));
    await waitFor(() => expect(gridRows()).toHaveLength(1));

    rerender(<StreamingBlotter domainObject="Execution" active={false} />);
    const transactionsWhenHidden = mockGrid!.transactions.length;
    act(() => {
      mockExecutionCallbacks.onNext(withPx(fill('O-1', 'E-1'), 11));
      mockExecutionCallbacks.onNext(withPx(fill('O-2', 'E-2'), 20));
    });
    await settle();
    expect(mockGrid!.transactions.length).toBe(transactionsWhenHidden);

    rerender(<StreamingBlotter domainObject="Execution" active />);
    await waitFor(() => expect(gridRows().map((r: any) => r.avgPx)).toEqual([11, 20]));
    expect(mockGrid!.transactions.length).toBe(transactionsWhenHidden + 1);
    expect(screen.getByText('Events: 3')).toBeInTheDocument();
  });

  // SPEC-0057 AC-8: how much of what matches on the server the blotter shows.
  it('shows N of M for executions', async () => {
    mockMaxStreamingRows = 3;
    await renderAndSubscribe();
    const showing = () => document.querySelector('.showing-count')?.textContent;

    act(() => {
      ['S3', 'S2', 'S1'].forEach(id => mockExecutionCallbacks.onNext({ ...fill(`O-${id}`, id), eventType: 'SNAPSHOT' }));
      mockExecutionCallbacks.onNext({ eventType: 'SNAPSHOT_END', snapshotTotal: 8300 });
    });
    await waitFor(() => expect(showing()).toBe('Showing 3 of 8,300'));

    // Every live fill is a new row on the server.
    act(() => {
      mockExecutionCallbacks.onNext(fill('O-L', 'L1'));
      mockExecutionCallbacks.onNext(fill('O-L', 'L2'));
      mockExecutionCallbacks.onNext(fill('O-L', 'L3'));
    });
    await waitFor(() => expect(showing()).toBe('Showing 3 of 8,303'));
  });

  // SPEC-0071 AC-7: an execution event carries the fill alone (no order), from oms_executions; the
  // server no longer drops Kafka redeliveries between snapshots, so the blotter counts a fill it
  // already shows once.
  it('shows the fields of a bare execution and counts a redelivery once', async () => {
    await renderAndSubscribe();
    const showing = () => document.querySelector('.showing-count')?.textContent;
    act(() => mockExecutionCallbacks.onNext({ eventType: 'SNAPSHOT_END', snapshotTotal: 5 }));
    await waitFor(() => expect(showing()).toBe('Showing 0 of 5'));

    const bare = {
      eventType: 'F', execId: 'E-1', orderId: 'O-1', orderVersion: 3, timestamp: '2026-11-24T10:00:00Z',
      execution: { orderId: 'O-1', execId: 'E-1', symbol: 'AAPL', lastQty: 10, lastPx: 170, orderVersion: 3 },
    };
    act(() => {
      mockExecutionCallbacks.onNext(bare);
      mockExecutionCallbacks.onNext(bare); // redelivered
    });

    await waitFor(() => expect(gridRows()).toHaveLength(1));
    expect(gridRows()[0]).toEqual(expect.objectContaining({ symbol: 'AAPL', lastQty: 10, orderId: 'O-1' }));
    await waitFor(() => expect(showing()).toBe('Showing 1 of 6'));
  });

  it('shows N of M for orders, counting orders created since the snapshot', async () => {
    mockMaxStreamingRows = 2000;
    render(<StreamingBlotter domainObject="Order" />);
    await waitFor(() => expect(mockOrderCallbacks).not.toBeNull());
    const showing = () => document.querySelector('.showing-count')?.textContent;
    const order = (orderId: string, version: number, eventType = 'UPDATE') =>
      ({ eventType, orderId, version, order: { orderId, version, symbol: 'AAPL' } });

    act(() => {
      mockOrderCallbacks.onNext(order('A', 4, 'SNAPSHOT'));
      mockOrderCallbacks.onNext(order('B', 2, 'SNAPSHOT'));
      mockOrderCallbacks.onNext({ eventType: 'SNAPSHOT_END', snapshotTotal: 8300 });
    });
    await waitFor(() => expect(showing()).toBe('Showing 2 of 8,300'));

    act(() => {
      mockOrderCallbacks.onNext(order('C', 1)); // created after the snapshot: its first version
      mockOrderCallbacks.onNext(order('D', 1));
      mockOrderCallbacks.onNext(order('E', 1));
      mockOrderCallbacks.onNext(order('A', 5)); // an update: not a new order
    });
    await waitFor(() => expect(showing()).toBe('Showing 5 of 8,303'));
  });

  // SPEC-0169: the server says when a row stops matching the filter; the blotter takes it out.
  const orderEvent = (orderId: string, version: number, eventType = 'UPDATE') =>
    ({ eventType, orderId, version, order: { orderId, version, symbol: 'AAPL' } });
  const orderLeaves = (orderId: string, version: number) =>
    ({ eventType: 'LEAVE', orderId, version, timestamp: '2026-12-27T10:00:00Z', order: null });
  const fillLeaves = (orderId: string, execId: string) =>
    ({ eventType: 'LEAVE', orderId, execId, orderVersion: 9, timestamp: '2026-12-27T10:00:00Z', execution: null });
  const orderIds = () => gridRows().map((r: any) => r.orderId);
  const showing = () => document.querySelector('.showing-count')?.textContent;
  const renderOrders = async () => {
    const view = render(<StreamingBlotter domainObject="Order" />);
    await waitFor(() => expect(mockOrderCallbacks).not.toBeNull());
    return view;
  };

  it('a row that leaves the filter goes, and comes back when it matches again', async () => {
    await renderOrders();
    act(() => {
      mockOrderCallbacks.onNext(orderEvent('A', 3, 'SNAPSHOT'));
      mockOrderCallbacks.onNext(orderEvent('B', 1, 'SNAPSHOT'));
      mockOrderCallbacks.onNext({ eventType: 'SNAPSHOT_END', snapshotTotal: 2 });
    });
    await waitFor(() => expect(orderIds().sort()).toEqual(['A', 'B']));

    act(() => mockOrderCallbacks.onNext(orderLeaves('A', 4)));
    await waitFor(() => expect(orderIds()).toEqual(['B']));
    expect(screen.getByText('Events: 3')).toBeInTheDocument();

    act(() => mockOrderCallbacks.onNext(orderEvent('A', 5)));
    await waitFor(() => expect(orderIds()).toEqual(['B', 'A']));
    expect(gridRows()[1].version).toBe(5);
  });

  it('a fill that leaves the filter goes; the same execId on another order stays', async () => {
    await renderAndSubscribe();
    act(() => {
      mockExecutionCallbacks.onNext(fill('O-1', 'E-1'));
      mockExecutionCallbacks.onNext(fill('O-2', 'E-1'));
    });
    await waitFor(() => expect(gridRows()).toHaveLength(2));

    act(() => mockExecutionCallbacks.onNext(fillLeaves('O-1', 'E-1')));
    await waitFor(() => expect(rowIds()).toEqual(['O-2|E-1']));
  });

  // SPEC-0173 AC-3: the order changed between two pages, and both had it.
  it('an order read twice shows its newer version', async () => {
    await renderOrders();
    act(() => {
      mockOrderCallbacks.onNext(orderEvent('A', 4, 'SNAPSHOT'));
      mockOrderCallbacks.onNext(orderEvent('B', 1, 'SNAPSHOT'));
      mockOrderCallbacks.onNext(orderEvent('A', 5, 'SNAPSHOT'));
      mockOrderCallbacks.onNext({ eventType: 'SNAPSHOT_END', snapshotTotal: 2 });
    });
    await waitFor(() => expect(orderIds().sort()).toEqual(['A', 'B']));
    expect(gridRows().find((r: any) => r.orderId === 'A').version).toBe(5);

    act(() => mockOrderCallbacks.onNext(orderEvent('A', 6)));
    await waitFor(() => expect(gridRows().find((r: any) => r.orderId === 'A').version).toBe(6));
  });

  // SPEC-0173 AC-4
  it('a repeated older event changes nothing in the grid', async () => {
    const { unmount } = await renderOrders();
    act(() => mockOrderCallbacks.onNext(orderEvent('A', 5)));
    await waitFor(() => expect(orderIds()).toEqual(['A']));
    act(() => mockOrderCallbacks.onNext(orderEvent('A', 4)));
    await settle();
    expect(gridRows()[0].version).toBe(5);
    unmount();

    await renderAndSubscribe();
    const version = (orderVersion: number, status: string) => {
      const event = fill('O-1', 'E-1');
      return { ...event, execution: { ...event.execution, orderVersion, status } };
    };
    act(() => mockExecutionCallbacks.onNext(version(5, 'BUSTED')));
    await waitFor(() => expect(gridRows()).toHaveLength(1));
    act(() => mockExecutionCallbacks.onNext(version(4, 'APPLIED'))); // the original fill, delivered again
    await settle();
    expect(gridRows()[0].status).toBe('BUSTED');
    act(() => mockExecutionCallbacks.onNext(version(6, 'CORRECTED')));
    await waitFor(() => expect(gridRows()[0].status).toBe('CORRECTED'));
  });

  // SPEC-0190 AC-9
  it("a live bust replaces its fill's row and an older fill does not bring it back", async () => {
    await renderAndSubscribe();
    const at = (orderVersion: number, eventType: string, status: string) => {
      const event = fill('O-1', 'E-1');
      return { ...event, eventType, orderVersion, execution: { ...event.execution, orderVersion, status } };
    };
    act(() => {
      mockExecutionCallbacks.onNext(at(4, 'SNAPSHOT', 'APPLIED'));
      mockExecutionCallbacks.onNext({ eventType: 'SNAPSHOT_END', snapshotTotal: 1 });
    });
    await waitFor(() => expect(gridRows()).toHaveLength(1));

    act(() => mockExecutionCallbacks.onNext(at(5, 'BUST', 'BUSTED')));
    await waitFor(() => expect(gridRows()[0]).toMatchObject({ status: 'BUSTED', orderVersion: 5 }));
    act(() => mockExecutionCallbacks.onNext(at(4, 'NEW', 'APPLIED')));
    await settle();

    expect(gridRows()).toHaveLength(1);
    expect(gridRows()[0]).toMatchObject({ status: 'BUSTED', orderVersion: 5 });
  });

  it('a paused or hidden blotter drops the row when it is released', async () => {
    const { rerender } = await renderOrders();
    act(() => {
      mockOrderCallbacks.onNext(orderEvent('A', 1));
      mockOrderCallbacks.onNext(orderEvent('B', 1));
    });
    await waitFor(() => expect(orderIds()).toEqual(['A', 'B']));

    fireEvent.click(screen.getByRole('button', { name: 'Pause' }));
    act(() => mockOrderCallbacks.onNext(orderLeaves('A', 2)));
    await waitFor(() => expect(document.querySelector('.paused-note')?.textContent).toBe('Paused — 1 updates pending'));
    await settle();
    expect(orderIds()).toEqual(['A', 'B']);
    fireEvent.click(screen.getByRole('button', { name: 'Resume' }));
    await waitFor(() => expect(orderIds()).toEqual(['B']));

    rerender(<StreamingBlotter domainObject="Order" active={false} />);
    act(() => mockOrderCallbacks.onNext(orderLeaves('B', 2)));
    await settle();
    expect(orderIds()).toEqual(['B']);
    rerender(<StreamingBlotter domainObject="Order" active />);
    await waitFor(() => expect(orderIds()).toEqual([]));
  });

  // AC-7: the snapshot held every match, so a row that is not held was not counted.
  it('N of M follows rows that enter and leave', async () => {
    await renderOrders();
    act(() => {
      mockOrderCallbacks.onNext(orderEvent('A', 3, 'SNAPSHOT'));
      mockOrderCallbacks.onNext({ eventType: 'SNAPSHOT_END', snapshotTotal: 1 });
    });
    await waitFor(() => expect(showing()).toBe('Showing 1 of 1'));

    act(() => mockOrderCallbacks.onNext(orderEvent('B', 4))); // an older order, by a state change
    await waitFor(() => expect(showing()).toBe('Showing 2 of 2'));
    act(() => mockOrderCallbacks.onNext(orderEvent('B', 5)));
    act(() => mockOrderCallbacks.onNext(orderLeaves('A', 4)));
    await waitFor(() => expect(showing()).toBe('Showing 1 of 1'));
    act(() => mockOrderCallbacks.onNext(orderEvent('A', 5)));
    await waitFor(() => expect(showing()).toBe('Showing 2 of 2'));
  });

  it('N of M follows fills that enter and leave', async () => {
    await renderAndSubscribe();
    const withStatus = (event: any, status: string) => ({ ...event, execution: { ...event.execution, status } });
    act(() => {
      mockExecutionCallbacks.onNext({ ...fill('O-1', 'E-1'), eventType: 'SNAPSHOT' });
      mockExecutionCallbacks.onNext({ eventType: 'SNAPSHOT_END', snapshotTotal: 1 });
    });
    await waitFor(() => expect(showing()).toBe('Showing 1 of 1'));

    act(() => mockExecutionCallbacks.onNext(withStatus(fill('O-1', 'E-2'), 'BUSTED')));
    await waitFor(() => expect(showing()).toBe('Showing 2 of 2'));
    act(() => mockExecutionCallbacks.onNext(fillLeaves('O-1', 'E-1')));
    await waitFor(() => expect(showing()).toBe('Showing 1 of 1'));
  });

  // AC-8: beyond the limit the client cannot tell a row that enters from one that was counted.
  it('M is never smaller than N after a cut snapshot', async () => {
    mockMaxStreamingRows = 2;
    await renderOrders();
    act(() => {
      mockOrderCallbacks.onNext(orderEvent('A', 3, 'SNAPSHOT'));
      mockOrderCallbacks.onNext(orderEvent('B', 3, 'SNAPSHOT'));
      mockOrderCallbacks.onNext({ eventType: 'SNAPSHOT_END', snapshotTotal: 3 });
    });
    await waitFor(() => expect(showing()).toBe('Showing 2 of 3'));

    act(() => mockOrderCallbacks.onNext(orderEvent('C', 7))); // may be the third one, or enters now
    await settle();
    expect(showing()).toBe('Showing 2 of 3');
    act(() => {
      mockOrderCallbacks.onNext(orderLeaves('A', 4));
      mockOrderCallbacks.onNext(orderEvent('D', 7));
      mockOrderCallbacks.onNext(orderLeaves('D', 8));
      mockOrderCallbacks.onNext(orderEvent('E', 7));
      mockOrderCallbacks.onNext(orderEvent('F', 7));
    });
    await waitFor(() => expect(orderIds()).toEqual(['E', 'F']));
    await waitFor(() => expect(showing()).toBe('Showing 2 of 2'));
  });

  // A row seen leaving was subtracted, so it counts again when it comes back, cut or not: an order that
  // goes in and out of the filter does not wear M down.
  it('M does not drift when a row leaves a cut snapshot and comes back', async () => {
    mockMaxStreamingRows = 2;
    await renderOrders();
    act(() => {
      mockOrderCallbacks.onNext(orderEvent('A', 1, 'SNAPSHOT'));
      mockOrderCallbacks.onNext(orderEvent('B', 1, 'SNAPSHOT'));
      mockOrderCallbacks.onNext({ eventType: 'SNAPSHOT_END', snapshotTotal: 50 });
    });
    for (let version = 2; version <= 9; version += 2) {
      act(() => mockOrderCallbacks.onNext(orderLeaves('A', version)));
      await waitFor(() => expect(showing()).toBe('Showing 1 of 49'));
      act(() => mockOrderCallbacks.onNext(orderEvent('A', version + 1)));
      await waitFor(() => expect(showing()).toBe('Showing 2 of 50'));
    }
  });

  // (review) An order enters state = LIVE by a change, so it is not counted when the snapshot was cut; it must
  // not be subtracted either when it leaves, or M falls to N although as many rows match as before.
  it('M does not drift when uncounted rows enter a cut snapshot and leave', async () => {
    mockMaxStreamingRows = 2;
    await renderOrders();
    act(() => {
      mockOrderCallbacks.onNext(orderEvent('A', 1, 'SNAPSHOT'));
      mockOrderCallbacks.onNext(orderEvent('B', 1, 'SNAPSHOT'));
      mockOrderCallbacks.onNext({ eventType: 'SNAPSHOT_END', snapshotTotal: 50 });
    });
    act(() => {
      for (let i = 1; i <= 40; i++) {
        mockOrderCallbacks.onNext(orderEvent(`O-${i}`, 2));
        mockOrderCallbacks.onNext(orderLeaves(`O-${i}`, 3));
      }
    });
    await waitFor(() => expect(screen.getByText('Events: 82')).toBeInTheDocument());
    expect(showing()).toBe('Showing 1 of 50');

    act(() => mockOrderCallbacks.onNext(orderEvent('O-40', 4))); // back, still not counted
    act(() => mockOrderCallbacks.onNext(orderLeaves('O-40', 5)));
    act(() => mockOrderCallbacks.onNext(orderLeaves('B', 2))); // B was in the count
    await waitFor(() => expect(screen.getByText('Events: 85')).toBeInTheDocument());
    expect(showing()).toMatch(/^Showing \d of 49$/);
  });

  // (review) A counted row that made room for others stays counted: updated, it is not a new one, and when it
  // leaves it is subtracted. A row never seen still is new, since the snapshot held every match.
  it('M stays right for a counted row that was evicted, updated and leaves', async () => {
    mockMaxStreamingRows = 2;
    await renderOrders();
    act(() => {
      mockOrderCallbacks.onNext(orderEvent('A', 3, 'SNAPSHOT'));
      mockOrderCallbacks.onNext(orderEvent('B', 3, 'SNAPSHOT'));
      mockOrderCallbacks.onNext({ eventType: 'SNAPSHOT_END', snapshotTotal: 2 });
    });
    await waitFor(() => expect(showing()).toBe('Showing 2 of 2'));

    act(() => mockOrderCallbacks.onNext(orderEvent('C', 5))); // evicts B, the older of the two
    await waitFor(() => expect(showing()).toBe('Showing 2 of 3'));
    act(() => mockOrderCallbacks.onNext(orderEvent('B', 4))); // still matches, evicts A
    await waitFor(() => expect(orderIds().sort()).toEqual(['B', 'C']));
    expect(showing()).toBe('Showing 2 of 3');
    act(() => mockOrderCallbacks.onNext(orderEvent('D', 5))); // evicts C
    await waitFor(() => expect(showing()).toBe('Showing 2 of 4'));
    act(() => mockOrderCallbacks.onNext(orderLeaves('B', 5)));
    await waitFor(() => expect(showing()).toBe('Showing 1 of 3'));
    act(() => mockOrderCallbacks.onNext(orderLeaves('A', 4))); // not held any more
    await waitFor(() => expect(showing()).toBe('Showing 1 of 2'));
  });

  // (review) A row can slip between two pages of the snapshot; within the limit it still was not cut.
  it('a snapshot within the limit counts rows that enter, also when a row of it is missing', async () => {
    await renderOrders();
    act(() => {
      mockOrderCallbacks.onNext(orderEvent('A', 3, 'SNAPSHOT'));
      mockOrderCallbacks.onNext({ eventType: 'SNAPSHOT_END', snapshotTotal: 2 });
    });
    act(() => mockOrderCallbacks.onNext(orderEvent('C', 5)));
    await waitFor(() => expect(showing()).toBe('Showing 2 of 3'));
  });

  // (review) The server sends at most 100,000 snapshot rows, whatever window is configured.
  it('a snapshot cut at the server limit is not taken as complete', async () => {
    mockMaxStreamingRows = 150_000;
    await renderOrders();
    act(() => {
      mockOrderCallbacks.onNext(orderEvent('A', 3, 'SNAPSHOT'));
      mockOrderCallbacks.onNext({ eventType: 'SNAPSHOT_END', snapshotTotal: 120_000 });
    });
    act(() => mockOrderCallbacks.onNext(orderEvent('C', 5))); // may be one of the 120,000
    await waitFor(() => expect(showing()).toBe('Showing 2 of 120,000'));
  });

  it('shows only N without a snapshot', async () => {
    await renderAndSubscribe();
    fireEvent.click(screen.getByLabelText('Include Snapshot'));
    await waitFor(() => expect(mockSnapshotArgs[mockSnapshotArgs.length - 1]).toBe(false));

    act(() => mockExecutionCallbacks.onNext(fill('O-1', 'L1')));
    await waitFor(() => expect(document.querySelector('.showing-count')?.textContent).toBe('Showing 1'));
  });

  // SPEC-0057 AC-9, AC-10: the blotter renders once per frame; new column or default column
  // definitions on each render make AG Grid rebuild its columns every frame, costing frame time and
  // memory (seen in the 10-minute harness run).
  it('hands the grid the same column definitions on every flush', async () => {
    await renderAndSubscribe();
    const columnDefs = mockGridProps.columnDefs;
    const defaultColDef = mockGridProps.defaultColDef;

    for (let i = 1; i <= 3; i++) {
      act(() => mockExecutionCallbacks.onNext(fill(`O-${i}`, `E-${i}`)));
      await waitFor(() => expect(gridRows()).toHaveLength(i));
    }

    expect(mockGridProps.columnDefs).toBe(columnDefs);
    expect(mockGridProps.defaultColDef).toBe(defaultColDef);
  });

  // SPEC-0057 AC-9: the counters render once per frame, but the grid must not. A re-rendered
  // AgGridReact re-checks its options and re-renders its rows; with rows drawn, that made the frame
  // p95 127 ms at 2,000 events/s. Row animation is off: under churn every eviction would animate
  // every row below it.
  it('does not re-render the grid when only the counters change', async () => {
    await renderAndSubscribe();
    act(() => mockExecutionCallbacks.onNext(fill('O-0', 'E-0')));
    await waitFor(() => expect(gridRows()).toHaveLength(1));
    const rendersBefore = mockGridRenders;

    for (let i = 1; i <= 3; i++) {
      act(() => mockExecutionCallbacks.onNext(fill(`O-${i}`, `E-${i}`)));
      await waitFor(() => expect(screen.getByText(`Events: ${i + 1}`)).toBeInTheDocument());
    }

    expect(gridRows()).toHaveLength(4);
    expect(mockGridRenders).toBe(rendersBefore);
    expect(mockGridProps.animateRows).toBe(false);
  });

  // SPEC-0057: a transaction AG Grid refuses (it returns nothing when its module is not registered)
  // is not reported as applied, so the load harness cannot count events the grid never showed.
  it('reports a flush as applied only when the grid accepts the transaction', async () => {
    const flushed: number[] = [];
    render(<StreamingBlotter domainObject="Execution" onFlush={n => flushed.push(n)} />);
    await waitFor(() => expect(mockExecutionCallbacks).not.toBeNull());
    await waitFor(() => expect(mockGrid).not.toBeNull());
    const error = vi.spyOn(console, 'error').mockImplementation(() => undefined);
    mockGrid!.api.applyTransaction = () => undefined; // as AG Grid does without the module

    act(() => mockExecutionCallbacks.onNext(fill('O-1', 'E-1')));
    await settle();

    expect(flushed.filter(eventsApplied => eventsApplied > 0)).toEqual([]); // empty flushes before the event are fine
    expect(error.mock.calls.some(call => /grid did not apply/.test(String(call[0])))).toBe(true);
    error.mockRestore();
  });

  // SPEC-0058 AC-8: columns fill the panel; they are not sized to the headers on an empty grid.
  it('fits the columns to the grid width instead of auto-sizing an empty grid', async () => {
    await renderAndSubscribe();
    const strategy = mockGridProps.autoSizeStrategy;
    expect(strategy).toEqual({ type: 'fitGridWidth', defaultMinWidth: 110 });

    act(() => mockExecutionCallbacks.onNext(fill('O-1', 'E-1')));
    await waitFor(() => expect(gridRows()).toHaveLength(1));
    expect(mockGridProps.autoSizeStrategy).toBe(strategy);
    expect(mockAutoSizeCalls).toBe(0);
    let fitted = 0;
    mockGridProps.onGridSizeChanged({ api: { sizeColumnsToFit: () => { fitted++; } } });
    mockGridProps.onNewColumnsLoaded({ api: { sizeColumnsToFit: () => { fitted++; } } });
    expect(fitted).toBe(2);
  });

  it('gives each toolbar action an icon and keeps its name', async () => {
    await renderAndSubscribe();

    ['Columns', 'Auto-Size', 'Pause', 'Disconnect'].forEach(name => {
      expect(screen.getByRole('button', { name }).querySelector('svg[aria-hidden="true"]')).not.toBeNull();
    });
  });

  // AC-7
  it('resets the window and event counter and re-subscribes on reconnect', async () => {
    await renderAndSubscribe();
    const subscribeCallsBefore = mockSubscribeCalls;

    act(() => {
      for (let i = 1; i <= 5; i++) {
        mockExecutionCallbacks.onNext(fill(`O-${i}`, `E-${i}`));
      }
    });
    await waitFor(() => expect(gridRows()).toHaveLength(5));

    act(() => {
      mockExecutionCallbacks.onError(new Error('connection lost'));
    });
    fireEvent.click(screen.getByText('Retry'));

    // The stream re-subscribes after the reconnect
    await waitFor(() => expect(mockSubscribeCalls).toBe(subscribeCallsBefore + 1));
    // The rows stay until the new snapshot is in (SPEC-0174); then the window and the event counter are its own
    await settle();
    expect(gridRows()).toHaveLength(5);
    act(() => {
      mockExecutionCallbacks.onNext({ ...fill('O-9', 'E-9'), eventType: 'SNAPSHOT' });
      mockExecutionCallbacks.onNext({ eventType: 'SNAPSHOT_END', snapshotTotal: 1 });
    });
    await waitFor(() => expect(gridRows()).toHaveLength(1));
    expect(screen.getByText('Events: 1')).toBeInTheDocument();
  });

  // AC-3
  // SPEC-0056 AC-1: a blotter mounted after a tab or mode switch joins an already open connection.
  it("shows the shared connection's current state when it mounts", async () => {
    render(<StreamingBlotter domainObject="Execution" />);

    const status = () => document.querySelector('.streaming-status') as HTMLElement;
    await waitFor(() => expect(status().textContent).toBe('connected'));
    expect(screen.getByRole('button', { name: 'Disconnect' })).toBeTruthy();
    expect(screen.queryByRole('button', { name: 'Connect' })).toBeNull();

    act(() => mockStateListener!('reconnecting'));
    expect(status().textContent).toBe('reconnecting');
    expect(screen.getByRole('button', { name: 'Connect' })).toBeTruthy();

    act(() => mockStateListener!('error'));
    expect(status().textContent).toBe('error');
  });

  // SPEC-0056 AC-4: changing what is streamed still subscribes again with a fresh snapshot.
  it('re-subscribes with a snapshot when filters or the snapshot option change', async () => {
    render(<StreamingBlotter domainObject="Execution" />);
    await waitFor(() => expect(mockSubscribeCalls).toBe(1));

    fireEvent.click(screen.getByLabelText('Include Snapshot'));
    await waitFor(() => expect(mockSubscribeCalls).toBe(2));
    fireEvent.click(screen.getByLabelText('Include Snapshot'));
    await waitFor(() => expect(mockSubscribeCalls).toBe(3));

    fireEvent.click(screen.getByRole('button', { name: /^Filters/ }));
    fireEvent.click(screen.getByRole('button', { name: 'Apply Filters' }));
    await waitFor(() => expect(mockSubscribeCalls).toBe(4));

    // Each subscription asked for the snapshot as the option stood: on, off, on, on.
    expect(mockSnapshotArgs).toEqual([true, false, true, true]);
  });

  // SPEC-0056 (second review): after Disconnect, a filter change re-opens the connection itself;
  // that must not also count as "the connection came back" and subscribe a second time.
  it('subscribes once when a change re-opens the connection after Disconnect', async () => {
    render(<StreamingBlotter domainObject="Execution" />);
    await waitFor(() => expect(mockSubscribeCalls).toBe(1));

    fireEvent.click(screen.getByRole('button', { name: 'Disconnect' }));
    fireEvent.click(screen.getByLabelText('Include Snapshot'));
    await waitFor(() => expect(mockSubscribeCalls).toBe(2));
    await settle();
    expect(mockSubscribeCalls).toBe(2);
  });

  // SPEC-0056 (second review): if the blotter's own connect failed, it subscribes once the shared
  // connection comes back (the service reconnects by itself), instead of showing Connected idle.
  it('subscribes when the connection comes back after its own connect failed', async () => {
    mockConnectionState = 'disconnected';
    mockConnectFailures = 1;
    render(<StreamingBlotter domainObject="Execution" />);
    await waitFor(() => expect(screen.getByText(/connection refused/)).toBeTruthy());
    expect(mockSubscribeCalls).toBe(0);

    act(() => mockSetConnectionState('connected'));
    await waitFor(() => expect(mockSubscribeCalls).toBe(1));
    await settle();
    expect(mockSubscribeCalls).toBe(1);
  });

  // SPEC-0056 (review): Connect in another live blotter re-opens the shared connection; a blotter
  // whose stream died with the old connection subscribes again instead of showing Connected idle.
  it('re-subscribes when the shared connection comes back and its stream died', async () => {
    mockSubscriptionActive = true;
    render(<StreamingBlotter domainObject="Execution" />);
    await waitFor(() => expect(mockSubscribeCalls).toBe(1));

    act(() => mockStateListener!('connected')); // still alive: nothing to do
    expect(mockSubscribeCalls).toBe(1);

    mockSubscriptionActive = false;
    act(() => mockStateListener!('disconnected'));
    act(() => mockStateListener!('connected'));
    await waitFor(() => expect(mockSubscribeCalls).toBe(2));
    mockSubscriptionActive = true;
  });

  it('unsubscribes the stream on unmount', async () => {
    const { unmount } = render(<StreamingBlotter domainObject="Execution" />);
    await waitFor(() => expect(mockExecutionCallbacks).not.toBeNull());
    expect(mockUnsubscribeCalls).toBe(0);

    unmount();

    expect(mockUnsubscribeCalls).toBe(1);
  });

  // AC-6
  it('noEmojiInToolbar: toolbar and status bar contain no emoji glyphs', async () => {
    await renderAndSubscribe();

    act(() => {
      mockExecutionCallbacks.onNext(fill('O-1', 'E-1'));
    });
    await waitFor(() => expect(gridRows()).toHaveLength(1));

    const container = document.querySelector('.blotter-container') as HTMLElement;
    expect(container.textContent).not.toMatch(/[\u{1F300}-\u{1FAFF}\u{2600}-\u{27BF}\u{2B00}-\u{2BFF}\u{FE0F}\u{25FB}-\u{25FE}]/u);
  });
});

// SPEC-0059: keyboard shortcuts and the shared toolbar in the Live blotter.
describe('StreamingBlotter ergonomics (SPEC-0059)', () => {
  beforeEach(() => {
    mockColumnArgs = [];
    mockSavedState = null;
    mockSavedColumns = null;
  });

  it('P pauses and resumes', async () => {
    render(<StreamingBlotter domainObject="Execution" />);
    await settle();
    fireEvent.keyDown(document.body, { key: 'p' });
    expect(screen.getByRole('button', { name: 'Resume' }).getAttribute('aria-pressed')).toBe('true');
    fireEvent.keyDown(document.body, { key: 'P' });
    expect(screen.getByRole('button', { name: 'Pause' }).getAttribute('aria-pressed')).toBe('false');
  });

  it('F and C open their dialogs; Enter opens the detail modal', async () => {
    render(<StreamingBlotter domainObject="Execution" />);
    await settle();
    fireEvent.keyDown(document.body, { key: 'f' });
    expect(document.querySelector('.filter-builder-modal')).not.toBeNull();
    fireEvent.keyDown(document, { key: 'Escape' });
    fireEvent.keyDown(document.body, { key: 'c' });
    expect(document.querySelector('.modal-overlay')).not.toBeNull();
    fireEvent.keyDown(document, { key: 'Escape' });
    expect(document.querySelector('.modal-overlay')).toBeNull();

    act(() => mockGridProps.onCellKeyDown({ event: { key: 'Enter' }, data: { orderId: 'O-1', execId: 'E-1' } }));
    expect(screen.getByRole('heading', { level: 2, name: 'Execution details' })).toBeInTheDocument();
  });

  // SPEC-0128 AC-1: the detail follows its own subscription, not the grid's.
  it("a streaming blotter's order detail shows a streamed update", async () => {
    render(<StreamingBlotter domainObject="Order" />);
    await settle();

    act(() => mockGridProps.onRowDoubleClicked({ data: { orderId: 'O-1', symbol: 'AAPL', state: 'LIVE', version: 3 } }));
    await waitFor(() => expect(fakeLiveStream.open('orders')).toHaveLength(1));
    act(() => fakeLiveStream.emit('orders', {
      eventType: 'UPDATE', orderId: 'O-1', version: 4, timestamp: '',
      order: { orderId: 'O-1', symbol: 'AAPL', side: 'BUY', state: 'FILLED' },
    }));

    expect(screen.getByRole('dialog', { name: 'Order details' }).textContent).toMatch(/FILLED/);
  });

  it('shortcuts are ignored while typing in a text field; a focused checkbox does not block them', async () => {
    render(<StreamingBlotter domainObject="Execution" />);
    await settle();
    const field = document.createElement('input');
    field.type = 'text';
    document.body.appendChild(field);
    fireEvent.keyDown(field, { key: 'p' });
    field.remove();
    expect(screen.getByRole('button', { name: 'Pause' })).toBeInTheDocument();
    const snapshot = document.querySelector('.snapshot-toggle input') as HTMLElement;
    fireEvent.keyDown(snapshot, { key: 'p' });
    expect(screen.getByRole('button', { name: 'Resume' })).toBeInTheDocument();
  });

  it('an inactive blotter ignores shortcuts', async () => {
    render(<StreamingBlotter domainObject="Execution" active={false} />);
    await settle();
    fireEvent.keyDown(document.body, { key: 'f' });
    expect(document.querySelector('.filter-builder-modal')).toBeNull();
  });

  it('uses the shared toolbar with the live actions', async () => {
    render(<StreamingBlotter domainObject="Execution" />);
    await settle();
    const toolbar = screen.getByTestId('blotter-toolbar');
    expect(toolbar.getAttribute('data-mode')).toBe('live');
    expect(screen.getByRole('button', { name: 'Pause' }).getAttribute('title')).toBe('Pause (P)');
    expect(screen.getByRole('button', { name: 'Pause' }).getAttribute('aria-keyshortcuts')).toBe('P');
    expect(screen.getByText('Include Snapshot')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /Refresh/ })).toBeNull();
    expect(screen.queryByText('Auto-refresh')).toBeNull();
  });
});

/**
 * SPEC-0174: a live blotter whose stream ends says so, keeps its rows, and subscribes again by itself.
 * The streams here are real enough to count: each is open until it is ended or unsubscribed.
 */
describe('StreamingBlotter recovery (SPEC-0174)', () => {
  type Stream = { callbacks: any; open: boolean; at: number; domain: string };

  const fakeService = () => {
    const listeners = new Set<(state: string) => void>();
    const service = {
      state: 'connected',
      streams: [] as Stream[],
      mostOpen: 0,
      /** False: the token for a stream is still being fetched, so its request is not sent. */
      opens: true,
      disconnects: 0,
      filters: [] as any[],
      setState: (state: string) => { service.state = state; listeners.forEach(listener => listener(state)); },
      addConnectionStateListener: (listener: any) => { listeners.add(listener); },
      removeConnectionStateListener: (listener: any) => { listeners.delete(listener); },
      getConnectionState: () => service.state,
      connect: async () => { service.setState('connected'); },
      disconnect: () => { service.disconnects++; service.setState('disconnected'); },
      convertToStreamFilter: (filters: any, includeSnapshot: boolean) => {
        service.filters.push(filters);
        return { filters: [], includeSnapshot };
      },
      subscribe: (domain: string, callbacks: any) => {
        const stream: Stream = { callbacks, open: true, at: Date.now(), domain };
        service.streams.push(stream);
        service.mostOpen = Math.max(service.mostOpen, service.streams.filter(s => s.open && s.domain === domain).length);
        if (service.opens) callbacks.onOpen?.();
        return { unsubscribe: () => { stream.open = false; }, isActive: () => stream.open };
      },
      subscribeToOrders: (_filter: any, callbacks: any) => service.subscribe('Order', callbacks),
      subscribeToExecutions: (_filter: any, callbacks: any) => service.subscribe('Execution', callbacks),
    };
    return service;
  };

  let service: ReturnType<typeof fakeService>;
  const last = (domain = 'Order') => service.streams.filter(s => s.domain === domain).slice(-1)[0];
  const tries = () => service.streams.length;
  const advance = (ms: number) => act(async () => { await vi.advanceTimersByTimeAsync(ms); });
  const end = async (reason = 'Too slow', code?: number, stream = last()) => {
    await act(async () => {
      stream.open = false;
      stream.callbacks.onError(new StreamError(reason, code));
    });
    await advance(5);
  };
  const order = (id: string, version: number, eventType: string) =>
    ({ eventType, orderId: id, version, order: { orderId: id, version } });
  const deliver = async (ids: string[], total = ids.length, version = 1) => {
    act(() => {
      ids.forEach(id => last().callbacks.onNext(order(id, version, 'SNAPSHOT')));
      last().callbacks.onNext({ eventType: 'SNAPSHOT_END', snapshotTotal: total });
    });
    await advance(5);
  };
  const send = async (id: string, version: number) => {
    act(() => last().callbacks.onNext(order(id, version, 'UPDATE')));
    await advance(5);
  };
  const status = () => document.querySelector('.streaming-status')?.textContent;
  const note = () => screen.queryByRole('alert')?.textContent ?? null;
  const shownIds = () => gridRows().map((r: any) => r.orderId).sort();
  const showing = () => document.querySelector('.showing-count')?.textContent;

  const mount = async (props: any = {}) => {
    const view = render(<StreamingBlotter domainObject="Order" streamingService={service as any} persistState={false} {...props} />);
    await advance(20);
    return view;
  };
  const applyFilter = async (orderId: string) => {
    fireEvent.click(screen.getByRole('button', { name: /^Filters/ }));
    fireEvent.change(screen.getByLabelText('Field'), { target: { value: 'orderId' } });
    fireEvent.change(screen.getByLabelText('Value'), { target: { value: orderId } });
    fireEvent.click(screen.getByRole('button', { name: 'Apply Filters' }));
    await advance(20);
  };

  beforeEach(() => {
    vi.useFakeTimers();
    vi.spyOn(console, 'error').mockImplementation(() => {});
    service = fakeService();
    mockSavedState = null;
    mockMaxStreamingRows = 2000;
    mockFilterableFields = [{ name: 'orderId', displayName: 'Order Id', type: 'string', required: false }];
  });
  afterEach(() => {
    vi.useRealTimers();
  });

  /** AC-1, AC-9: from one end to the next try, whatever way the stream ends. */
  const waitsBetweenTries = async (endStream: () => Promise<void>) => {
    const waits: number[] = [];
    for (let i = 0; i < 6; i++) {
      const before = tries();
      const ended = Date.now();
      await endStream();
      while (tries() === before && Date.now() - ended < 60_000) {
        await advance(100);
      }
      waits.push(Math.floor((last().at - ended) / 1000));
    }
    return waits;
  };

  it('subscribes again after 3, 6, 12, 24, 48 and 48 s', async () => {
    await mount();
    await deliver(['A']);
    expect(await waitsBetweenTries(() => end())).toEqual([3, 6, 12, 24, 48, 48]);
    expect(service.mostOpen).toBe(1);
    expect(service.disconnects).toBe(0);
  });

  // AC-2
  it('says that its rows are not live and keeps them, also after failed tries', async () => {
    await mount();
    await deliver(['A', 'B'], 7);
    expect([status(), note()]).toEqual(['connected', null]);

    for (const reason of ['Too slow', 'oms-core is away', 'Too slow']) {
      await end(reason);
      const expectNotLive = () => {
        expect(status()).toBe('not live');
        expect(note()).toContain(`These rows are not live: ${reason}. Trying again.`);
        expect(shownIds()).toEqual(['A', 'B']);
        expect(showing()).toBe('Showing 2 of 7');
        expect(screen.getByText('Events: 2')).toBeInTheDocument();
      };
      expectNotLive();
      const before = tries();
      while (tries() === before) await advance(500);
      expectNotLive(); // subscribed again, but nothing has arrived
      act(() => last().callbacks.onNext(order('C', 1, 'SNAPSHOT'))); // half a snapshot
      await advance(1500);
      expectNotLive();
    }
  });

  // AC-3
  it('a recovery replaces the rows in one step', async () => {
    await mount();
    await deliver(['A', 'B', 'C'], 3, 5);
    await send('D', 6);
    await end();
    await end('Too slow'); // a second report of the same end changes nothing
    await advance(3000);
    expect(tries()).toBe(2);
    mockGrid!.transactions.length = 0;

    await deliver(['B', 'E'], 4, 5);

    const changes = mockGrid!.transactions.filter(t => t.add.length + t.update.length + t.remove.length > 0);
    expect(changes).toHaveLength(1);
    expect(shownIds()).toEqual(['B', 'E']);
    expect([status(), note(), showing()]).toEqual(['connected', null, 'Showing 2 of 4']);
    expect(screen.getByText('Events: 2')).toBeInTheDocument();

    await send('F', 1);
    expect(showing()).toBe('Showing 3 of 5');
    await end();
    await advance(2900);
    expect(tries()).toBe(2);
    await advance(200);
    expect(tries()).toBe(3); // 3 s again
  });

  it('without a snapshot a recovery starts empty', async () => {
    await mount();
    fireEvent.click(screen.getByLabelText('Include Snapshot'));
    await advance(20);
    await send('A', 1);
    expect(shownIds()).toEqual(['A']);

    await end();
    await advance(3000);
    expect([status(), shownIds()]).toEqual(['not live', ['A']]);
    await send('B', 1); // its first event
    expect([status(), note(), shownIds()]).toEqual(['connected', null, ['B']]);
    expect(screen.getByText('Events: 1')).toBeInTheDocument();

    await end();
    await advance(3100);
    expect([status(), shownIds()]).toEqual(['not live', ['B']]);
    await advance(3100); // or a quiet market
    expect([status(), note(), shownIds()]).toEqual(['connected', null, []]);

    await end();
    await advance(3100);
    await end('Too slow'); // a try that ends before that has not worked
    await advance(3100);
    expect(status()).toBe('not live');
  });

  it('without a snapshot, waiting for a token does not count as a stream that works', async () => {
    await mount();
    await deliver(['A']);
    fireEvent.click(screen.getByLabelText('Include Snapshot'));
    await advance(3100);
    act(() => last().callbacks.onNext(order('B', 1, 'UPDATE')));
    await advance(5);
    await end();

    service.opens = false;
    await advance(3100);
    await advance(10_000);
    expect(status()).toBe('not live');
    expect(shownIds()).toEqual(['B']);

    act(() => last().callbacks.onOpen());
    await advance(3100);
    expect([status(), note(), shownIds()]).toEqual(['connected', null, []]);
  });

  it('Disconnect while a snapshot loads ends the loading, and the rows stay', async () => {
    await mount();
    await deliver(['A']);
    await end();
    await advance(3100);
    act(() => last().callbacks.onNext(order('B', 1, 'SNAPSHOT'))); // half a snapshot
    await advance(5);
    expect(screen.getByText(/Loading snapshot/)).toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: 'Disconnect' }));
    await advance(1500);
    expect(screen.queryByText(/Loading snapshot/)).toBeNull();
    expect(status()).toBe('disconnected');
    expect(shownIds()).toEqual(['A']);
  });

  // AC-4
  it('another filter that works clears the error', async () => {
    await mount();
    await deliver(['A']);
    await end();
    expect(note()).not.toBeNull();

    await applyFilter('B');
    expect(tries()).toBe(2);
    expect([status(), note(), shownIds()]).toEqual(['not live', null, []]);
    await deliver(['B']);
    expect([status(), note(), shownIds()]).toEqual(['connected', null, ['B']]);
    expect(service.disconnects).toBe(0);
    await advance(60_000);
    expect(tries()).toBe(2);
  });

  // AC-5
  it('Retry subscribes only this blotter', async () => {
    await mount();
    await deliver(['A']);
    render(<StreamingBlotter domainObject="Execution" streamingService={service as any} persistState={false} />);
    await advance(20);
    const other = last('Execution');
    const [orders] = service.streams;

    await end('Too slow', undefined, orders);
    await advance(3000);
    await end('Too slow');
    expect(service.streams.filter(s => s.domain === 'Order')).toHaveLength(2);
    fireEvent.click(screen.getByRole('button', { name: 'Retry' }));
    await advance(20);

    expect(service.streams.filter(s => s.domain === 'Order')).toHaveLength(3);
    expect(service.disconnects).toBe(0);
    expect(service.streams.filter(s => s.domain === 'Execution')).toEqual([other]);
    expect(other.open).toBe(true);
    await end('Too slow');
    await advance(3100); // and the wait starts from 3 s again
    expect(service.streams.filter(s => s.domain === 'Order')).toHaveLength(4);
  });

  // AC-6
  it('a refused filter is not tried again until it changes', async () => {
    await mount();
    await end('Filter not accepted: no such field', 0x301);
    expect(status()).toBe('not live');
    expect(document.querySelector('.streaming-status')).toHaveClass('status-error');
    expect(note()).toBe('Filter not accepted: no such field. Change the filter to continue.');
    expect(screen.queryByRole('button', { name: 'Retry' })).toBeNull();

    await advance(600_000);
    act(() => { service.setState('reconnecting'); });
    act(() => { service.setState('connected'); });
    await advance(20);
    expect(tries()).toBe(1);

    await applyFilter('B');
    expect(tries()).toBe(2);
    await deliver(['B']);
    expect([status(), note()]).toEqual(['connected', null]);
  });

  // AC-7
  it('a pending try is cancelled by Disconnect, a filter change and unmounting', async () => {
    const { unmount } = await mount();
    await deliver(['A']);
    await end();
    await advance(1000);
    await applyFilter('B');
    expect(tries()).toBe(2);
    await advance(60_000);
    expect(tries()).toBe(2);

    await end();
    fireEvent.click(screen.getByRole('button', { name: 'Disconnect' }));
    await advance(60_000);
    expect(tries()).toBe(2);
    expect(status()).toBe('disconnected');
    expect(note()).toContain('These rows are not live: Too slow.');
    expect(note()).not.toContain('Trying again');

    fireEvent.click(screen.getAllByRole('button', { name: 'Connect' })[0]);
    await advance(20);
    expect(tries()).toBe(3);
    await deliver(['B']);
    expect([status(), note()]).toEqual(['connected', null]);

    await end();
    unmount();
    await advance(60_000);
    expect(tries()).toBe(3);
    expect(service.mostOpen).toBe(1);
  });

  // AC-9
  it('a stream that completes is treated like one that fails', async () => {
    await mount();
    await deliver(['A']);
    const complete = async () => {
      await act(async () => { last().open = false; last().callbacks.onComplete(); });
      await advance(5);
      expect(status()).toBe('not live');
      expect(note()).toContain('These rows are not live: The server ended the stream. Trying again.');
      expect(shownIds()).toEqual(['A']);
    };
    expect(await waitsBetweenTries(complete)).toEqual([3, 6, 12, 24, 48, 48]);
  });

  // D4: the connection went and came back; the reconnecting itself is as before.
  it('keeps the rows, marked as not live, while the connection is away', async () => {
    await mount();
    await deliver(['A']);
    await end('The connection was closed');
    act(() => service.setState('reconnecting'));
    expect([status(), shownIds()]).toEqual(['reconnecting', ['A']]);
    await advance(10_000);
    expect(tries()).toBe(1); // the try is left to the connection

    act(() => service.setState('connected'));
    await advance(20);
    expect(tries()).toBe(2);
    expect([status(), shownIds()]).toEqual(['not live', ['A']]);
    await deliver(['A', 'B']);
    expect([status(), shownIds()]).toEqual(['connected', ['A', 'B']]);
  });

  it('recovers while paused or hidden, and shows the new rows when released', async () => {
    const { rerender } = await mount({ active: true });
    await deliver(['A']);
    fireEvent.click(screen.getByRole('button', { name: 'Pause' }));
    await end();
    await advance(3100);
    await deliver(['B']);
    expect(status()).toBe('connected');
    expect(shownIds()).toEqual(['A']);
    expect(document.querySelector('.paused-note')?.textContent).toBe('Paused — 1 updates pending');
    fireEvent.click(screen.getByRole('button', { name: 'Resume' }));
    await advance(20);
    expect(shownIds()).toEqual(['B']);

    rerender(<StreamingBlotter domainObject="Order" streamingService={service as any} persistState={false} active={false} />);
    await end();
    await advance(3100);
    await deliver(['C']);
    rerender(<StreamingBlotter domainObject="Order" streamingService={service as any} persistState={false} active />);
    await advance(20);
    expect(shownIds()).toEqual(['C']);
  });
});
