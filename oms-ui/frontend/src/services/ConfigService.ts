// ConfigService.ts - Fetch runtime configuration from Spring Boot backend
import { AuthSettings, DEFAULT_AUTH_SETTINGS } from './AuthService';

/**
 * Single source of truth for the default streaming URL.
 * Used only as a fallback when the backend config endpoint is unreachable
 * (e.g. running the React dev server standalone). In production the value
 * always comes from /api/config (oms.streaming.url on the backend).
 */
export const DEFAULT_STREAMING_URL = 'ws://localhost:7000/trade-blotter/stream';

/** Feature flags served by the backend /api/config endpoint */
export interface FeatureFlags {
  quotesEnabled: boolean;
  quoteRequestsEnabled: boolean;
  streamingEnabled: boolean;
}

export const DEFAULT_FEATURE_FLAGS: FeatureFlags = {
  quotesEnabled: false,
  quoteRequestsEnabled: false,
  streamingEnabled: true,
};

export interface AppConfig {
  appName: string;
  apiBaseUrl: string;
  streamingUrl?: string; // WebSocket URL for RSocket streaming
  maxStreamingRows?: number; // Rolling-window cap for streaming blotters
  features?: Partial<FeatureFlags>;
  /** Order entry (SPEC-0072): the session id this oms-ui sends its orders under. */
  orderEntry?: { sessionId?: string };
  /** Sign-in (SPEC-0097): the identity provider and the SPA's OIDC client. */
  auth?: AuthSettings;
}

/** The session id used when the backend config is unreachable (same default as the backend). */
export const DEFAULT_ORDER_ENTRY_SESSION_ID = 'OMS-UI';

/** Default cap for the streaming blotters' rolling window (a few thousand max). */
export const DEFAULT_MAX_STREAMING_ROWS = 2000;

/**
 * Sanitize a raw maxStreamingRows value: missing, non-numeric or non-positive
 * values fall back to the default.
 */
export function getMaxStreamingRows(): number {
  const value = ConfigService.getCachedConfig()?.maxStreamingRows;
  if (typeof value === 'number' && Number.isFinite(value) && value > 0) {
    return value;
  }
  return DEFAULT_MAX_STREAMING_ROWS;
}

export class ConfigService {
  private static config: AppConfig | null = null;
  private static loading: Promise<AppConfig> | null = null;

  public static async getConfig(): Promise<AppConfig> {
    if (this.config) {
      return this.config;
    }

    if (this.loading) {
      return this.loading;
    }

    this.loading = this.fetchConfig();
    this.config = await this.loading;
    this.loading = null;
    return this.config;
  }

  private static async fetchConfig(): Promise<AppConfig> {
    try {
      // Auto-detect context path
      const contextPath = this.getContextPath();
      const configUrl = `${contextPath}/api/config`;

      const response = await fetch(configUrl);
      if (!response.ok) {
        throw new Error(`Failed to fetch config: ${response.statusText}`);
      }

      const config: AppConfig = await response.json();
      return config;
    } catch (error) {
      console.warn('Failed to fetch config from backend, using defaults:', error);
      // Fallback to development defaults - use empty base URL to go through React dev proxy
      // In production, the config endpoint will provide the correct URL
      return {
        appName: 'OMS Admin Tool',
        apiBaseUrl: '',  // Empty = use relative URLs via proxy in dev
        streamingUrl: DEFAULT_STREAMING_URL,
        maxStreamingRows: DEFAULT_MAX_STREAMING_ROWS,
        features: DEFAULT_FEATURE_FLAGS,
        auth: DEFAULT_AUTH_SETTINGS,
      };
    }
  }

  /** The path the app is served under ('' at the root); oms-ui's own APIs live below it. */
  public static getContextPath(): string {
    const path = window.location.pathname;
    // Extract context path (e.g., /ri-oms/ from /ri-oms/index.html)
    const match = path.match(/^(\/[^/]+)\//);
    return match ? match[1] : '';
  }

  /** The session id order entry sends orders under (SPEC-0072). */
  public static getOrderEntrySessionId(): string {
    const value = this.config?.orderEntry?.sessionId;
    return value && value.trim() ? value : DEFAULT_ORDER_ENTRY_SESSION_ID;
  }

  public static getCachedConfig(): AppConfig | null {
    return this.config;
  }

  /**
   * Resolve feature flags from the loaded config, merged over defaults.
   * Safe to call before getConfig() — returns defaults in that case.
   */
  public static getFeatureFlags(): FeatureFlags {
    return { ...DEFAULT_FEATURE_FLAGS, ...(this.config?.features || {}) };
  }

  /**
   * Resolve the streaming rolling-window limit from the loaded config.
   * Missing, non-numeric or non-positive values fall back to the default.
   * Safe to call before getConfig() — returns the default in that case.
   */
  public static getMaxStreamingRows(): number {
    return getMaxStreamingRows();
  }
}
