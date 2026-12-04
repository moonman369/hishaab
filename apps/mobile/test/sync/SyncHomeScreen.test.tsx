import { afterEach, beforeEach, describe, expect, it, jest } from '@jest/globals';
import { fireEvent, render, screen, waitFor } from '@testing-library/react-native';
import type { HishaabSyncApi, SyncStatus } from '../../modules/hishaab-sync';
import { SyncHomeScreen } from '../../src/features/sync/SyncHomeScreen';
import { allowed, NOW, status } from './fixtures';

jest.mock('../../modules/hishaab-sync', () => ({ HishaabSync: {} }));

// The fixtures are times around NOW; the screen reads the clock, so pin it (otherwise sync looks late as days pass).
beforeEach(() => {
  jest.spyOn(Date, 'now').mockReturnValue(NOW);
});
afterEach(() => {
  jest.restoreAllMocks();
});

/** A bridge mock (SPEC-M023 task "mock for tests"). Every function is a jest.fn. */
function mockBridge(over: Partial<HishaabSyncApi> = {}) {
  let listener: ((s: SyncStatus) => void) | null = null;
  const bridge = {
    getStatus: jest.fn(async () => status()),
    checkPermissions: jest.fn(async () => allowed),
    isConfigured: jest.fn(async () => true),
    ensureScheduled: jest.fn(async () => ({ nextRunAtMs: 1 })),
    syncNow: jest.fn(async () => undefined),
    requestSmsPermission: jest.fn(async () => 'granted' as const),
    openAppSettings: jest.fn(async () => undefined),
    addStatusListener: jest.fn((cb: (s: SyncStatus) => void) => {
      listener = cb;
      return { remove: () => undefined };
    }),
    ...over,
  } as unknown as HishaabSyncApi;
  return { bridge, emit: (s: SyncStatus) => listener?.(s) };
}

describe('Sync home wired to the bridge (SPEC-M023)', () => {
  it('ensures the daily run is scheduled on start (R-M022-2)', async () => {
    const { bridge } = mockBridge();
    await render(<SyncHomeScreen navigate={() => undefined} bridge={bridge} />);
    await waitFor(() => expect(bridge.ensureScheduled).toHaveBeenCalled());
  });

  it('Sync now calls the bridge; status events update the chip (AC-M023-4 unit part)', async () => {
    const { bridge, emit } = mockBridge();
    await render(<SyncHomeScreen navigate={() => undefined} bridge={bridge} />);
    await screen.findByText('Idle');
    await fireEvent.press(screen.getByRole('button', { name: 'Sync now' }));
    expect(bridge.syncNow).toHaveBeenCalledTimes(1);

    emit(status({ state: 'RUNNING' }));
    expect(await screen.findByText('Running')).toBeTruthy();
    emit(status({ state: 'IDLE', lastRun: { read: 9, dropped: {}, uploaded: 4, accepted: 4, duplicate: 0, rejected: 0, batches: 1, batchesDone: 1 } }));
    expect(await screen.findByLabelText('Uploaded: 4')).toBeTruthy();
  });

  it('a blocked SMS permission opens App info instead of a prompt that never appears', async () => {
    const { bridge } = mockBridge({ checkPermissions: jest.fn(async () => ({ ...allowed, sms: 'blocked' as const })) } as Partial<HishaabSyncApi>);
    await render(<SyncHomeScreen navigate={() => undefined} bridge={bridge} />);
    await fireEvent.press(await screen.findByRole('button', { name: 'Grant permission' }));
    await waitFor(() => expect(bridge.openAppSettings).toHaveBeenCalled());
    expect(bridge.requestSmsPermission).not.toHaveBeenCalled();
  });

  it('a failing bridge call shows its code', async () => {
    const { bridge } = mockBridge({ syncNow: jest.fn(async () => { throw Object.assign(new Error('x'), { code: 'NO_CONTEXT' }); }) } as Partial<HishaabSyncApi>);
    await render(<SyncHomeScreen navigate={() => undefined} bridge={bridge} />);
    await screen.findByText('Idle');
    await fireEvent.press(screen.getByRole('button', { name: 'Sync now' }));
    expect(await screen.findByText(/NO_CONTEXT/)).toBeTruthy();
  });

  it('banner and list buttons navigate', async () => {
    const navigate = jest.fn();
    const { bridge } = mockBridge({ getStatus: jest.fn(async () => status({ state: 'NEEDS_SETUP', lastError: { code: 'NOT_CONFIGURED', at: 0 } })) } as Partial<HishaabSyncApi>);
    await render(<SyncHomeScreen navigate={navigate} bridge={bridge} />);
    await fireEvent.press(await screen.findByRole('button', { name: 'Open setup' }));
    await fireEvent.press(screen.getByRole('button', { name: 'See dropped' }));
    expect(navigate.mock.calls).toEqual([['/setup'], ['/sync/dropped']]);
  });
});
