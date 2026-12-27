import React from 'react';
import { act, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { fakeLiveStream } from '../testing/fakeLiveStream';
import Blotter from './Blotter';

// AG Grid is stubbed: the test reads the rows and the getRowId the blotter hands it.
let mockGridProps: any = null;
vi.mock('ag-grid-react', () => ({
  AgGridReact: (props: any) => {
    mockGridProps = props;
    return null;
  },
}));
vi.mock('../theme/agGridTheme', () => ({ omsGridTheme: {} }));

const mockExecutions = {
  content: [
    { id: 1, orderId: 'O-1', execId: 'E-1', avgPx: 10 },
    { id: 2, orderId: 'O-1', execId: 'E-2', avgPx: 10.6 },
    { id: 3, orderId: 'O-2', execId: 'E-1', avgPx: 20 },
  ],
  page: { totalElements: 3, totalPages: 1, size: 100, number: 0 },
};

// Three pages of 100 (250 total) so the Next/Last controls are enabled; the last page is partial.
const mockPagedExecutions = (page: number) => ({
  content: Array.from({ length: page === 2 ? 50 : 100 }, (_, i) => ({
    id: page * 100 + i + 1,
    orderId: `O-${page * 100 + i + 1}`,
    execId: 'E-1',
    avgPx: 10,
  })),
  page: { totalElements: 250, totalPages: 3, size: 100, number: page },
});

// Plain variables, not vi.fn: mocks are reset before each test (mockReset in vite.config.mts).
let mockGetExecutionsCalls: any[][] = [];
let mockGetOrdersCalls: any[][] = [];
let mockResponse: any = mockExecutions;
vi.mock('../services/OMSApiService', () => ({
  OMSApiService: {
    getInstance: async () => ({
      getExecutions: async (...args: any[]) => {
        mockGetExecutionsCalls.push(args);
        return typeof mockResponse === 'function' ? mockResponse(args[2]) : mockResponse;
      },
      getOrders: async (...args: any[]) => {
        mockGetOrdersCalls.push(args);
        return { content: [], page: { totalElements: 0, totalPages: 1, size: 100, number: 0 } };
      },
    }),
  },
}));
vi.mock('../services/MetamodelService', () => ({
  MetamodelService: {
    getInstance: () => ({
      getMetamodelAsync: async () => undefined,
      getMetamodel: () => ({ displayName: 'Executions', defaultColumns: ['execId'], fields: [], primaryKey: 'execId' }),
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
      // Persists like the real service: what is saved is what the next getState returns.
      saveState: (_domain: string, state: any) => { mockSaveCalls++; mockSavedState = state; },
    }),
  },
}));
let mockColumnArgs: string[][] = [];
let mockFilterableFields: any[] = [];
let mockSavedState: any = null;
let mockSaveCalls = 0;
const lastColumns = () => mockColumnArgs[mockColumnArgs.length - 1];
const saved = (visibleColumns: string[]) => ({ filters: [], visibleColumns, sortModel: [], pageSize: 100, currentPage: 1 });

// SPEC-0056: the paging blotter shares its saved columns with the live one, which is kept mounted.
describe('Blotter shared state with the live blotter (SPEC-0056)', () => {
  beforeEach(() => {
    mockColumnArgs = [];
    mockSavedState = null;
    mockSaveCalls = 0;
    mockGetExecutionsCalls = [];
    mockResponse = mockExecutions;
  });

  // AC-6: a column hidden in live mode is still shown, in its place, in paging mode.
  it('shows saved history-only columns', async () => {
    mockSavedState = saved(['execId', 'id', 'orderId', 'status']);
    render(<Blotter domainObject="Execution" />);

    await waitFor(() => expect(lastColumns()).toEqual(['execId', 'id', 'orderId', 'status']));
  });

  // SPEC-0056 (third review): the live blotter saves no paging (pageSize 0, currentPage 0); the
  // paging blotter then starts on its first page with its own page size.
  it('starts on the first page from the state the live blotter saved', async () => {
    mockSavedState = { filters: [], visibleColumns: ['execId'], sortModel: [], pageSize: 0, currentPage: 0 };
    render(<Blotter domainObject="Execution" />);

    await waitFor(() => expect(mockGetExecutionsCalls.length).toBeGreaterThan(0));
    expect(lastCall()).toEqual({ page: 0, size: 100 });
    expect(document.querySelector('.current-page')?.textContent).toBe('1');
  });

  // SPEC-0056 (second review): the live blotter is used first; the paging blotter's first mount
  // must read the shared choice, not overwrite it with its empty initial state.
  it('does not overwrite the shared saved state when it first mounts', async () => {
    mockSavedState = { ...saved(['execId', 'id', 'status']), filters: [{ field: 'orderId', operation: '__like', value: 'O-1' }] };
    render(<Blotter domainObject="Execution" />);

    await waitFor(() => expect(lastColumns()).toEqual(['execId', 'id', 'status']));
    expect(mockSavedState.visibleColumns).toEqual(['execId', 'id', 'status']);
    expect(mockSavedState.filters).toEqual([{ field: 'orderId', operation: '__like', value: 'O-1' }]);
  });

  // SPEC-0070 AC-6: the REST execution blotter sends its filter set to the execution search and
  // shows the content of the paged response.
  it('sends its filters to the execution search and shows the content', async () => {
    mockSavedState = { ...saved(['execId', 'orderId']), filters: [{ field: 'orderId', operation: '__like', value: 'O-1' }] };
    render(<Blotter domainObject="Execution" />);

    await waitFor(() => expect(mockGetExecutionsCalls.length).toBeGreaterThan(0));
    const [filters] = mockGetExecutionsCalls[mockGetExecutionsCalls.length - 1];
    expect(filters).toEqual(expect.arrayContaining([expect.objectContaining({ field: 'orderId' })]));
    await waitFor(() => expect(mockGridProps?.rowData?.map((r: any) => r.execId)).toEqual(['E-1', 'E-2', 'E-1']));
  });

  it('re-reads the shared saved columns when it becomes active, and saves only while active', async () => {
    mockSavedState = saved(['execId']);
    const { rerender } = render(<Blotter domainObject="Execution" active />);
    await waitFor(() => expect(lastColumns()).toEqual(['execId']));

    rerender(<Blotter domainObject="Execution" active={false} />);
    const savesWhileHidden = mockSaveCalls;
    mockSavedState = saved(['execId', 'orderId']); // the live blotter changed the shared choice
    rerender(<Blotter domainObject="Execution" active={false} />);
    expect(mockSaveCalls).toBe(savesWhileHidden);

    rerender(<Blotter domainObject="Execution" active />);
    await waitFor(() => expect(lastColumns()).toEqual(['execId', 'orderId']));
  });

  it('does not auto-refresh while hidden', async () => {
    vi.useFakeTimers();
    try {
      const { rerender } = render(<Blotter domainObject="Execution" active />);
      await waitFor(() => expect(mockGetExecutionsCalls.length).toBeGreaterThan(0));
      fireEvent.click(screen.getByLabelText('Auto-refresh'));
      const tick = async () => {
        await act(async () => {
          vi.advanceTimersByTime(31_000);
          for (let i = 0; i < 5; i++) await Promise.resolve();
        });
      };

      // Active: the refresh fires (the test can see it).
      const before = mockGetExecutionsCalls.length;
      await tick();
      expect(mockGetExecutionsCalls.length).toBeGreaterThan(before);

      // Hidden: no refresh.
      rerender(<Blotter domainObject="Execution" active={false} />);
      const calls = mockGetExecutionsCalls.length;
      await tick();
      await tick();
      expect(mockGetExecutionsCalls.length).toBe(calls);
    } finally {
      vi.useRealTimers();
    }
  });
});

/** The (page, size) pair of the most recent search call: [filters, sort, page, size]. */
const lastCall = () => {
  const args = mockGetExecutionsCalls[mockGetExecutionsCalls.length - 1];
  return { page: args[2], size: args[3] };
};

describe('Blotter executions over REST (SPEC-0041)', () => {
  beforeEach(() => {
    mockGridProps = null;
    mockGetExecutionsCalls = [];
    mockResponse = mockExecutions;
  });

  // AC-5, AC-6: two fills of one order, and one execId on two orders, are three distinct rows
  it('keys execution rows by orderId and execId', async () => {
    render(<Blotter domainObject="Execution" />);

    await waitFor(() => expect(mockGridProps?.rowData).toHaveLength(3));
    const ids = mockGridProps.rowData.map((data: any) => mockGridProps.getRowId({ data }));
    expect(new Set(ids).size).toBe(3);
    expect(ids).toEqual(['O-1|E-1', 'O-1|E-2', 'O-2|E-1']);
  });
});

describe('Blotter paging (SPEC-0054)', () => {
  beforeEach(() => {
    mockGridProps = null;
    mockSavedState = null; // the state mock persists; start each test with nothing saved
    mockGetExecutionsCalls = [];
    mockResponse = mockExecutions;
  });

  const renderBlotter = async () => {
    render(<Blotter domainObject="Execution" />);
    await waitFor(() => expect(mockGridProps).not.toBeNull());
  };

  // AC-3, AC-4
  it('fetches with page and size params', async () => {
    mockResponse = mockPagedExecutions(0);
    await renderBlotter();
    await waitFor(() => expect(mockGetExecutionsCalls).toHaveLength(1));
    expect(lastCall()).toEqual({ page: 0, size: 100 });

    fireEvent.click(screen.getByText(/Next/));
    await waitFor(() => expect(mockGetExecutionsCalls).toHaveLength(2));
    expect(lastCall()).toEqual({ page: 1, size: 100 });
  });

  // AC-4
  it('uses the selected page size', async () => {
    await renderBlotter();
    await waitFor(() => expect(mockGetExecutionsCalls).toHaveLength(1));

    fireEvent.change(screen.getByLabelText('Rows per page'), { target: { value: '250' } });

    await waitFor(() => expect(mockGetExecutionsCalls).toHaveLength(2));
    expect(lastCall()).toEqual({ page: 0, size: 250 });
  });

  // AC-4
  it('resets to the first page when the page size changes', async () => {
    mockResponse = mockPagedExecutions(0);
    await renderBlotter();
    await waitFor(() => expect(mockGetExecutionsCalls).toHaveLength(1));

    fireEvent.click(screen.getByText(/Next/));
    await waitFor(() => expect(lastCall()).toEqual({ page: 1, size: 100 }));

    fireEvent.change(screen.getByLabelText('Rows per page'), { target: { value: '500' } });

    await waitFor(() => expect(mockGetExecutionsCalls).toHaveLength(3));
    expect(lastCall()).toEqual({ page: 0, size: 500 });
  });

  // AC-5
  it('renders the partial last page', async () => {
    mockResponse = mockPagedExecutions;
    await renderBlotter();
    await waitFor(() => expect(mockGetExecutionsCalls).toHaveLength(1));

    fireEvent.click(screen.getByText(/Last/));
    await waitFor(() => expect(lastCall()).toEqual({ page: 2, size: 100 }));
    await waitFor(() => expect(mockGridProps.rowData).toHaveLength(50));
  });
});

// SPEC-0058 AC-8: columns fill the panel (fit to the grid's width), toolbar actions carry an icon.
describe('Blotter layout (SPEC-0058)', () => {
  beforeEach(() => {
    mockGridProps = null;
    mockSavedState = null;
    mockGetExecutionsCalls = [];
    mockResponse = mockExecutions;
  });

  it('fits the columns to the grid width, and keeps doing so as the grid resizes', async () => {
    render(<Blotter domainObject="Execution" />);
    await waitFor(() => expect(mockGridProps).not.toBeNull());

    expect(mockGridProps.autoSizeStrategy).toEqual({ type: 'fitGridWidth', defaultMinWidth: 110 });
    let fitted = 0;
    mockGridProps.onGridSizeChanged({ api: { sizeColumnsToFit: () => { fitted++; } } });
    mockGridProps.onNewColumnsLoaded({ api: { sizeColumnsToFit: () => { fitted++; } } });
    expect(fitted).toBe(2);
  });

  // New definitions on a render would reset the columns to their metamodel widths after the fit:
  // the paging grid ended at 1,460 of 1,818 px in the browser (SPEC-0058 AC-8).
  it('hands the grid the same column definitions on every render', async () => {
    render(<Blotter domainObject="Execution" />);
    await waitFor(() => expect(mockGetExecutionsCalls.length).toBeGreaterThan(0));
    const columnDefs = mockGridProps.columnDefs;

    fireEvent.click(screen.getByRole('button', { name: 'Refresh' }));
    await waitFor(() => expect(mockGetExecutionsCalls.length).toBeGreaterThan(1));

    expect(mockGridProps.columnDefs).toBe(columnDefs);
  });

  // AC-5: the blotter titles the detail modal by its object, in the singular.
  it('opens the detail modal titled by the singular object', async () => {
    render(<Blotter domainObject="Execution" />);
    await waitFor(() => expect(mockGridProps.rowData).toHaveLength(3));

    act(() => mockGridProps.onRowDoubleClicked({ data: mockExecutions.content[0] }));

    expect(document.querySelector('.detail-modal h2')?.textContent).toBe('Execution details');
  });

  // SPEC-0128 AC-1: a detail opened in REST mode shows its order's streamed updates too.
  it("a REST blotter's order detail shows a streamed update", async () => {
    render(<Blotter domainObject="Order" />);
    await waitFor(() => expect(mockGridProps?.onRowDoubleClicked).toBeDefined());

    act(() => mockGridProps.onRowDoubleClicked({ data: { orderId: 'O-1', symbol: 'AAPL', state: 'LIVE', eventId: 3 } }));
    await waitFor(() => expect(fakeLiveStream.open('orders')).toHaveLength(1));
    act(() => fakeLiveStream.emit('orders', {
      eventType: 'UPDATE', orderId: 'O-1', eventId: 4, sequenceNumber: 4, timestamp: '',
      order: { orderId: 'O-1', symbol: 'AAPL', side: 'BUY', state: 'FILLED' },
    }));

    expect(screen.getByRole('dialog', { name: 'Order details' }).textContent).toMatch(/FILLED/);
  });

  it('gives each toolbar action an icon and keeps its name', async () => {
    render(<Blotter domainObject="Execution" />);
    await waitFor(() => expect(mockGridProps).not.toBeNull());

    ['Columns', 'Refresh', 'Auto-Size'].forEach(name => {
      expect(screen.getByRole('button', { name }).querySelector('svg[aria-hidden="true"]')).not.toBeNull();
    });
    expect(screen.getByRole('button', { name: /^Filters/ }).querySelector('svg')).not.toBeNull();
  });
});

// AC-6: the public face of the project must not use emoji glyphs as UI chrome.
const EMOJI_PATTERN = /[\u{1F300}-\u{1FAFF}\u{2600}-\u{27BF}\u{2B00}-\u{2BFF}\u{FE0F}\u{25FB}-\u{25FE}\u{1F7E2}\u{1F7E1}\u{1F534}\u{26AA}]/u;

describe('Blotter professional chrome (SPEC-0054)', () => {
  beforeEach(() => {
    mockGridProps = null;
    mockGetExecutionsCalls = [];
    mockResponse = mockExecutions;
  });

  it('noEmojiInControls: toolbar and pagination contain no emoji glyphs', async () => {
    render(<Blotter domainObject="Execution" />);
    await waitFor(() => expect(mockGridProps).not.toBeNull());

    const container = document.querySelector('.blotter-container') as HTMLElement;
    expect(container.textContent).not.toMatch(EMOJI_PATTERN);
  });
});

// SPEC-0059: newest first by default, keyboard shortcuts, the shared toolbar.
describe('Blotter ergonomics (SPEC-0059)', () => {
  beforeEach(() => {
    mockColumnArgs = [];
    mockSavedState = null;
    mockSaveCalls = 0;
    mockGetExecutionsCalls = [];
    mockGetOrdersCalls = [];
    mockResponse = mockExecutions;
  });
  const lastExecSort = () => mockGetExecutionsCalls[mockGetExecutionsCalls.length - 1][1];

  it('executions load newest first by default', async () => {
    render(<Blotter domainObject="Execution" />);
    await waitFor(() => expect(mockGetExecutionsCalls.length).toBeGreaterThan(0));
    expect(lastExecSort()).toEqual({ field: 'id', direction: 'desc' });
  });

  it('a chosen sort replaces the default', async () => {
    render(<Blotter domainObject="Execution" />);
    await waitFor(() => expect(mockGetExecutionsCalls.length).toBeGreaterThan(0));
    await act(async () => {
      mockGridProps.onSortChanged({ api: { getColumnState: () => [{ colId: 'lastPx', sort: 'asc' }] } });
    });
    await waitFor(() => expect(lastExecSort()).toEqual({ field: 'lastPx', direction: 'asc' }));
  });

  it('orders keep their request: no sort unless the user chose one', async () => {
    render(<Blotter domainObject="Order" />);
    await waitFor(() => expect(mockGetOrdersCalls.length).toBeGreaterThan(0));
    expect(mockGetOrdersCalls[mockGetOrdersCalls.length - 1][1]).toBeUndefined();
  });

  it('keyboard shortcuts: F filters, C columns, R refresh, Enter details', async () => {
    render(<Blotter domainObject="Execution" />);
    await waitFor(() => expect(mockGetExecutionsCalls.length).toBeGreaterThan(0));

    const loads = mockGetExecutionsCalls.length;
    fireEvent.keyDown(document.body, { key: 'r' });
    await waitFor(() => expect(mockGetExecutionsCalls.length).toBe(loads + 1));

    fireEvent.keyDown(document.body, { key: 'f' });
    expect(document.querySelector('.filter-builder-modal')).not.toBeNull();
    fireEvent.keyDown(document, { key: 'Escape' });
    expect(document.querySelector('.filter-builder-modal')).toBeNull();

    fireEvent.keyDown(document.body, { key: 'c' });
    expect(document.querySelector('.modal-overlay')).not.toBeNull();
    fireEvent.keyDown(document, { key: 'Escape' });
    expect(document.querySelector('.modal-overlay')).toBeNull();

    await act(async () => {
      mockGridProps.onCellKeyDown({ event: { key: 'Enter' }, data: mockExecutions.content[0] });
    });
    expect(screen.getByRole('heading', { level: 2, name: 'Execution details' })).toBeInTheDocument();
  });

  it('shortcuts are ignored while typing in a text field; a focused checkbox does not block them', async () => {
    render(<Blotter domainObject="Execution" />);
    await waitFor(() => expect(mockGetExecutionsCalls.length).toBeGreaterThan(0));
    const field = document.createElement('input');
    field.type = 'text';
    document.body.appendChild(field);
    fireEvent.keyDown(field, { key: 'f' });
    field.remove();
    expect(document.querySelector('.filter-builder-modal')).toBeNull();
    const autoRefresh = screen.getByLabelText('Auto-refresh');
    fireEvent.keyDown(autoRefresh, { key: 'f' });
    expect(document.querySelector('.filter-builder-modal')).not.toBeNull();
  });

  it('an inactive blotter ignores shortcuts', async () => {
    render(<Blotter domainObject="Execution" active={false} />);
    fireEvent.keyDown(document.body, { key: 'f' });
    expect(document.querySelector('.filter-builder-modal')).toBeNull();
  });

  it('uses the shared toolbar with the history actions', async () => {
    render(<Blotter domainObject="Execution" />);
    const toolbar = await screen.findByTestId('blotter-toolbar');
    expect(toolbar.getAttribute('data-mode')).toBe('history');
    expect(screen.getByRole('button', { name: /Refresh/ }).getAttribute('title')).toBe('Refresh (R)');
    expect(screen.getByText('Auto-refresh')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: /Refresh/ }).getAttribute('aria-keyshortcuts')).toBe('R');
    expect(screen.queryByRole('button', { name: /Pause/ })).toBeNull();
    expect(screen.queryByRole('button', { name: /Connect|Disconnect/ })).toBeNull();
    expect(screen.queryByText('Include Snapshot')).toBeNull();
  });
});

