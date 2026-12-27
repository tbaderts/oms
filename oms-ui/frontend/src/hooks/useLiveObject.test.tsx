// SPEC-0128: what a live detail shows when the stream reports its object.
import { act, renderHook, waitFor } from '@testing-library/react';
import { useLiveObject } from './useLiveObject';
import { fakeLiveStream } from '../testing/fakeLiveStream';

describe('useLiveObject (SPEC-0128)', () => {
  // review finding 4: a REST-loaded order's txNr follows the stream's version
  it("a REST order's txNr follows the streamed version", async () => {
    const loaded = { orderId: 'O-1', txNr: 3, state: 'LIVE' };
    const { result } = renderHook(() => useLiveObject('Order', loaded));
    await waitFor(() => expect(fakeLiveStream.open('orders')).toHaveLength(1));

    act(() => fakeLiveStream.emit('orders', {
      eventType: 'UPDATE', orderId: 'O-1', eventId: 4, sequenceNumber: 4, timestamp: '',
      order: { orderId: 'O-1', symbol: 'AAPL', side: 'BUY', state: 'FILLED' },
    }));

    expect(result.current).toMatchObject({ txNr: 4, eventId: 4, state: 'FILLED' });
  });

  it('a streamed order keeps no txNr it did not have', async () => {
    const loaded = { orderId: 'O-1', eventId: 3 };
    const { result } = renderHook(() => useLiveObject('Order', loaded));
    await waitFor(() => expect(fakeLiveStream.open('orders')).toHaveLength(1));
    act(() => fakeLiveStream.emit('orders', {
      eventType: 'UPDATE', orderId: 'O-1', eventId: 4, sequenceNumber: 4, timestamp: '',
      order: { orderId: 'O-1', symbol: 'AAPL', side: 'BUY' },
    }));
    expect(result.current).not.toHaveProperty('txNr');
  });

  // review finding 3: the execution keeps the exec type the venue reported
  it('a streamed bust keeps the loaded exec type', async () => {
    const loaded = { orderId: 'O-1', execId: 'E-1', execType: 'F', orderVersion: 4 };
    const { result } = renderHook(() => useLiveObject('Execution', loaded));
    await waitFor(() => expect(fakeLiveStream.open('executions')).toHaveLength(1));
    act(() => fakeLiveStream.emit('executions', {
      eventType: 'BUST', orderId: 'O-1', execId: 'E-1', sequenceNumber: 5, timestamp: '',
      execution: { orderId: 'O-1', execId: 'E-1', execType: 'H', status: 'BUSTED', orderVersion: 5 } as any,
    }));
    expect(result.current).toMatchObject({ execType: 'F', status: 'BUSTED' });
  });

  // SPEC-0169 AC-9: an object followed by its id never leaves; if the server says so, the dialog keeps it
  it('ignores a leave event', async () => {
    const order = { orderId: 'O-1', eventId: 3, state: 'LIVE' };
    const { result: orderResult } = renderHook(() => useLiveObject('Order', order));
    const execution = { orderId: 'O-1', execId: 'E-1', orderVersion: 3, status: 'APPLIED' };
    const { result: executionResult } = renderHook(() => useLiveObject('Execution', execution));
    await waitFor(() => expect(fakeLiveStream.open('orders')).toHaveLength(1));
    await waitFor(() => expect(fakeLiveStream.open('executions')).toHaveLength(1));

    act(() => {
      fakeLiveStream.emit('orders', {
        eventType: 'LEAVE', orderId: 'O-1', eventId: 4, sequenceNumber: 4, timestamp: '', order: null as any,
      });
      fakeLiveStream.emit('executions', {
        eventType: 'LEAVE', orderId: 'O-1', execId: 'E-1', sequenceNumber: 4, timestamp: '', execution: null as any,
      });
    });

    expect(orderResult.current).toEqual(order);
    expect(executionResult.current).toEqual(execution);
  });

  it('other domain objects are returned as given, with no subscription', async () => {
    const data = { id: 'Q-1' };
    const { result } = renderHook(() => useLiveObject('Quote', data));
    await act(async () => undefined);
    expect(result.current).toBe(data);
    expect(fakeLiveStream.subscriptions).toHaveLength(0);
  });
});
