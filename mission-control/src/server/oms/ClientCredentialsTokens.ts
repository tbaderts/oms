import { fetch } from 'undici';

export interface TokenSettings {
  tokenUri: string;
  clientId: string;
  clientSecret: string;
}

/** Renew this long before the token expires. */
const MARGIN_MS = 30_000;

/**
 * Bearer tokens for oms-core's API (SPEC-0097), from the development identity provider with the
 * client-credentials grant, as one confidential client, like the smoke scripts
 * (oms-core/scripts/OmsAuth.psm1). One token is shared and renewed before expiry.
 */
export class ClientCredentialsTokens {
  private current: { token: string; renewAt: number } | null = null;
  private pending: Promise<string> | null = null;

  constructor(readonly settings: TokenSettings) {}

  /** A valid token, fetched when there is none or it is about to expire. Throws when it cannot be fetched. */
  async token(): Promise<string> {
    if (this.current && Date.now() < this.current.renewAt) return this.current.token;
    this.pending ??= this.fetchToken().finally(() => (this.pending = null));
    return this.pending;
  }

  /** Forget the token, after oms-core refused it. */
  invalidate(): void {
    this.current = null;
  }

  private async fetchToken(): Promise<string> {
    const { tokenUri, clientId, clientSecret } = this.settings;
    let res;
    try {
      res = await fetch(tokenUri, {
        method: 'POST',
        headers: {
          authorization: `Basic ${Buffer.from(`${clientId}:${clientSecret}`).toString('base64')}`,
          'content-type': 'application/x-www-form-urlencoded',
        },
        body: 'grant_type=client_credentials',
        signal: AbortSignal.timeout(5000),
      });
    } catch (e) {
      // The URI, never the secret.
      throw new Error(`token endpoint ${tokenUri} unreachable: ${(e as Error).message}`);
    }
    const body = (await res.json().catch(() => null)) as { access_token?: string; expires_in?: number } | null;
    if (!res.ok || !body?.access_token) throw new Error(`token endpoint ${tokenUri} answered HTTP ${res.status}`);
    this.current = { token: body.access_token, renewAt: Date.now() + Math.max(0, (body.expires_in ?? 60) * 1000 - MARGIN_MS) };
    return body.access_token;
  }
}

/** Who sends a command to oms-core: a client application, the venue, or an operator. */
export type OmsRole = 'client' | 'venue' | 'ops';
export type RoleTokens = Record<OmsRole, ClientCredentialsTokens>;

/** The development client of each role, from the environment, else the compose stack's dev defaults. */
export function roleTokens(env: NodeJS.ProcessEnv): RoleTokens {
  const tokenUri = env.OMS_TOKEN_URI || 'http://localhost:8180/realms/oms/protocol/openid-connect/token';
  const tokens = (clientId: string, clientSecret: string) => new ClientCredentialsTokens({ tokenUri, clientId, clientSecret });
  return {
    client: tokens(env.OMS_DEV_TOOLS_CLIENT_ID || 'oms-dev-tools', env.OMS_DEV_TOOLS_CLIENT_SECRET || 'dev-tools-secret'),
    venue: tokens(env.OMS_VENUE_DEV_CLIENT_ID || 'oms-venue-dev', env.OMS_VENUE_DEV_SECRET || 'dev-venue-secret'),
    ops: tokens(env.OMS_OPS_DEV_CLIENT_ID || 'oms-ops-dev', env.OMS_OPS_DEV_SECRET || 'dev-ops-secret'),
  };
}
