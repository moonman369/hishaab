import { describe, expect, it, jest } from '@jest/globals';
import { ApiProblem } from '@hishaab/core';
import { fireEvent, render, screen, waitFor } from '@testing-library/react-native';
import type { FilterPreview, PermState, SenderSummary, SyncStatus } from '../../modules/hishaab-sync';
import { SetupFlow, type SetupBridge, type SetupDeps } from '../../src/features/setup/SetupFlow';
import { type SetupProgress, SetupProgressStore } from '../../src/features/setup/progress';
import { FakeKv } from '../auth/fakes';
import { allowed, NOW, status } from '../sync/fixtures';

jest.mock('../../modules/hishaab-sync', () => ({ HishaabSync: {} }));

const DAY = 86_400_000;

function sender(middlePart: string, suggested: boolean, count = 10): SenderSummary {
  return { middlePart, rawSenders: [`AX-${middlePart}-S`], count, lastAtMs: NOW - DAY, sample: 'INR 12•.•• debited from A/c XX••••', suggested };
}

const preview: FilterPreview = {
  uploadCount: 2,
  dropped: { OTP: 3, PROMO: 1, NO_MONEY: 2, NOT_TICKED: 4 },
  uploads: [
    { id: 'a'.repeat(64), sender: 'AX-AXISBK-S', receivedAtMs: NOW - DAY, sample: 'INR 12•.•• debited' },
    { id: 'b'.repeat(64), sender: 'AX-AXISBK-S', receivedAtMs: NOW - 2 * DAY, sample: 'INR 45•.•• credited' },
  ],
};

/** A fake bridge + server for the setup flow. `calls` records the order of things that change state. */
async function harness(progress: SetupProgress, over: Partial<SetupBridge> = {}, depsOver: Partial<SetupDeps> = {}) {
  const calls: string[] = [];
  let listener: ((s: SyncStatus) => void) | null = null;
  const kv = new FakeKv();
  const store = new SetupProgressStore(kv);
  await store.write(progress);
  const sync = {
    isConfigured: jest.fn(async () => true),
    checkDevice: jest.fn(async () => ({ backfillDays: 31, senderAllowlist: ['*'], cursorMs: null })),
    configure: jest.fn(async () => {
      calls.push('configure');
    }),
    checkPermissions: jest.fn(async () => allowed),
    requestSmsPermission: jest.fn(async (): Promise<PermState> => 'granted'),
    requestNotificationPermission: jest.fn(async (): Promise<PermState> => 'granted'),
    openAppSettings: jest.fn(async () => undefined),
    openBatterySettings: jest.fn(async () => undefined),
    listSenders: jest.fn(async () => [sender('AXISBK', true), sender('SBIINB', true), sender('JIOINF', false)]),
    getTickedSenders: jest.fn(async () => (progress.step === 'battery' || progress.step === 'notifications' || progress.step === 'backfill' ? ['AXISBK'] : [])),
    setTickedSenders: jest.fn(async (s: string[]) => {
      calls.push(`setTicked:${s.join(',')}`);
    }),
    previewUpload: jest.fn(async () => preview),
    syncNow: jest.fn(async () => {
      calls.push('syncNow');
    }),
    getStatus: jest.fn(async () => status({ state: 'IDLE', lastRunAtMs: null, lastSuccessAtMs: null, lastRun: null })),
    addStatusListener: jest.fn((cb: (s: SyncStatus) => void) => {
      listener = cb;
      return { remove: () => undefined };
    }),
    ...over,
  };
  const deps: SetupDeps = {
    sync: sync as unknown as SetupBridge,
    registerDevice: jest.fn(async () => ({ deviceId: 'd-1', deviceToken: 'hdt_synthetic' })),
    saveServerAllowlist: jest.fn(async (s: string[]) => {
      calls.push(`allowlist:${s.join(',')}`);
    }),
    progress: store,
    apiBase: 'http://localhost:8080',
    device: { defaultName: 'OnePlus CPH2613', manufacturer: 'OnePlus' },
    onFinished: jest.fn(),
    ...depsOver,
  };
  await render(<SetupFlow deps={deps} />);
  return { sync, deps, calls, kv, store, emit: (s: SyncStatus) => listener?.(s) };
}

