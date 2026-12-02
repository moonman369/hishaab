import type { KeyValueStore } from './auth/tokens';

export type ThemePreference = 'system' | 'dark' | 'light';

/** Phone-only preferences (no secrets). */
export interface Prefs {
  /** R-M050-4: follows the system unless you pick one. */
  theme: ThemePreference;
  /** R-M050-3 / Q-M3: off by default. */
  appLock: boolean;
  /** Q-M3: the app offers the lock once; true after "Turn on" or "Not now". */
  lockPromptAnswered: boolean;
}

export const PREFS_KEY = 'hishaab.prefs.v1';
export const DEFAULT_PREFS: Prefs = { theme: 'system', appLock: false, lockPromptAnswered: false };

const THEMES: readonly ThemePreference[] = ['system', 'dark', 'light'];

export class PrefsStore {
  constructor(private readonly kv: KeyValueStore) {}

  async read(): Promise<Prefs> {
    const raw = await this.kv.get(PREFS_KEY);
    if (raw === null) return DEFAULT_PREFS;
    let o: Record<string, unknown>;
    try {
      const parsed: unknown = JSON.parse(raw);
      if (typeof parsed !== 'object' || parsed === null) return DEFAULT_PREFS;
      o = parsed as Record<string, unknown>;
    } catch {
      return DEFAULT_PREFS;
    }
    return {
      theme: THEMES.includes(o.theme as ThemePreference) ? (o.theme as ThemePreference) : DEFAULT_PREFS.theme,
      appLock: typeof o.appLock === 'boolean' ? o.appLock : DEFAULT_PREFS.appLock,
      lockPromptAnswered: typeof o.lockPromptAnswered === 'boolean' ? o.lockPromptAnswered : DEFAULT_PREFS.lockPromptAnswered,
    };
  }

  async update(change: Partial<Prefs>): Promise<Prefs> {
    const next = { ...(await this.read()), ...change };
    await this.kv.set(PREFS_KEY, JSON.stringify(next));
    return next;
  }
}
