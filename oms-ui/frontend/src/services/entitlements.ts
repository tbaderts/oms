// entitlements.ts - Which oms-ui features the signed-in user may use (SPEC-0129), decided only from
// what oms-core says the user may do: GET /api/query/me (SPEC-0130). oms-core derives that answer
// from the rules it enforces, so oms-ui holds no copy of them and reads no roles from the token.
// This table says what each feature uses, not who may use it.

/** The top-level features of oms-ui that depend on what the user may do. */
export type Feature = 'orders' | 'executions' | 'orderEntry' | 'outbox' | 'deadLetters';

/** What the signed-in user may do, as GET /api/query/me answers it. */
export interface UserEntitlements {
  user: string;
  /** The command types the command API accepts from the user. */
  commandTypes: string[];
  /** Whether the Admin operations (outbox, dead letters, redrive) are open to the user. */
  admin: boolean;
}

/** No answer (not fetched yet, or the request failed): only what every signed-in user may do. */
export const NO_ENTITLEMENTS: UserEntitlements = { user: '', commandTypes: [], admin: false };

/** Whether the user may use `feature`, by what the feature sends or reads. */
export function isEntitled(feature: Feature, entitlements: UserEntitlements): boolean {
  switch (feature) {
    case 'orders':
    case 'executions':
      return true; // queries are open to every signed-in user
    case 'orderEntry':
      return entitlements.commandTypes.includes('OrderCreateCmd');
    case 'outbox':
    case 'deadLetters':
      return entitlements.admin;
  }
}
