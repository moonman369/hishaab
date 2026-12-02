import { describe, expect, it } from '@jest/globals';
import { themes } from '@hishaab/tokens';
import { DEFAULT_PREFS, PREFS_KEY, PrefsStore } from '../../src/prefs';
import { resolveTheme } from '../../src/ui/theme';
import { FakeKv } from '../auth/fakes';

describe('preferences', () => {
  it('Q-M3: app lock is off by default and the prompt has not been answered', async () => {
    const store = new PrefsStore(new FakeKv());
    expect(await store.read()).toEqual({ theme: 'system', appLock: false, lockPromptAnswered: false });
    expect(DEFAULT_PREFS.appLock).toBe(false);
  });

  it('broken or partial values fall back field by field', async () => {
    const kv = new FakeKv();
    await kv.set(PREFS_KEY, '{oops');
    expect(await new PrefsStore(kv).read()).toEqual(DEFAULT_PREFS);
    await kv.set(PREFS_KEY, JSON.stringify({ theme: 'purple', appLock: true }));
    expect(await new PrefsStore(kv).read()).toEqual({ theme: 'system', appLock: true, lockPromptAnswered: false });
  });

  it('update merges and saves', async () => {
    const store = new PrefsStore(new FakeKv());
    await store.update({ theme: 'light' });
    expect(await store.update({ lockPromptAnswered: true })).toEqual({ theme: 'light', appLock: false, lockPromptAnswered: true });
  });
});

describe('R-M050-4 theme follows the system, with a manual override', () => {
  it('system preference uses the system scheme (dark when unknown)', () => {
    expect(resolveTheme('system', 'light')).toBe(themes.light);
    expect(resolveTheme('system', 'dark')).toBe(themes.dark);
    expect(resolveTheme('system', null)).toBe(themes.dark);
  });

  it('a manual choice wins over the system', () => {
    expect(resolveTheme('light', 'dark')).toBe(themes.light);
    expect(resolveTheme('dark', 'light')).toBe(themes.dark);
  });
});
