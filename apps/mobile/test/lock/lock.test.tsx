import { afterEach, beforeEach, describe, expect, it, jest } from '@jest/globals';
import { act, fireEvent, render, screen, waitFor } from '@testing-library/react-native';
import { AppState, type AppStateStatus, Text } from 'react-native';
import { LOCK_AFTER_BACKGROUND_MS, LockGate, lockedAfterResume, type LockApi } from '../../src/features/lock/LockGate';

const MIN = 60_000;

describe('lock timing (R-M050-3)', () => {
  it('locks after 5 minutes or more in the background, not before', () => {
    expect(LOCK_AFTER_BACKGROUND_MS).toBe(5 * MIN);
    expect(lockedAfterResume(true, 0, 6 * MIN)).toBe(true);
    expect(lockedAfterResume(true, 0, 5 * MIN)).toBe(true);
    expect(lockedAfterResume(true, 0, 4 * MIN)).toBe(false);
  });

  it('never locks when the lock is off, or when it was never backgrounded', () => {
    expect(lockedAfterResume(false, 0, 60 * MIN)).toBe(false);
    expect(lockedAfterResume(true, null, 60 * MIN)).toBe(false);
  });
});

describe('LockGate', () => {
  let appStateHandler: ((s: AppStateStatus) => void) | null = null;
  let now = 1_000_000;

  beforeEach(() => {
    appStateHandler = null;
    jest.spyOn(AppState, 'addEventListener').mockImplementation((_type, handler) => {
      appStateHandler = handler as (s: AppStateStatus) => void;
      return { remove: () => undefined } as ReturnType<typeof AppState.addEventListener>;
    });
    jest.spyOn(Date, 'now').mockImplementation(() => now);
  });
  afterEach(() => {
    jest.restoreAllMocks();
  });

  function lockApi(results: boolean[] = [true]): LockApi & { authenticate: jest.Mock<LockApi['authenticate']> } {
    return {
      canAuthenticate: jest.fn(async () => true),
      authenticate: jest.fn<LockApi['authenticate']>(async () => results.shift() ?? true),
      setSecureScreen: jest.fn(async () => undefined),
    };
  }

  const app = <Text>Secret screen</Text>;

  it('lock off: the app shows at once, nothing is asked, recents are not hidden', async () => {
    const api = lockApi();
    await render(<LockGate enabled={false} api={api}>{app}</LockGate>);
    expect(screen.getByText('Secret screen')).toBeTruthy();
    expect(api.authenticate).not.toHaveBeenCalled();
    expect(api.setSecureScreen).toHaveBeenCalledWith(false);
  });

  it('lock on: opening the app asks first and hides it in recents', async () => {
    const api = lockApi();
    let pass: (ok: boolean) => void = () => undefined;
    api.authenticate.mockImplementationOnce(() => new Promise<boolean>((resolve) => (pass = resolve)));
    await render(<LockGate enabled api={api}>{app}</LockGate>);
    await waitFor(() => expect(api.authenticate).toHaveBeenCalledTimes(1));
    expect(screen.queryByText('Secret screen')).toBeNull(); // nothing of the app while the prompt is open
    await act(async () => pass(true));
    expect(await screen.findByText('Secret screen')).toBeTruthy();
    expect(api.setSecureScreen).toHaveBeenCalledWith(true);
  });

  it('a failed or cancelled check keeps it locked, with an Unlock button to try again', async () => {
    const api = lockApi([false, true]);
    await render(<LockGate enabled api={api}>{app}</LockGate>);
    await fireEvent.press(await screen.findByRole('button', { name: 'Unlock' }));
    expect(await screen.findByText('Secret screen')).toBeTruthy();
    expect(api.authenticate).toHaveBeenCalledTimes(2);
  });

  it('AC-M050-3 (unit part) reopening after 6 min in the background asks again; after 4 min it does not', async () => {
    const api = lockApi([true, true]);
    await render(<LockGate enabled api={api}>{app}</LockGate>);
    await screen.findByText('Secret screen');

    await act(async () => appStateHandler?.('background'));
    now += 4 * MIN;
    await act(async () => appStateHandler?.('active'));
    expect(screen.getByText('Secret screen')).toBeTruthy();
    expect(api.authenticate).toHaveBeenCalledTimes(1);

    await act(async () => appStateHandler?.('background'));
    now += 6 * MIN;
    await act(async () => appStateHandler?.('active'));
    await waitFor(() => expect(api.authenticate).toHaveBeenCalledTimes(2));
    expect(await screen.findByText('Secret screen')).toBeTruthy();
  });
});
