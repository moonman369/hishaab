import { describe, expect, it, jest } from '@jest/globals';
import { ApiProblem } from '@hishaab/core';
import { Session } from '../../src/auth/session';
import { TOKEN_KEY, TokenStore } from '../../src/auth/tokens';
import { FakeKv, NOW, fakeFetch, json, pair, problem } from './fakes';

// AC-M010-4: the sync module must never be touched by a user sign-out.
const mockClearDevice = jest.fn();
jest.mock('../../modules/hishaab-sync', () => ({ HishaabSync: { clearDevice: mockClearDevice } }));

const BASE = 'http://localhost:8080';
const ME = { name: 'owner@example.com', method: 'BEARER', scopes: ['ALL'] };

/** A session whose stored pair is already `p` (as after a previous sign-in). */
async function sessionWith(p: ReturnType<typeof pair> | null, handler: Parameters<typeof fakeFetch>[0], onSignedOut = jest.fn()) {
  const kv = new FakeKv();
  const tokens = new TokenStore(kv);
  if (p) await tokens.write(p);
  kv.log.length = 0;
  const f = fakeFetch(handler);
  const session = new Session({ apiBase: BASE, tokens, fetch: f.fn, now: () => NOW, onSignedOut });
  return { session, kv, tokens, calls: f.calls, onSignedOut };
}

