// Test helper (SPEC-0130): entitlements answers as oms-core's GET /api/query/me would serve them.
import type { UserEntitlements } from '../services/entitlements';

/** A user entitled to every feature (oms-client, oms-trader and oms-ops): Order Entry, Outbox and Dead letters. */
export const ALL_ENTITLEMENTS: UserEntitlements = {
  user: 'trader-1',
  commandTypes: [
    'ExecutionBustCmd', 'ExecutionCorrectCmd', 'ExecutionWhackCmd', 'OrderCancelRequestCmd', 'OrderCloseCmd',
    'OrderCreateCmd', 'OrderExpireCmd', 'OrderPlaceCmd', 'OrderReplaceRequestCmd',
  ],
  admin: true,
};

/**
 * An OMSApiService module that answers only the entitlements, for App tests that make no other API
 * call. Use as
 *   vi.mock('./services/OMSApiService', async () => (await import('./testing/entitlements')).omsApiServiceModule());
 */
export function omsApiServiceModule(entitlements: UserEntitlements = ALL_ENTITLEMENTS) {
  return { OMSApiService: { getInstance: async () => ({ getMyEntitlements: async () => entitlements }) } };
}
