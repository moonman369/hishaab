import { describe, expect, it, jest } from '@jest/globals';
import { fireEvent, render, screen } from '@testing-library/react-native';
import { enableAppLock, LockPromptCard } from '../../src/features/lock/enable';
import type { LockApi } from '../../src/features/lock/LockGate';
import { PrefsStore } from '../../src/prefs';
import { FakeKv } from '../auth/fakes';

function api(can: boolean, ok: boolean): LockApi {
  return {
    canAuthenticate: jest.fn(async () => can),
    authenticate: jest.fn(async () => ok),
    setSecureScreen: jest.fn(async () => undefined),
  };
}

describe('turning the app lock on (Q-M3: off by default, offered once)', () => {
  it('needs a successful check first, then saves it on and the prompt as answered', async () => {
    const prefs = new PrefsStore(new FakeKv());
    expect(await enableAppLock(api(true, true), prefs)).toBe('ENABLED');
    expect(await prefs.read()).toMatchObject({ appLock: true, lockPromptAnswered: true });
  });

  it('a cancelled check leaves it off', async () => {
    const prefs = new PrefsStore(new FakeKv());
    expect(await enableAppLock(api(true, false), prefs)).toBe('CANCELLED');
    expect((await prefs.read()).appLock).toBe(false);
  });

  it('a phone without a screen lock is told to set one up; nothing is saved', async () => {
    const prefs = new PrefsStore(new FakeKv());
    const a = api(false, true);
    expect(await enableAppLock(a, prefs)).toBe('NO_SCREEN_LOCK');
    expect(a.authenticate).not.toHaveBeenCalled();
    expect((await prefs.read()).appLock).toBe(false);
  });

  it('the prompt card offers Turn on and Not now', async () => {
    const onTurnOn = jest.fn();
    const onNotNow = jest.fn();
    await render(<LockPromptCard onTurnOn={onTurnOn} onNotNow={onNotNow} message={null} />);
    expect(screen.getByText(/fingerprint/i)).toBeTruthy();
    await fireEvent.press(screen.getByRole('button', { name: 'Not now' }));
    expect(onNotNow).toHaveBeenCalled();
    await fireEvent.press(screen.getByRole('button', { name: 'Turn on' }));
    expect(onTurnOn).toHaveBeenCalled();
  });
});
