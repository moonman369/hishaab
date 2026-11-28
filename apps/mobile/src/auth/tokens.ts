import { ApiProblem } from '@hishaab/core';

/**
 * Your user tokens (SPEC-M010): one JSON entry in Keystore-backed secure storage (H-5). Never logged (H-3).
 * The device token is not here: it lives only in Kotlin (R-M023-1).
 */
export interface TokenPair {
  accessToken: string;
  /** ISO time; the access token lasts 15 minutes. */
  accessTokenExpiresAt: string;
  /** `hrt_…`; each one works once (BACKEND-FOR-ANDROID §3). */
  refreshToken: string;
  refreshTokenExpiresAt: string;
}

/** The small part of expo-secure-store the store needs; tests pass an in-memory one. */
export interface KeyValueStore {
  get(key: string): Promise<string | null>;
  set(key: string, value: string): Promise<void>;
  delete(key: string): Promise<void>;
}

export const TOKEN_KEY = 'hishaab.userTokens.v1';

function isPair(v: unknown): v is TokenPair {
  if (typeof v !== 'object' || v === null) return false;
  const o = v as Record<string, unknown>;
  return (
    typeof o.accessToken === 'string' && o.accessToken !== '' &&
    typeof o.refreshToken === 'string' && o.refreshToken !== '' &&
    typeof o.accessTokenExpiresAt === 'string' && Number.isFinite(Date.parse(o.accessTokenExpiresAt)) &&
    typeof o.refreshTokenExpiresAt === 'string' && Number.isFinite(Date.parse(o.refreshTokenExpiresAt))
  );
}

/** Validates a `JdbcAuthStoreTokenPair` response (all its fields are optional in the contract, Q-M7). */
export function toTokenPair(body: unknown): TokenPair {
  if (!isPair(body)) throw new ApiProblem(200, 'BAD_TOKEN_RESPONSE', null);
  const { accessToken, accessTokenExpiresAt, refreshToken, refreshTokenExpiresAt } = body;
  return { accessToken, accessTokenExpiresAt, refreshToken, refreshTokenExpiresAt };
}

export class TokenStore {
  constructor(private readonly kv: KeyValueStore) {}

  async read(): Promise<TokenPair | null> {
    const raw = await this.kv.get(TOKEN_KEY);
    if (raw === null) return null;
    try {
      const parsed: unknown = JSON.parse(raw);
      if (isPair(parsed)) return toTokenPair(parsed);
    } catch {
      // fall through
    }
    await this.kv.delete(TOKEN_KEY);
    return null;
  }

  async write(pair: TokenPair): Promise<void> {
    await this.kv.set(TOKEN_KEY, JSON.stringify(pair));
  }

  async clear(): Promise<void> {
    await this.kv.delete(TOKEN_KEY);
  }
}
