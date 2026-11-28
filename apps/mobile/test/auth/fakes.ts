import type { KeyValueStore, TokenPair } from '../../src/auth/tokens';

/** In-memory secure store; records the order of writes for H-11 checks. */
export class FakeKv implements KeyValueStore {
  data = new Map<string, string>();
  log: string[] = [];
  async get(key: string): Promise<string | null> {
    return this.data.get(key) ?? null;
  }
  async set(key: string, value: string): Promise<void> {
    this.log.push(`set:${key}`);
    this.data.set(key, value);
  }
  async delete(key: string): Promise<void> {
    this.log.push(`delete:${key}`);
    this.data.delete(key);
  }
}

export const NOW = Date.parse('2026-11-28T10:00:00Z');

export function pair(n: number, accessExpiresInMs = 15 * 60_000, refreshExpiresInMs = 30 * 86_400_000): TokenPair {
  return {
    accessToken: `access-${n}`,
    accessTokenExpiresAt: new Date(NOW + accessExpiresInMs).toISOString(),
    refreshToken: `hrt_refresh-${n}`,
    refreshTokenExpiresAt: new Date(NOW + refreshExpiresInMs).toISOString(),
  };
}

export type Call = { url: string; method: string; auth: string | null; body: string | null };

export function json(status: number, body: unknown, type = 'application/json'): Response {
  return new Response(body === undefined ? null : JSON.stringify(body), { status, headers: { 'Content-Type': type } });
}

export function problem(status: number, code: string): Response {
  return json(status, { type: 'about:blank', title: 'x', status, code }, 'application/problem+json');
}

/** A fetch that records calls and answers through a handler. */
export function fakeFetch(handler: (c: Call) => Response | Promise<Response>) {
  const calls: Call[] = [];
  const fn = async (url: string, init: RequestInit = {}): Promise<Response> => {
    const headers = (init.headers ?? {}) as Record<string, string>;
    const c: Call = {
      url,
      method: (init.method ?? 'GET').toUpperCase(),
      auth: headers.Authorization ?? null,
      body: typeof init.body === 'string' ? init.body : null,
    };
    calls.push(c);
    return handler(c);
  };
  return { fn, calls };
}
