// SPEC-0130 AC-6, AC-9: oms-ui's features follow what oms-core says the user may do (GET
// /api/query/me), never the roles in the token.
import { isEntitled, NO_ENTITLEMENTS, UserEntitlements } from './entitlements';

const answer = (commandTypes: string[], admin: boolean): UserEntitlements => ({ user: 'u-1', commandTypes, admin });

describe('entitlements (SPEC-0130)', () => {
  it('decides from the answer, not from roles', () => {
    const client = answer(['OrderCancelRequestCmd', 'OrderCreateCmd', 'OrderPlaceCmd'], false);
    expect(['orders', 'executions', 'orderEntry'].every((f) => isEntitled(f as any, client))).toBe(true);
    expect(isEntitled('outbox', client)).toBe(false);
    expect(isEntitled('deadLetters', client)).toBe(false);

    const ops = answer(['ExecutionBustCmd', 'OrderCloseCmd'], true);
    expect(isEntitled('outbox', ops)).toBe(true);
    expect(isEntitled('deadLetters', ops)).toBe(true);
    expect(isEntitled('orderEntry', ops)).toBe(false);

    // a trader that may place but not create orders has no order entry
    expect(isEntitled('orderEntry', answer(['OrderPlaceCmd'], false))).toBe(false);
  });

  it('without an answer only orders and executions are offered', () => {
    expect(NO_ENTITLEMENTS).toEqual({ user: '', commandTypes: [], admin: false });
    expect(isEntitled('orders', NO_ENTITLEMENTS)).toBe(true);
    expect(isEntitled('executions', NO_ENTITLEMENTS)).toBe(true);
    expect(['orderEntry', 'outbox', 'deadLetters'].some((f) => isEntitled(f as any, NO_ENTITLEMENTS))).toBe(false);
  });
});
