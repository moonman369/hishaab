import { describe, expect, it } from '@jest/globals';
import { TOKEN_KEY, TokenStore, toTokenPair } from '../../src/auth/tokens';
import { FakeKv, pair } from './fakes';

describe('TokenStore (SPEC-M010)', () => {
  it('keeps the pair as one JSON entry', async () => {
    const kv = new FakeKv();
    const store = new TokenStore(kv);
    await store.write(pair(1));
    expect([...kv.data.keys()]).toEqual([TOKEN_KEY]);
    expect(await store.read()).toEqual(pair(1));
  });

  it('a broken entry reads as signed out and is removed', async () => {
    const kv = new FakeKv();
    kv.data.set(TOKEN_KEY, '{not json');
    expect(await new TokenStore(kv).read()).toBeNull();
    expect(kv.data.has(TOKEN_KEY)).toBe(false);
  });

  it('an entry missing a field reads as signed out', async () => {
    const kv = new FakeKv();
    kv.data.set(TOKEN_KEY, JSON.stringify({ accessToken: 'a' }));
    expect(await new TokenStore(kv).read()).toBeNull();
  });

  it('clear removes the entry', async () => {
    const kv = new FakeKv();
    const store = new TokenStore(kv);
    await store.write(pair(1));
    await store.clear();
    expect(await store.read()).toBeNull();
  });

  it('toTokenPair accepts the backend response and rejects a partial one', () => {
    expect(toTokenPair({ tokenType: 'Bearer', ...pair(2) })).toEqual(pair(2));
    expect(() => toTokenPair({ accessToken: 'a' })).toThrow();
  });
});
