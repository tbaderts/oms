import React from 'react';
import { act, fireEvent, render, screen } from '@testing-library/react';
import OrderExecutions, { ORDER_EXECUTION_COLUMNS } from './OrderExecutions';
import { dateTimeService } from '../services/DateTimeService';
import { fakeLiveStream } from '../testing/fakeLiveStream';
import { ExecutionEvent } from '../types/streaming';

// SPEC-0125: the order detail's Executions tab. The grid is stubbed; theme/gridModules.test.tsx
// runs the real one.
let mockGridProps: any;
vi.mock('ag-grid-react', () => ({
  AgGridReact: (props: any) => {
    mockGridProps = props;
    return <div data-testid="grid" data-rows={props.rowData?.length ?? 0} />;
  },
}));
vi.mock('../theme/agGridTheme', () => ({ omsGridTheme: {} }));

const mockGetOrderExecutions = vi.fn();
vi.mock('../services/OMSApiService', () => ({
  OMSApiService: {
    getInstance: async () => ({
      getOrderExecutions: (...args: any[]) => mockGetOrderExecutions(...args),
      getOrderEvents: async () => [],
      getOrderCommands: async () => [],
    }),
  },
}));

const order = { orderId: 'O1', rootOrderId: 'C1', symbol: 'AAPL' } as any;

const fill = (n: number, extra: object = {}) => ({
  id: n, orderId: 'O1', execId: `E-${n}`, execType: 'F', lastQty: 1000, lastPx: 170.01,
  cumQty: 1000 * n, leavesQty: 3000 - 1000 * n, avgPx: 170.01, lastMkt: 'XNAS',
  transactTime: `2026-12-14T09:00:0${n}Z`, ...extra,
});

const page = (content: object[], totalElements = content.length) =>
  ({ content, page: { totalElements, totalPages: 1, size: 500, number: 0 } });

/** The formatted text of a column's value, as the grid would show it. */
const formatted = (field: string, value: unknown) => {
  const col = ORDER_EXECUTION_COLUMNS.find((c) => c.field === field)!;
  const formatter = col.valueFormatter as (p: any) => string;
  return formatter ? formatter({ value }) : value;
};

const renderLoaded = async () => {
  render(<OrderExecutions order={order} />);
  await act(async () => undefined);
};

