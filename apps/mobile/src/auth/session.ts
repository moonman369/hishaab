import { ApiProblem, parseProblem } from '@hishaab/core';
import { type TokenPair, type TokenStore, toTokenPair } from './tokens';

export type FetchFn = (url: string, init?: RequestInit) => Promise<Response>;

export interface SessionOptions {
  /** Backend origin, no trailing slash. */
  apiBase: string;
  tokens: TokenStore;
  fetch: FetchFn;
  now?: () => number;
  /** Called when the server ends the session (refresh reused/invalid/expired). Never touches the device token. */
  onSignedOut?: (reason: string) => void;
}

/** R-M010-3: refresh when the access token has less than this left. */
const REFRESH_MARGIN_MS = 60_000;
const SIGN_OUT_CODES = new Set(['REFRESH_TOKEN_REUSED', 'INVALID_REFRESH_TOKEN']);

type HeaderMap = Record<string, string>;

function toRecord(h: RequestInit['headers']): HeaderMap {
  if (h === undefined || h === null) return {};
  if (Array.isArray(h)) return Object.fromEntries(h);
  if (typeof Headers !== 'undefined' && h instanceof Headers) {
    const out: HeaderMap = {};
    h.forEach((v, k) => {
      out[k] = v;
    });
    return out;
  }
  return { ...(h as HeaderMap) };
}

/**
 * The mobile side of the API client (SPEC-M010): base URL, bearer token, single-flight refresh, one retry.
 * `request` is installed as the `packages/api` fetcher (`setApiFetcher`).
 */
export class Session {
  private readonly now: () => number;
  private pair: TokenPair | null = null;
  private loading: Promise<TokenPair | null> | null = null;
  private loaded = false;
  private refreshing: Promise<TokenPair> | null = null;
  /** Dev-only HTTP Basic credentials, in memory only (R-M010-6). */
  private basic: string | null = null;
  private signedOutListener: ((reason: string) => void) | undefined;

  constructor(private readonly opts: SessionOptions) {
    this.now = opts.now ?? Date.now;
    this.signedOutListener = opts.onSignedOut;
  }

  setOnSignedOut(listener: ((reason: string) => void) | undefined): void {
    this.signedOutListener = listener;
  }

  async isSignedIn(): Promise<boolean> {
    return this.basic !== null || (await this.current()) !== null;
  }

  /** R-M010-1: the pair is stored before anything uses it. */
  async signInWithGoogle(idToken: string): Promise<void> {
    const res = await this.raw('/api/v1/auth/mobile/google', { method: 'POST', body: JSON.stringify({ idToken }) });
    const pair = toTokenPair(await this.body<unknown>(res));
    await this.opts.tokens.write(pair);
    this.setPair(pair);
    this.basic = null;
  }

  /** Development builds only (EXPO_PUBLIC_PASSWORD_LOGIN). Nothing is written to storage. */
  signInWithPassword(username: string, password: string): void {
    this.basic = `Basic ${btoa(`${username}:${password}`)}`;
  }

  /** R-M010-5: best-effort logout, then local tokens are cleared either way. */
  async signOut(): Promise<void> {
    const pair = await this.current();
    if (pair) {
      try {
        await this.raw('/api/v1/auth/logout', { method: 'POST', body: JSON.stringify({ refreshToken: pair.refreshToken }) });
      } catch {
        // offline or already revoked: signing out locally is what matters
      }
    }
    this.basic = null;
    await this.opts.tokens.clear();
    this.setPair(null);
  }

  /** The `ApiFetcher` for packages/api: resolves with the parsed body, throws `ApiProblem`. */
  request = async <T>(path: string, init: RequestInit = {}): Promise<T> => {
    if (this.basic !== null) return this.body<T>(await this.raw(path, init, this.basic));

    let pair = await this.current();
    if (pair === null) throw new ApiProblem(401, 'NOT_SIGNED_IN', null);
    if (Date.parse(pair.accessTokenExpiresAt) - this.now() < REFRESH_MARGIN_MS) pair = await this.refresh();

    let res = await this.raw(path, init, `Bearer ${pair.accessToken}`);
    if (res.status === 401) {
      // Another request may already have refreshed; otherwise join (or start) the one refresh.
      const latest = await this.current();
      pair = latest !== null && latest.accessToken !== pair.accessToken ? latest : await this.refresh();
      res = await this.raw(path, init, `Bearer ${pair.accessToken}`); // R-M010-3: retried once
    }
    return this.body<T>(res);
  };

  /** R-M010-2: one shared refresh; the new pair is saved before the promise resolves (H-11). */
  private refresh(): Promise<TokenPair> {
    if (this.refreshing === null) {
      this.refreshing = this.doRefresh().finally(() => {
        this.refreshing = null;
      });
    }
    return this.refreshing;
  }

  private async doRefresh(): Promise<TokenPair> {
    const pair = await this.current();
    if (pair === null) throw new ApiProblem(401, 'NOT_SIGNED_IN', null);
    if (Date.parse(pair.refreshTokenExpiresAt) <= this.now()) {
      await this.endSession('REFRESH_TOKEN_EXPIRED');
      throw new ApiProblem(401, 'REFRESH_TOKEN_EXPIRED', null);
    }
    const res = await this.raw('/api/v1/auth/refresh', { method: 'POST', body: JSON.stringify({ refreshToken: pair.refreshToken }) });
    if (!res.ok) {
      const problem = parseProblem(res.status, res.headers.get('Content-Type'), await res.text());
      // R-M010-4: a dead refresh chain signs you out. Only user tokens: the sync module is never touched.
      if (res.status === 401 || SIGN_OUT_CODES.has(problem.code)) await this.endSession(problem.code);
      throw problem;
    }
    const next = toTokenPair(await res.json());
    await this.opts.tokens.write(next);
    this.setPair(next);
    return next;
  }

  private async endSession(reason: string): Promise<void> {
    await this.opts.tokens.clear();
    this.setPair(null);
    this.signedOutListener?.(reason);
  }

  private setPair(pair: TokenPair | null): void {
    this.pair = pair;
    this.loaded = true;
  }

  private async current(): Promise<TokenPair | null> {
    if (this.loaded) return this.pair;
    if (this.loading === null) {
      this.loading = this.opts.tokens.read().then((p) => {
        if (!this.loaded) this.setPair(p);
        return this.pair;
      });
    }
    return this.loading;
  }

  private async raw(path: string, init: RequestInit, authorization?: string): Promise<Response> {
    const headers: HeaderMap = { Accept: 'application/json', ...toRecord(init.headers) };
    if (init.body !== undefined && init.body !== null && headers['Content-Type'] === undefined) headers['Content-Type'] = 'application/json';
    if (authorization !== undefined) headers.Authorization = authorization;
    try {
      return await this.opts.fetch(`${this.opts.apiBase}${path}`, { ...init, headers });
    } catch (e) {
      if (e instanceof ApiProblem) throw e;
      throw new ApiProblem(0, 'NETWORK', null);
    }
  }

  private async body<T>(res: Response): Promise<T> {
    const text = await res.text();
    if (!res.ok) throw parseProblem(res.status, res.headers.get('Content-Type'), text);
    if (text === '') return undefined as T;
    try {
      return JSON.parse(text) as T;
    } catch {
      throw new ApiProblem(res.status, 'BAD_RESPONSE', null);
    }
  }
}