describe('setup flow (SPEC-M030)', () => {
  it('AC-M030-1 with no sender ticked, Next on step 3 is disabled; suggestions are not ticked', async () => {
    await harness({ step: 'senders', ticked: [] });
    const axis = await screen.findByRole('checkbox', { name: /AXISBK/ });
    expect(axis.props.accessibilityState?.checked).toBe(false);
    expect(screen.getByRole('button', { name: 'Next' })).toBeDisabled();

    await fireEvent.press(axis);
    expect(screen.getByRole('button', { name: 'Next' })).toBeEnabled();
  });

  it('step 3 → 4 keeps the selection unsaved and previews it (R-M030-1)', async () => {
    const h = await harness({ step: 'senders', ticked: [] });
    await fireEvent.press(await screen.findByRole('checkbox', { name: /AXISBK/ }));
    await fireEvent.press(screen.getByRole('button', { name: 'Next' }));
    expect(await screen.findByText(/2 messages will be uploaded/)).toBeTruthy();
    expect(h.sync.previewUpload).toHaveBeenCalledWith(31, ['AXISBK']);
    expect(h.sync.setTickedSenders).not.toHaveBeenCalled();
    expect(await h.store.read()).toEqual({ step: 'preview', ticked: ['AXISBK'] });
  });

  it('step 4 shows what stays on the phone, by reason', async () => {
    await harness({ step: 'preview', ticked: ['AXISBK'] });
    expect(await screen.findByText(/10 stay on the phone/)).toBeTruthy();
    expect(screen.getByText(/OTP 3/)).toBeTruthy();
    expect(screen.getByText(/stored forever/i)).toBeTruthy();
  });

  it('AC-M030-2 Back on step 4: syncNow is never called and nothing is saved', async () => {
    const h = await harness({ step: 'preview', ticked: ['AXISBK'] });
    await fireEvent.press(await screen.findByRole('button', { name: 'Back' }));
    expect(await screen.findByRole('checkbox', { name: /AXISBK/ })).toBeTruthy();
    expect(h.sync.syncNow).not.toHaveBeenCalled();
    expect(h.sync.setTickedSenders).not.toHaveBeenCalled();
    expect(h.deps.saveServerAllowlist).not.toHaveBeenCalled();
    expect((await h.store.read()).step).toBe('senders');
  });

  it('Upload these: the server allowlist first (Q-M2), then the phone, then step 5; no upload yet', async () => {
    const h = await harness({ step: 'preview', ticked: ['AXISBK'] });
    await fireEvent.press(await screen.findByRole('button', { name: 'Upload these' }));
    expect(await screen.findByText(/Step 5 of 7/)).toBeTruthy();
    expect(h.calls).toEqual(['allowlist:AXISBK', 'setTicked:AXISBK']);
    expect((await h.store.read()).step).toBe('battery');
  });

  it('a failed allowlist save stops on step 4 with its code; nothing is saved on the phone', async () => {
    const h = await harness({ step: 'preview', ticked: ['AXISBK'] }, {}, {
      saveServerAllowlist: jest.fn(async () => {
        throw new ApiProblem(0, 'NETWORK', null);
      }),
    });
    await fireEvent.press(await screen.findByRole('button', { name: 'Upload these' }));
    expect(await screen.findByText(/NETWORK/)).toBeTruthy();
    expect(h.sync.setTickedSenders).not.toHaveBeenCalled();
    expect(screen.getByRole('button', { name: 'Upload these' })).toBeTruthy();
    expect((await h.store.read()).step).toBe('preview');
  });

  it('AC-M030-3 reopening after a kill at step 5 resumes at step 5', async () => {
    await harness({ step: 'battery', ticked: ['AXISBK'] });
    expect(await screen.findByText(/Step 5 of 7/)).toBeTruthy();
    expect(screen.getByText(/OnePlus/)).toBeTruthy();
  });

  it('step 1 registers the phone and hands the token to Kotlin without storing it in JS', async () => {
    const h = await harness({ step: 'register', ticked: [] }, {
      // not registered until configure() has run (like the real bridge)
      isConfigured: jest.fn<() => Promise<boolean>>().mockResolvedValueOnce(false).mockResolvedValue(true),
      checkPermissions: jest.fn(async () => ({ ...allowed, sms: 'denied' as const })),
    });
    const name = await screen.findByLabelText('Phone name');
    expect(name.props.value).toBe('OnePlus CPH2613');
    await fireEvent.changeText(name, 'My phone');
    await fireEvent.press(screen.getByRole('button', { name: 'Register this phone' }));
    await waitFor(() => expect(h.sync.configure).toHaveBeenCalledWith({ apiBase: 'http://localhost:8080', deviceToken: 'hdt_synthetic', deviceId: 'd-1' }));
    expect(h.deps.registerDevice).toHaveBeenCalledWith('My phone');
    expect(await screen.findByRole('button', { name: 'Allow SMS access' })).toBeTruthy();
    expect([...h.kv.data.values()].join(' ')).not.toContain('hdt_');
  });

  it('R-M030-5 a registered phone whose device config works skips step 1', async () => {
    const h = await harness({ step: 'register', ticked: [] });
    expect(await screen.findByRole('checkbox', { name: /AXISBK/ })).toBeTruthy();
    expect(h.deps.registerDevice).not.toHaveBeenCalled();
  });

  it('a removed phone (DEVICE_REVOKED) goes back to step 1', async () => {
    await harness({ step: 'battery', ticked: ['AXISBK'] }, {
      checkDevice: jest.fn(async () => {
        throw Object.assign(new Error('x'), { code: 'DEVICE_REVOKED' });
      }),
    });
    expect(await screen.findByRole('button', { name: 'Register this phone' })).toBeTruthy();
  });

  it('step 2: a blocked permission offers App info and the restricted-settings steps', async () => {
    const h = await harness({ step: 'sms', ticked: [] }, {
      checkPermissions: jest.fn(async () => ({ ...allowed, sms: 'denied' as const })),
      requestSmsPermission: jest.fn(async (): Promise<PermState> => 'blocked'),
    });
    expect(await screen.findByText(/stored forever/i)).toBeTruthy();
    await fireEvent.press(screen.getByRole('button', { name: 'Allow SMS access' }));
    await fireEvent.press(await screen.findByRole('button', { name: 'Open App info' }));
    expect(h.sync.openAppSettings).toHaveBeenCalled();
    expect(screen.getByText(/Allow restricted settings/)).toBeTruthy();
  });

  it('step 7 starts one backfill run, shows batch progress, then the result and finishes', async () => {
    const h = await harness({ step: 'backfill', ticked: ['AXISBK'] });
    await waitFor(() => expect(h.sync.syncNow).toHaveBeenCalledTimes(1));
    const later = Date.now() + 1000;
    h.emit(status({ state: 'RUNNING', lastRunAtMs: later, lastRun: { read: 300, dropped: {}, uploaded: 100, accepted: 100, duplicate: 0, rejected: 0, batches: 3, batchesDone: 1 } }));
    expect(await screen.findByText(/Batch 1 of 3/)).toBeTruthy();
    h.emit(status({ state: 'IDLE', lastRunAtMs: later, lastRun: { read: 300, dropped: { OTP: 50 }, uploaded: 250, accepted: 249, duplicate: 1, rejected: 0, batches: 3, batchesDone: 3 } }));
    expect(await screen.findByLabelText('Uploaded: 250')).toBeTruthy();
    expect(screen.getByLabelText('Rejected: 0')).toBeTruthy();
    await fireEvent.press(screen.getByRole('button', { name: 'Go to Sync home' }));
    await waitFor(() => expect(h.deps.onFinished).toHaveBeenCalled());
    expect((await h.store.read()).step).toBe('done');
  });

  it('step 7: a failed backfill shows its code and can be retried', async () => {
    const h = await harness({ step: 'backfill', ticked: ['AXISBK'] });
    await waitFor(() => expect(h.sync.syncNow).toHaveBeenCalledTimes(1));
    h.emit(status({ state: 'FAILED', lastRunAtMs: Date.now() + 1000, lastError: { code: 'HTTP_500', at: Date.now() } }));
    expect(await screen.findByText(/HTTP_500/)).toBeTruthy();
    await fireEvent.press(screen.getByRole('button', { name: 'Try again' }));
    await waitFor(() => expect(h.sync.syncNow).toHaveBeenCalledTimes(2));
  });
});
