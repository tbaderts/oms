// SPEC-0128: an open order or execution detail shows what the stream says about its object.
import React from 'react';
import { act, fireEvent, render, screen, waitFor } from '@testing-library/react';
import DetailModal from './DetailModal';
import { fakeLiveStream } from '../testing/fakeLiveStream';
import { ExecutionEvent, OrderEvent } from '../types/streaming';

let mockGridProps: any;
const mockGetOrderExecutions = vi.fn();

// The Executions tab's grid is stubbed, as in DetailModal.test.tsx.
vi.mock('ag-grid-react', () => ({
  AgGridReact: (props: any) => {
    mockGridProps = props;
    return <div data-testid="executions-grid" />;
  },
}));
vi.mock('../theme/agGridTheme', () => ({ omsGridTheme: {} }));
vi.mock('../services/OMSApiService', () => ({
  OMSApiService: {
    getInstance: async () => ({
      getOrderExecutions: (...args: any[]) => mockGetOrderExecutions(...args),
      getOrderEvents: async () => [],
      getOrderCommands: async () => [],
    }),
  },
}));

const order = { orderId: 'O-1', rootOrderId: 'O-1', symbol: 'AAPL', state: 'LIVE', cumQty: 0, orderQty: 100, eventId: 3 };
const fill = {
  id: 7, orderId: 'O-1', execId: 'E-1', execType: 'F', status: 'APPLIED', lastQty: 100, lastPx: 170.01,
  orderVersion: 4, transactTime: '2026-12-14T09:00:00Z',
};

const orderEvent = (o: Record<string, unknown>, eventId: number, eventType: OrderEvent['eventType'] = 'UPDATE'): OrderEvent =>
  ({ eventType, orderId: o.orderId as string, eventId, sequenceNumber: eventId, timestamp: '', order: { ...o, eventId } as any });

const executionEvent = (e: Record<string, unknown>, eventType: ExecutionEvent['eventType'] = 'BUST'): ExecutionEvent =>
  ({ eventType, execId: e.execId as string, orderId: e.orderId as string, sequenceNumber: 0, timestamp: '', execution: e as any });

const details = () => document.getElementById('detail-panel-details') as HTMLElement;

const subscribed = async (stream: 'orders' | 'executions', count = 1) =>
  waitFor(() => expect(fakeLiveStream.open(stream)).toHaveLength(count));

beforeEach(() => {
  mockGridProps = undefined;
  mockGetOrderExecutions.mockReset().mockResolvedValue({
    content: [fill], page: { totalElements: 1, totalPages: 1, size: 500, number: 0 },
  });
});

describe('a live order detail (SPEC-0128)', () => {
  // AC-1
  it("an order's detail shows a streamed update of that order and keeps its tab", async () => {
    render(<DetailModal data={order} title="Order details" domainObject="Order" onClose={() => undefined} />);
    await subscribed('orders');
    expect(fakeLiveStream.open('orders')[0].filter).toMatchObject({
      filters: [{ field: 'orderId', operator: 'EQ', value: 'O-1' }], includeSnapshot: true, snapshotLimit: 1,
    });
    expect(details().textContent).not.toMatch(/FILLED/);

    fireEvent.click(screen.getByRole('tab', { name: 'Executions' }));
    act(() => fakeLiveStream.emit('orders', orderEvent({ ...order, state: 'FILLED', cumQty: 100, price: 170.5 }, 4)));

    expect(screen.getByRole('dialog', { name: 'Order details' })).toBeInTheDocument();
    expect(screen.getByRole('tab', { name: 'Executions' }).getAttribute('aria-selected')).toBe('true');
    fireEvent.click(screen.getByRole('tab', { name: 'Details' }));
    expect(details().textContent).toMatch(/FILLED/);
    expect(details().textContent).toMatch(/Price170\.50/);
  });

  // AC-2
  it("updates of other orders do not change the order's detail", async () => {
    render(<DetailModal data={order} title="Order details" domainObject="Order" onClose={() => undefined} />);
    await subscribed('orders');
    const before = details().textContent;

    act(() => fakeLiveStream.emit('orders', orderEvent({ ...order, orderId: 'O-2', state: 'FILLED', cumQty: 100 }, 9)));

    expect(details().textContent).toBe(before);
  });

  // AC-2
  it('an older version does not replace a newer one', async () => {
    render(<DetailModal data={order} title="Order details" domainObject="Order" onClose={() => undefined} />);
    await subscribed('orders');
    act(() => fakeLiveStream.emit('orders', orderEvent({ ...order, state: 'FILLED', price: 170.5 }, 5)));
    act(() => fakeLiveStream.emit('orders', orderEvent({ ...order, state: 'LIVE', price: 160 }, 4)));

    expect(details().textContent).toMatch(/FILLED/);
    expect(details().textContent).toMatch(/Price170\.50/);
  });

  it('a field the stream does not carry keeps its loaded value', async () => {
    render(<DetailModal data={{ ...order, account: 'ACC-9' }} title="Order details" domainObject="Order" onClose={() => undefined} />);
    await subscribed('orders');
    act(() => fakeLiveStream.emit('orders', orderEvent({ orderId: 'O-1', state: 'FILLED' }, 4)));

    expect(details().textContent).toMatch(/ACC-9/);
    expect(details().textContent).toMatch(/FILLED/);
  });

  // AC-6
  it('the detail keeps its data while disconnected and catches up after', async () => {
    const warn = vi.spyOn(console, 'warn').mockImplementation(() => {});
    render(<DetailModal data={order} title="Order details" domainObject="Order" onClose={() => undefined} />);
    await subscribed('orders');

    act(() => fakeLiveStream.drop());
    expect(screen.queryByRole('alert')).toBeNull();
    expect(details().textContent).toMatch(/LIVE/);

    act(() => fakeLiveStream.setState('connected'));
    await subscribed('orders');
    // the new subscription's snapshot is the order as it is now
    act(() => fakeLiveStream.emit('orders', orderEvent({ ...order, state: 'FILLED', cumQty: 100 }, 6, 'SNAPSHOT')));
    expect(details().textContent).toMatch(/FILLED/);
    warn.mockRestore();
  });

  // AC-6
  it('an unreachable stream leaves the detail as loaded, with no error', async () => {
    const warn = vi.spyOn(console, 'warn').mockImplementation(() => {});
    fakeLiveStream.connectSucceeds = false;
    render(<DetailModal data={order} title="Order details" domainObject="Order" onClose={() => undefined} />);
    await waitFor(() => expect(warn).toHaveBeenCalled());

    expect(screen.queryByRole('alert')).toBeNull();
    expect(details().textContent).toMatch(/AAPL/);
    warn.mockRestore();
  });
});