describe('Session: sign-in, tokens and single-flight refresh (SPEC-M010)', () => {
  it('AC-M010-1 stores the exchanged tokens, then calls /auth/me with the new bearer token', async () => {
    const kv = new FakeKv();
    const tokens = new TokenStore(kv);
    const order: string[] = [];
    const f = fakeFetch((c) => {
      order.push(`fetch:${c.url.replace(BASE, '')}`);
      if (c.url.endsWith('/api/v1/auth/mobile/google')) return json(200, { tokenType: 'Bearer', ...pair(1) });
      if (c.url.endsWith('/api/v1/auth/me')) return json(200, ME);
      return json(404, {});
    });
    const origSet = kv.set.bind(kv);
    kv.set = async (k, v) => {
      order.push('store:write');
      return origSet(k, v);
    };
    const session = new Session({ apiBase: BASE, tokens, fetch: f.fn, now: () => NOW });

    await session.signInWithGoogle('google-id-token');
    const me = await session.request<typeof ME>('/api/v1/auth/me', { method: 'GET' });

    expect(me).toEqual(ME);
    expect(order).toEqual(['fetch:/api/v1/auth/mobile/google', 'store:write', 'fetch:/api/v1/auth/me']);
    expect(JSON.parse(f.calls[0]?.body ?? '{}')).toEqual({ idToken: 'google-id-token' });
    expect(f.calls[0]?.auth).toBeNull();
    expect(f.calls[1]?.auth).toBe('Bearer access-1');
  });

  it('AC-M010-2 refreshes first when the access token is 30 s from expiry, and uses the new token', async () => {
    const { session, calls } = await sessionWith(pair(1, 30_000), (c) => {
      if (c.url.endsWith('/api/v1/auth/refresh')) return json(200, pair(2));
      return json(200, ME);
    });
    await session.request('/api/v1/auth/me', { method: 'GET' });

    expect(calls.map((c) => c.url.replace(BASE, ''))).toEqual(['/api/v1/auth/refresh', '/api/v1/auth/me']);
    expect(JSON.parse(calls[0]?.body ?? '{}')).toEqual({ refreshToken: 'hrt_refresh-1' });
    expect(calls[1]?.auth).toBe('Bearer access-2');
  });

  it('does not refresh when the token has more than 60 s left', async () => {
    const { session, calls } = await sessionWith(pair(1, 61_000), () => json(200, ME));
    await session.request('/api/v1/auth/me', { method: 'GET' });
    expect(calls.map((c) => c.url.replace(BASE, ''))).toEqual(['/api/v1/auth/me']);
  });

  it('AC-M010-3 two requests failing with 401 at once make exactly one refresh, and both retry with the new token', async () => {
    let releaseRefresh: () => void = () => {};
    const refreshGate = new Promise<void>((r) => {
      releaseRefresh = r;
    });
    const { session, calls } = await sessionWith(pair(1), async (c) => {
      if (c.url.endsWith('/api/v1/auth/refresh')) {
        await refreshGate;
        return json(200, pair(2));
      }
      return c.auth === 'Bearer access-1' ? problem(401, 'UNAUTHORIZED') : json(200, { path: c.url });
    });

    const a = session.request('/api/v1/transactions', { method: 'GET' });
    const b = session.request('/api/v1/summary', { method: 'GET' });
    // Let both first attempts fail before the refresh answers.
    await new Promise((r) => setTimeout(r, 0));
    releaseRefresh();
    await expect(Promise.all([a, b])).resolves.toHaveLength(2);

    expect(calls.filter((c) => c.url.endsWith('/api/v1/auth/refresh'))).toHaveLength(1);
    const retries = calls.filter((c) => !c.url.endsWith('/refresh') && c.auth === 'Bearer access-2').map((c) => c.url.replace(BASE, ''));
    expect(retries.sort()).toEqual(['/api/v1/summary', '/api/v1/transactions']);
  });

  it('retries a 401 only once', async () => {
    const { session, calls } = await sessionWith(pair(1), (c) =>
      c.url.endsWith('/api/v1/auth/refresh') ? json(200, pair(2)) : problem(401, 'UNAUTHORIZED'),
    );
    await expect(session.request('/api/v1/summary', { method: 'GET' })).rejects.toMatchObject({ status: 401 });
    expect(calls.filter((c) => c.url.endsWith('/api/v1/summary'))).toHaveLength(2);
    expect(calls.filter((c) => c.url.endsWith('/api/v1/auth/refresh'))).toHaveLength(1);
  });

  it('AC-M010-4 REFRESH_TOKEN_REUSED clears the tokens and signs out, without touching the sync module', async () => {
    const { session, kv, onSignedOut } = await sessionWith(pair(1, 10_000), (c) =>
      c.url.endsWith('/api/v1/auth/refresh') ? problem(401, 'REFRESH_TOKEN_REUSED') : json(200, ME),
    );

    await expect(session.request('/api/v1/auth/me', { method: 'GET' })).rejects.toMatchObject({ code: 'REFRESH_TOKEN_REUSED' });
    expect(kv.data.has(TOKEN_KEY)).toBe(false);
    expect(onSignedOut).toHaveBeenCalledWith('REFRESH_TOKEN_REUSED');
    expect(await session.isSignedIn()).toBe(false);
    expect(mockClearDevice).not.toHaveBeenCalled();
  });

  it('INVALID_REFRESH_TOKEN and an expired refresh token also sign out', async () => {
    const a = await sessionWith(pair(1, 10_000), () => problem(401, 'INVALID_REFRESH_TOKEN'));
    await expect(a.session.request('/api/v1/auth/me', {})).rejects.toMatchObject({ code: 'INVALID_REFRESH_TOKEN' });
    expect(a.onSignedOut).toHaveBeenCalledWith('INVALID_REFRESH_TOKEN');

    const b = await sessionWith(pair(1, 10_000, -1000), () => json(200, ME));
    await expect(b.session.request('/api/v1/auth/me', {})).rejects.toMatchObject({ code: 'REFRESH_TOKEN_EXPIRED' });
    expect(b.calls).toHaveLength(0);
    expect(b.onSignedOut).toHaveBeenCalledWith('REFRESH_TOKEN_EXPIRED');
  });

  it('a network error during refresh keeps you signed in', async () => {
    const { session, kv, onSignedOut } = await sessionWith(pair(1, 10_000), () => {
      throw new TypeError('Network request failed');
    });
    await expect(session.request('/api/v1/auth/me', {})).rejects.toMatchObject({ code: 'NETWORK' });
    expect(kv.data.has(TOKEN_KEY)).toBe(true);
    expect(onSignedOut).not.toHaveBeenCalled();
  });

  it('AC-M010-5 the new pair is stored before the refresh resolves (an app killed right after keeps the new pair)', async () => {
    let storedWhenRetried: string | null = null;
    const ctx = await sessionWith(pair(1, 10_000), async (c) => {
      if (c.url.endsWith('/api/v1/auth/refresh')) return json(200, pair(2));
      storedWhenRetried = await ctx.kv.get(TOKEN_KEY);
      return json(200, ME);
    });
    await ctx.session.request('/api/v1/auth/me', {});
    expect(JSON.parse(storedWhenRetried ?? '{}')).toEqual(pair(2));

    // "Restart": a fresh session over the same store reads the new pair.
    const f2 = fakeFetch(() => json(200, ME));
    const restarted = new Session({ apiBase: BASE, tokens: new TokenStore(ctx.kv), fetch: f2.fn, now: () => NOW });
    await restarted.request('/api/v1/auth/me', {});
    expect(f2.calls[0]?.auth).toBe('Bearer access-2');
  });

  it('errors come back as ApiProblem with the server code (H-8)', async () => {
    const { session } = await sessionWith(pair(1), () => problem(409, 'REVIEW_STALE'));
    const err = await session.request('/api/v1/review/x/resolve', { method: 'POST' }).catch((e: unknown) => e);
    expect(err).toBeInstanceOf(ApiProblem);
    expect(err).toMatchObject({ status: 409, code: 'REVIEW_STALE' });
  });

  it('a call while signed out fails with NOT_SIGNED_IN and sends nothing', async () => {
    const { session, calls } = await sessionWith(null, () => json(200, ME));
    await expect(session.request('/api/v1/auth/me', {})).rejects.toMatchObject({ code: 'NOT_SIGNED_IN' });
    expect(calls).toHaveLength(0);
  });

  it('a failed exchange shows the server code and stores nothing', async () => {
    const { session, kv } = await sessionWith(null, () => problem(403, 'ACCOUNT_NOT_ALLOWED'));
    await expect(session.signInWithGoogle('x')).rejects.toMatchObject({ code: 'ACCOUNT_NOT_ALLOWED' });
    expect(kv.data.size).toBe(0);
  });

  it('R-M010-5 sign out calls logout with the refresh token (best effort) and clears the tokens', async () => {
    const { session, kv, calls } = await sessionWith(pair(1), () => {
      throw new TypeError('offline');
    });
    await session.signOut();
    expect(calls[0]?.url).toBe(`${BASE}/api/v1/auth/logout`);
    expect(JSON.parse(calls[0]?.body ?? '{}')).toEqual({ refreshToken: 'hrt_refresh-1' });
    expect(kv.data.has(TOKEN_KEY)).toBe(false);
  });

  it('R-M010-6 password login is kept in memory only and sent as HTTP Basic', async () => {
    const { session, kv, calls } = await sessionWith(null, () => json(200, ME));
    session.signInWithPassword('owner', 'secret');
    await session.request('/api/v1/auth/me', {});
    expect(calls[0]?.auth).toBe(`Basic ${btoa('owner:secret')}`);
    expect(kv.log).toEqual([]);
  });

  it('the base URL is added to every path exactly once', async () => {
    const { session, calls } = await sessionWith(pair(1), () => json(204, undefined));
    await expect(session.request('/api/v1/devices/me', { method: 'PATCH' })).resolves.toBeUndefined();
    expect(calls[0]?.url).toBe(`${BASE}/api/v1/devices/me`);
  });
});