// SPEC-0132: the grid has no column filters; Filters (the Filter Builder) is the only filter, and the
// query API applies it. Nothing from the grid can replace the Filter Builder's filters.
describe('Blotter filters (SPEC-0132)', () => {
  beforeEach(() => {
    mockSavedState = null;
    mockGetOrdersCalls = [];
    mockResponse = mockExecutions;
    mockFilterableFields = [
      { name: 'symbol', displayName: 'Symbol', type: 'string', required: false, filterable: true, sortable: true },
      { name: 'transactTime', displayName: 'Transact Time', type: 'date', required: false, filterable: true, sortable: true },
    ];
  });
  afterEach(() => { mockFilterableFields = []; });
  const lastOrderFilters = () => mockGetOrdersCalls[mockGetOrdersCalls.length - 1][0];

  // AC-1
  it('passes no onFilterChanged to the grid', async () => {
    render(<Blotter domainObject="Order" />);
    await waitFor(() => expect(mockGridProps).not.toBeNull());
    expect(mockGridProps.onFilterChanged).toBeUndefined();
  });

  // AC-3
  it('sends Filter Builder filters to the order search (SPEC-0132)', async () => {
    render(<Blotter domainObject="Order" />);
    await waitFor(() => expect(mockGetOrdersCalls.length).toBeGreaterThan(0));

    fireEvent.click(screen.getByRole('button', { name: /^Filters/ }));
    fireEvent.change(screen.getByLabelText('Field'), { target: { value: 'symbol' } });
    fireEvent.change(screen.getByLabelText('Operator'), { target: { value: '__like' } });
    fireEvent.change(screen.getByLabelText('Value'), { target: { value: 'AAP' } });
    fireEvent.click(screen.getByRole('button', { name: 'Apply Filters' }));

    await waitFor(() => expect(lastOrderFilters()).toEqual([
      { field: 'symbol', operation: '__like', value: 'AAP', value2: undefined },
    ]));
  });

  // AC-7, AC-6: a saved Today stays one relative filter in the blotter; the API service works out its bounds.
  it('counts a saved Today filter as one filter', async () => {
    mockSavedState = { ...saved(['orderId']), filters: [{ field: 'transactTime', operation: '__today', value: 'today' }] };
    render(<Blotter domainObject="Order" />);

    await waitFor(() => expect(lastOrderFilters()).toEqual([
      { field: 'transactTime', operation: '__today', value: 'today' },
    ]));
    expect(screen.getByRole('button', { name: /^Filters/ }).querySelector('.filter-badge')?.textContent).toBe('1');
  });
});