describe('a live execution detail (SPEC-0128)', () => {
  // AC-5
  it("an execution's detail shows a streamed update", async () => {
    render(<DetailModal data={fill} title="Execution details" domainObject="Execution" onClose={() => undefined} />);
    await subscribed('executions');
    expect(fakeLiveStream.open('executions')[0].filter).toMatchObject({
      filters: [{ field: 'execId', operator: 'EQ', value: 'E-1' }, { field: 'orderId', operator: 'EQ', value: 'O-1' }],
      includeSnapshot: true, snapshotLimit: 1,
    });
    const dialog = screen.getByRole('dialog', { name: 'Execution details' });
    expect(dialog.textContent).toMatch(/100 @ 170\.01/);

    act(() => fakeLiveStream.emit('executions', executionEvent({ ...fill, lastQty: 60, cumQty: 60, orderVersion: 5 }, 'CORRECT')));
    expect(dialog.textContent).toMatch(/60 @ 170\.01/);

    // another order's fill with the same execId is not this one
    act(() => fakeLiveStream.emit('executions', executionEvent({ ...fill, orderId: 'O-2', lastQty: 99, orderVersion: 9 })));
    expect(dialog.textContent).not.toMatch(/99 @/);
    // nor does an older version of this one replace the newer
    act(() => fakeLiveStream.emit('executions', executionEvent({ ...fill, lastQty: 30, orderVersion: 4 }, 'CORRECT')));
    expect(dialog.textContent).toMatch(/60 @ 170\.01/);
  });

  // AC-5
  it('the execution opened from the Executions tab updates live', async () => {
    render(<DetailModal data={order} title="Order details" domainObject="Order" onClose={() => undefined} />);
    fireEvent.click(screen.getByRole('tab', { name: 'Executions' }));
    await act(async () => undefined);
    act(() => mockGridProps.onRowClicked({ data: fill }));
    const execution = screen.getByRole('dialog', { name: 'Execution details' });
    await waitFor(() => expect(fakeLiveStream.open('executions').some(s => s.filter.filters[0].field === 'execId')).toBe(true));

    act(() => fakeLiveStream.emit('executions', executionEvent({ ...fill, lastQty: 60, orderVersion: 5 }, 'CORRECT')));

    expect(execution.textContent).toMatch(/60 @ 170\.01/);
  });

  // AC-7
  it('closing the dialogs cancels their subscriptions', async () => {
    const { unmount } = render(<DetailModal data={order} title="Order details" domainObject="Order" onClose={() => undefined} />);
    fireEvent.click(screen.getByRole('tab', { name: 'Executions' }));
    await act(async () => undefined);
    act(() => mockGridProps.onRowClicked({ data: fill }));
    await waitFor(() => expect(fakeLiveStream.open('executions').length).toBeGreaterThanOrEqual(1));
    await subscribed('orders');

    unmount();

    expect(fakeLiveStream.subscriptions.length).toBeGreaterThanOrEqual(2);
    expect(fakeLiveStream.subscriptions.every(s => s.unsubscribed)).toBe(true);
    expect(fakeLiveStream.listenerCount).toBe(0);
  });
});
