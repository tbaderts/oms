// AuthService.ts - Sign-in against the identity provider (SPEC-0097): OIDC authorization code with
// PKCE through oidc-client-ts. oms-core needs the access token on every API call.
import { User, UserManager, UserManagerSettings, WebStorageStateStore } from 'oidc-client-ts';

/** Where and as which client the SPA signs in; served by oms-ui's /api/config. */
export interface AuthSettings {
  authority: string;
  clientId: string;
  scope?: string;
}

/** Used when /api/config cannot be read (same defaults as the oms-ui server). */
export const DEFAULT_AUTH_SETTINGS: AuthSettings = {
  authority: 'http://localhost:8180/realms/oms',
  clientId: 'oms-ui',
  scope: 'openid profile',
};

type UserListener = (user: User | null) => void;
type ManagerFactory = (settings: UserManagerSettings) => UserManager;

/** The path to come back to after a sign-in (path, query and hash of the current page). */
function currentPath(): string {
  return window.location.pathname + window.location.search + window.location.hash;
}

export class AuthService {
  private static instance: AuthService | null = null;

  private manager: UserManager | null = null;
  private user: User | null = null;
  private redirecting = false;
  private listeners = new Set<UserListener>();

  private constructor(private readonly createManager: ManagerFactory) {}

  public static getInstance(): AuthService {
    if (!AuthService.instance) {
      AuthService.instance = new AuthService(settings => new UserManager(settings));
    }
    return AuthService.instance;
  }

  /** A fresh instance over the given UserManager factory, for tests. */
  public static createForTests(createManager: ManagerFactory): AuthService {
    return new AuthService(createManager);
  }

  /** Sets up the sign-in client once; later calls are ignored. */
  public configure(settings: AuthSettings): void {
    if (this.manager) return;
    // Back to the folder the app is served from (its context path), e.g. http://host/ or http://host/oms/.
    const appUrl = new URL('./', window.location.href).href;
    this.manager = this.createManager({
      authority: settings.authority,
      client_id: settings.clientId,
      scope: settings.scope ?? 'openid profile',
      redirect_uri: appUrl,
      post_logout_redirect_uri: appUrl,
      response_type: 'code', // PKCE (S256) is the library's default for the code flow
      automaticSilentRenew: true, // renews with the refresh token about a minute before expiry
      userStore: new WebStorageStateStore({ store: window.sessionStorage }),
    });
    this.manager.events.addUserLoaded(user => this.setUser(user));
    this.manager.events.addUserUnloaded(() => this.setUser(null));
    this.manager.events.addSilentRenewError(() => {
      void this.signInAgain();
    });
  }

  /**
   * Resolves with the signed-in user. Completes a sign-in when the identity provider redirected back
   * here (code and state in the URL), else uses a stored, unexpired user, else starts a sign-in:
   * the browser leaves the page and the promise resolves with null.
   */
  public async ensureSignedIn(): Promise<User | null> {
    const manager = this.requireManager();
    const params = new URLSearchParams(window.location.search);
    if (params.has('code') && params.has('state')) {
      const user = await manager.signinRedirectCallback();
      const back = typeof user.state === 'string' && user.state.startsWith('/') ? user.state : '/';
      window.history.replaceState({}, document.title, back);
      this.setUser(user);
      return user;
    }
    const stored = await manager.getUser();
    if (stored && !stored.expired) {
      this.setUser(stored);
      return stored;
    }
    await this.redirect();
    return null;
  }

  /** The current access token, or null when signed out or expired. */
  public async getAccessToken(): Promise<string | null> {
    if (!this.manager) return null;
    const user = await this.manager.getUser();
    return user && !user.expired ? user.access_token : null;
  }

  /** Whether a user is signed in already in this page (ensureSignedIn resolved, token unexpired). */
  public isSignedIn(): boolean {
    return this.user !== null && !this.user.expired;
  }

  /** The signed-in user's name, as oms-core records it as the principal. */
  public getUserName(): string | null {
    const profile = this.user?.profile;
    return (profile?.preferred_username as string | undefined) ?? profile?.sub ?? null;
  }

  /**
   * oms-core refused the token (401): forget the user and sign in again, back to this page. Only
   * the first call of a burst redirects.
   */
  public async signInAgain(): Promise<void> {
    if (this.redirecting || !this.manager) return;
    this.redirecting = true;
    await this.manager.removeUser();
    await this.manager.signinRedirect({ state: currentPath() });
  }

  public async signOut(): Promise<void> {
    await this.requireManager().signoutRedirect();
  }

  /** Called with the user whenever it changes (signed in, renewed, signed out); returns an unsubscribe. */
  public onUserChanged(listener: UserListener): () => void {
    this.listeners.add(listener);
    return () => this.listeners.delete(listener);
  }

  private async redirect(): Promise<void> {
    if (this.redirecting) return;
    this.redirecting = true;
    await this.requireManager().signinRedirect({ state: currentPath() });
  }

  private setUser(user: User | null): void {
    this.user = user;
    this.listeners.forEach(listener => listener(user));
  }

  private requireManager(): UserManager {
    if (!this.manager) throw new Error('AuthService.configure() was not called');
    return this.manager;
  }
}