describe('OrderExecutions (SPEC-0125)', () => {
  beforeEach(() => {
    mockGridProps = undefined;
    mockGetOrderExecutions.mockReset();
  });

  // AC-3; SPEC-0131 AC-2: newest first, whatever order the page arrives in
  it('shows the executions in an ag-grid, newest first, formatted like the blotters', async () => {
    const rows = [fill(1), fill(2), fill(3)];
    mockGetOrderExecutions.mockResolvedValue(page([fill(2), fill(1), fill(3)]));

    await renderLoaded();

    expect(mockGetOrderExecutions).toHaveBeenCalledWith(order);
    expect(mockGridProps.rowData).toEqual([rows[2], rows[1], rows[0]]);
    expect(screen.getByText('Executions, newest first')).toBeInTheDocument();
    expect(mockGridProps.columnDefs.map((c: any) => c.field)).toEqual([
      'execId', 'orderId', 'symbol', 'execType', 'lastQty', 'lastPx', 'cumQty', 'leavesQty', 'avgPx', 'lastMkt', 'transactTime',
    ]);
    expect(mockGridProps.getRowId({ data: rows[0] })).toBe('O1|E-1');
    expect(formatted('lastQty', 1000)).toBe('1,000');
    expect(formatted('lastPx', 170.01)).toBe('170.01');
    expect(formatted('avgPx', 170)).toBe('170.00');
    expect(formatted('execType', 'F')).toBe('Trade');
    expect(mockGridProps.columnDefs.map((c: any) => c.headerName)).toEqual([
      'Exec ID', 'Order ID', 'Symbol', 'Exec Type', 'Last Qty', 'Last Px', 'Cum Qty', 'Leaves Qty', 'Avg Px', 'Last Mkt', 'Transact Time',
    ]);
    const time = formatted('transactTime', '2026-12-14T09:00:01Z');
    expect(time).toBe(dateTimeService.formatForDisplay('2026-12-14T09:00:01Z'));
    expect(time).not.toBe('');
    expect(ORDER_EXECUTION_COLUMNS.find((c) => c.field === 'lastQty')!.type).toBe('rightAligned');
  });

  // SPEC-0131 AC-4
  it("has a Symbol column after Order ID showing the fill's symbol", async () => {
    mockGetOrderExecutions.mockResolvedValue(page([fill(1, { symbol: 'AAPL' })]));
    await renderLoaded();

    const fields = mockGridProps.columnDefs.map((c: any) => c.field);
    expect(fields.indexOf('symbol')).toBe(fields.indexOf('orderId') + 1);
    const symbol = mockGridProps.columnDefs.find((c: any) => c.field === 'symbol');
    expect(symbol.headerName).toBe('Symbol');
    expect(symbol.valueFormatter).toBeUndefined();
    expect(symbol.valueGetter).toBeUndefined();
    expect(mockGridProps.rowData[0].symbol).toBe('AAPL');
  });

  // AC-4
  it('a click or Enter on a row opens the execution detail over the order', async () => {
    mockGetOrderExecutions.mockResolvedValue(page([fill(1), fill(2)]));
    await renderLoaded();

    act(() => mockGridProps.onRowClicked({ data: fill(1) }));
    const detail = screen.getByRole('dialog', { name: 'Execution details' });
    expect(detail.textContent).toContain('E-1');
    expect(screen.getByTestId('grid')).toBeInTheDocument();

    fireEvent.click(screen.getAllByRole('button', { name: 'Close' })[0]);
    expect(screen.queryByRole('dialog', { name: 'Execution details' })).toBeNull();

    act(() => mockGridProps.onCellKeyDown({ data: fill(2), event: new KeyboardEvent('keydown', { key: 'Enter' }) }));
    expect(screen.getByRole('dialog', { name: 'Execution details' }).textContent).toContain('E-2');

    // other keys do not open anything
    fireEvent.keyDown(document, { key: 'Escape' });
    act(() => mockGridProps.onCellKeyDown({ data: fill(1), event: new KeyboardEvent('keydown', { key: 'a' }) }));
    expect(screen.queryByRole('dialog', { name: 'Execution details' })).toBeNull();
  });

  // AC-6
  it('an order without executions says so', async () => {
    mockGetOrderExecutions.mockResolvedValue(page([]));
    await renderLoaded();

    expect(screen.getByText('No executions for this order')).toBeInTheDocument();
    expect(screen.queryByTestId('grid')).toBeNull();
  });

  // AC-7
  it('a failed load shows the error and Retry reloads', async () => {
    mockGetOrderExecutions.mockRejectedValueOnce(new Error('Request failed with status code 500'));
    mockGetOrderExecutions.mockResolvedValueOnce(page([fill(1)]));
    await renderLoaded();

    expect(screen.getByRole('alert').textContent).toContain('Request failed with status code 500');
    fireEvent.click(screen.getByRole('button', { name: 'Retry' }));
    await act(async () => undefined);

    expect(mockGetOrderExecutions).toHaveBeenCalledTimes(2);
    expect(screen.queryByRole('alert')).toBeNull();
    expect(mockGridProps.rowData).toHaveLength(1);
  });

  // AC-7 (proposal: "Retry/Refresh reloads it")
  it('Refresh reloads the executions', async () => {
    mockGetOrderExecutions.mockResolvedValueOnce(page([fill(1)]));
    mockGetOrderExecutions.mockResolvedValueOnce(page([fill(1), fill(2)]));
    await renderLoaded();
    expect(mockGridProps.rowData).toHaveLength(1);

    fireEvent.click(screen.getByRole('button', { name: 'Refresh executions' }));
    await act(async () => undefined);

    expect(mockGetOrderExecutions).toHaveBeenCalledTimes(2);
    expect(mockGridProps.rowData).toHaveLength(2);
  });

  // AC-8
  it('says when only the newest 500 are shown', async () => {
    const rows = Array.from({ length: 500 }, (_, i) => fill(1, { execId: `E-${i}` }));
    mockGetOrderExecutions.mockResolvedValue(page(rows, 750));
    await renderLoaded();
    expect(screen.getByText('Showing the newest 500 of 750 executions')).toBeInTheDocument();
  });

  it('has no note when every execution is shown', async () => {
    mockGetOrderExecutions.mockResolvedValue(page([fill(1), fill(2)]));
    await renderLoaded();
    expect(screen.queryByText(/Showing the newest/)).toBeNull();
  });
});

