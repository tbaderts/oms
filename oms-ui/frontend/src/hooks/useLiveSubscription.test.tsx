// SPEC-0128: the subscription a live dialog holds: made on mount, made again when the connection
// comes back, silent on failure, cancelled on unmount.
import { act, render, waitFor } from '@testing-library/react';
import React from 'react';
import { useLiveSubscription, LiveSubscriptionOptions } from './useLiveSubscription';
import { fakeLiveStream } from '../testing/fakeLiveStream';
import { OrderEvent } from '../types/streaming';

const Probe: React.FC<Partial<LiveSubscriptionOptions<OrderEvent>>> = (props) => {
  useLiveSubscription<OrderEvent>({
    stream: 'orders',
    conditions: [{ field: 'orderId', operator: 'EQ', value: 'O-1' }],
    includeSnapshot: true,
    snapshotLimit: 1,
    onEvent: () => {},
    ...props,
  });
  return null;
};

describe('useLiveSubscription (SPEC-0128)', () => {
  it('connects and subscribes with its filter', async () => {
    const onEvent = vi.fn();
    render(<Probe onEvent={onEvent} />);

    await waitFor(() => expect(fakeLiveStream.open('orders')).toHaveLength(1));
    expect(fakeLiveStream.open('orders')[0].filter).toEqual({
      logicalOperator: 'AND',
      filters: [{ field: 'orderId', operator: 'EQ', value: 'O-1' }],
      includeSnapshot: true,
      snapshotLimit: 1,
    });
    const event = { eventType: 'UPDATE', orderId: 'O-1' } as OrderEvent;
    act(() => fakeLiveStream.emit('orders', event));
    expect(onEvent).toHaveBeenCalledWith(event);
  });

  it('subscribes to nothing without conditions', async () => {
    render(<Probe conditions={null} />);
    await act(async () => {});
    expect(fakeLiveStream.subscriptions).toHaveLength(0);
  });

  // AC-6
  it('a failed connect leaves the data and subscribes when connected', async () => {
    const warn = vi.spyOn(console, 'warn').mockImplementation(() => {});
    const onUnavailable = vi.fn();
    const onSubscribed = vi.fn();
    fakeLiveStream.connectSucceeds = false;
    render(<Probe onUnavailable={onUnavailable} onSubscribed={onSubscribed} />);
    await waitFor(() => expect(onUnavailable).toHaveBeenCalledTimes(1));
    expect(fakeLiveStream.open('orders')).toHaveLength(0);
    expect(onSubscribed).not.toHaveBeenCalled();

    act(() => fakeLiveStream.setState('connected'));
    await waitFor(() => expect(fakeLiveStream.open('orders')).toHaveLength(1));
    expect(onSubscribed).toHaveBeenCalledWith(true);
    warn.mockRestore();
  });

  // AC-6
  it('a dropped stream resubscribes on reconnect and says so', async () => {
    const warn = vi.spyOn(console, 'warn').mockImplementation(() => {});
    const onSubscribed = vi.fn();
    render(<Probe onSubscribed={onSubscribed} />);
    await waitFor(() => expect(fakeLiveStream.open('orders')).toHaveLength(1));
    expect(onSubscribed.mock.calls).toEqual([[true]]);

    act(() => fakeLiveStream.drop());
    expect(fakeLiveStream.open('orders')).toHaveLength(0);
    act(() => fakeLiveStream.setState('connected'));

    await waitFor(() => expect(fakeLiveStream.open('orders')).toHaveLength(1));
    expect(onSubscribed.mock.calls).toEqual([[true], [false]]);
    expect(fakeLiveStream.subscriptions).toHaveLength(2);
    warn.mockRestore();
  });

  // AC-7
  it('unmount unsubscribes and removes the listener', async () => {
    const { unmount } = render(<Probe />);
    await waitFor(() => expect(fakeLiveStream.open('orders')).toHaveLength(1));
    unmount();
    expect(fakeLiveStream.subscriptions.every(s => s.unsubscribed)).toBe(true);
    expect(fakeLiveStream.listenerCount).toBe(0);
  });

  it('a new filter replaces the subscription', async () => {
    const { rerender } = render(<Probe />);
    await waitFor(() => expect(fakeLiveStream.open('orders')).toHaveLength(1));
    rerender(<Probe conditions={[{ field: 'orderId', operator: 'EQ', value: 'O-2' }]} />);
    await waitFor(() => expect(fakeLiveStream.open('orders')[0]?.filter.filters[0].value).toBe('O-2'));
    expect(fakeLiveStream.open('orders')).toHaveLength(1);
    expect(fakeLiveStream.subscriptions[0].unsubscribed).toBe(true);
  });
});