// SPEC-0128: the tab adds and updates the fills the stream reports, without Refresh.
describe('OrderExecutions live (SPEC-0128)', () => {
  const root = { orderId: 'R1', rootOrderId: 'R1', symbol: 'AAPL' };
  const rootFill = (n: number, extra: object = {}) => ({ ...fill(n), orderId: 'R1', rootOrderId: 'R1', orderVersion: n + 1, ...extra });
  const childFill = (n: number, extra: object = {}) => ({ ...fill(n), orderId: 'R1-C1', rootOrderId: 'R1', orderVersion: n + 1, ...extra });
  const event = (execution: Record<string, any>, eventType: ExecutionEvent['eventType'] = 'NEW'): ExecutionEvent =>
    ({ eventType, execId: execution.execId, orderId: execution.orderId, orderVersion: execution.orderVersion, timestamp: '', execution: execution as any });
  const subscribed = () => vi.waitFor(() => expect(fakeLiveStream.open('executions')).toHaveLength(1));

  beforeEach(() => {
    mockGridProps = undefined;
    mockGetOrderExecutions.mockReset();
  });

  // AC-3
  it('a streamed fill of the order or a child order appears without Refresh', async () => {
    mockGetOrderExecutions.mockResolvedValue(page([rootFill(1)]));
    render(<OrderExecutions order={root} />);
    await act(async () => undefined);
    await subscribed();
    expect(fakeLiveStream.open('executions')[0].filter).toMatchObject({
      filters: [{ field: 'rootOrderId', operator: 'EQ', value: 'R1' }], includeSnapshot: false,
    });

    act(() => fakeLiveStream.emit('executions', event(childFill(2))));

    expect(mockGridProps.rowData.map((r: any) => `${r.orderId}|${r.execId}`)).toEqual(['R1-C1|E-2', 'R1|E-1']);
    expect(mockGetOrderExecutions).toHaveBeenCalledTimes(1);

    // a fill of another tree is not this order's, even if the stream sent it
    act(() => fakeLiveStream.emit('executions', event({ ...fill(3), orderId: 'X1', rootOrderId: 'X1' })));
    expect(mockGridProps.rowData).toHaveLength(2);
  });

  // AC-3
  it("a child order's tab subscribes on its orderId", async () => {
    mockGetOrderExecutions.mockResolvedValue(page([fill(1)]));
    render(<OrderExecutions order={order} />);
    await act(async () => undefined);
    await subscribed();

    expect(fakeLiveStream.open('executions')[0].filter.filters).toEqual([{ field: 'orderId', operator: 'EQ', value: 'O1' }]);
    act(() => fakeLiveStream.emit('executions', event({ ...fill(2), orderId: 'O2' })));
    expect(mockGridProps.rowData).toHaveLength(1);
  });

  // AC-3: the first streamed fill of an order with none shows the grid
  it('the first fill of an order without fills shows the grid', async () => {
    mockGetOrderExecutions.mockResolvedValue(page([]));
    render(<OrderExecutions order={root} />);
    await act(async () => undefined);
    await subscribed();
    expect(screen.getByText('No executions for this order')).toBeInTheDocument();

    act(() => fakeLiveStream.emit('executions', event(rootFill(1))));

    expect(mockGridProps.rowData).toHaveLength(1);
    expect(screen.queryByText('No executions for this order')).toBeNull();
  });

  // SPEC-0169 AC-9: the tab follows its order's fills by id, so a leave event changes nothing here
  it('ignores a leave event', async () => {
    mockGetOrderExecutions.mockResolvedValue(page([rootFill(1)]));
    render(<OrderExecutions order={root} />);
    await act(async () => undefined);
    await subscribed();

    act(() => fakeLiveStream.emit('executions', {
      eventType: 'LEAVE', orderId: 'R1', execId: 'E-1', orderVersion: 9, timestamp: '', execution: null as any,
    }));

    expect(mockGridProps.rowData.map((r: any) => r.execId)).toEqual(['E-1']);
  });

  // AC-4
  it('a streamed correction or bust updates its row in place', async () => {
    mockGetOrderExecutions.mockResolvedValue(page([rootFill(1), rootFill(2)]));
    render(<OrderExecutions order={root} />);
    await act(async () => undefined);
    await subscribed();

    act(() => fakeLiveStream.emit('executions', event(rootFill(1, { status: 'BUSTED', orderVersion: 5 }), 'BUST')));
    expect(mockGridProps.rowData).toHaveLength(2);
    expect(mockGridProps.rowData[1]).toMatchObject({ execId: 'E-1', status: 'BUSTED' });

    // a repeat of a loaded row adds none; an older version changes nothing
    act(() => fakeLiveStream.emit('executions', event(rootFill(2))));
    act(() => fakeLiveStream.emit('executions', event(rootFill(1, { status: 'APPLIED', orderVersion: 2 }))));
    expect(mockGridProps.rowData).toHaveLength(2);
    expect(mockGridProps.rowData[1].status).toBe('BUSTED');
  });

  // review finding 3: the row keeps the exec type the venue reported, as a Refresh would show it
  it('a streamed bust keeps the loaded exec type', async () => {
    mockGetOrderExecutions.mockResolvedValue(page([rootFill(1)]));
    render(<OrderExecutions order={root} />);
    await vi.waitFor(() => expect(mockGridProps?.rowData).toHaveLength(1));

    act(() => fakeLiveStream.emit('executions', event(rootFill(1, { execType: 'H', status: 'BUSTED', orderVersion: 5 }), 'BUST')));

    expect(mockGridProps.rowData[0]).toMatchObject({ execType: 'F', status: 'BUSTED' });
  });

  // review finding 5: rows added live are not "the first" of a truncated load
  it('a fill streamed into a truncated list is counted without calling the rows the first', async () => {
    const rows = Array.from({ length: 500 }, (_, i) => rootFill(1, { execId: `E-${i}` }));
    mockGetOrderExecutions.mockResolvedValue(page(rows, 750));
    render(<OrderExecutions order={root} />);
    await vi.waitFor(() => expect(screen.getByText('Showing the newest 500 of 750 executions')).toBeInTheDocument());

    act(() => fakeLiveStream.emit('executions', event(rootFill(9, { execId: 'E-NEW' }))));

    expect(screen.getByText('Showing 501 of 751 executions')).toBeInTheDocument();
  });

  // SPEC-0131 AC-3
  it('a streamed fill takes its place, newest on top', async () => {
    mockGetOrderExecutions.mockResolvedValue(page([rootFill(1), rootFill(3)]));
    render(<OrderExecutions order={root} />);
    await vi.waitFor(() => expect(mockGridProps?.rowData).toHaveLength(2));
    await subscribed();

    act(() => fakeLiveStream.emit('executions', event(rootFill(4))));
    expect(mockGridProps.rowData.map((r: any) => r.execId)).toEqual(['E-4', 'E-3', 'E-1']);

    act(() => fakeLiveStream.emit('executions', event(rootFill(2))));
    expect(mockGridProps.rowData.map((r: any) => r.execId)).toEqual(['E-4', 'E-3', 'E-2', 'E-1']);
  });

  // AC-4
  it('a fill streamed during the load is kept', async () => {
    let resolve: (value: unknown) => void = () => undefined;
    mockGetOrderExecutions.mockReturnValue(new Promise((r) => { resolve = r; }));
    render(<OrderExecutions order={root} />);
    await subscribed();

    act(() => fakeLiveStream.emit('executions', event(rootFill(2))));
    await act(async () => resolve(page([rootFill(1)])));

    expect(mockGridProps.rowData.map((r: any) => r.execId)).toEqual(['E-2', 'E-1']);
  });

  // AC-6: the REST load comes after the subscription, so no fill falls between them
  it('loads once, after its subscription is active', async () => {
    let openAtLoad = -1;
    mockGetOrderExecutions.mockImplementation(async () => {
      openAtLoad = fakeLiveStream.open('executions').length;
      return page([rootFill(1)]);
    });
    render(<OrderExecutions order={root} />);
    await vi.waitFor(() => expect(mockGridProps?.rowData).toHaveLength(1));

    expect(openAtLoad).toBe(1);
    expect(mockGetOrderExecutions).toHaveBeenCalledTimes(1);
  });

  // AC-6 (review finding 1): opened while the stream is down, the tab catches up once it is back
  it('a tab opened while the stream is unavailable fetches again once connected', async () => {
    const warn = vi.spyOn(console, 'warn').mockImplementation(() => {});
    fakeLiveStream.connectSucceeds = false;
    mockGetOrderExecutions.mockResolvedValue(page([rootFill(1)]));
    render(<OrderExecutions order={root} />);
    await vi.waitFor(() => expect(mockGridProps?.rowData).toHaveLength(1));
    expect(screen.queryByRole('alert')).toBeNull();

    // a fill was made while the stream was down
    mockGetOrderExecutions.mockResolvedValue(page([rootFill(1), childFill(2)]));
    act(() => fakeLiveStream.setState('connected'));
    await subscribed();

    await vi.waitFor(() => expect(mockGridProps.rowData).toHaveLength(2));
    expect(mockGetOrderExecutions).toHaveBeenCalledTimes(2);
    warn.mockRestore();
  });

  // AC-6
  it('reloads after the connection comes back, to catch up on missed fills', async () => {
    const warn = vi.spyOn(console, 'warn').mockImplementation(() => {});
    mockGetOrderExecutions.mockResolvedValue(page([rootFill(1)]));
    render(<OrderExecutions order={root} />);
    await act(async () => undefined);
    await subscribed();

    mockGetOrderExecutions.mockResolvedValue(page([rootFill(1), rootFill(2)]));
    act(() => fakeLiveStream.drop());
    act(() => fakeLiveStream.setState('connected'));
    await subscribed();
    await act(async () => undefined);

    expect(mockGetOrderExecutions).toHaveBeenCalledTimes(2);
    expect(mockGridProps.rowData).toHaveLength(2);
    warn.mockRestore();
  });
});
