import { describe, expect, it, jest } from '@jest/globals';
import { fireEvent, render, screen } from '@testing-library/react-native';
import { SyncHomeView, type SyncHomeViewProps } from '../../src/features/sync/SyncHomeView';
import { HOUR, NOW, allowed, status } from './fixtures';

function props(over: Partial<SyncHomeViewProps> = {}): SyncHomeViewProps {
  return {
    status: status(),
    perms: allowed,
    nowMs: NOW,
    onSyncNow: jest.fn(),
    onOpenSetup: jest.fn(),
    onGrantPermission: jest.fn(),
    onSeeDropped: jest.fn(),
    onSeeRejected: jest.fn(),
    ...over,
  };
}

describe('Sync home (SPEC-M023)', () => {
  it('AC-M023-1 FAILED with HASH_MISMATCH shows the red banner with the code', async () => {
    await render(<SyncHomeView {...props({ status: status({ state: 'FAILED', lastError: { code: 'HASH_MISMATCH', at: NOW } }) })} />);
    expect(screen.getByTestId('sync-banner')).toBeTruthy();
    expect(screen.getByText(/HASH_MISMATCH/)).toBeTruthy();
    expect(screen.getByText('Failed')).toBeTruthy();
  });

  it('AC-M023-2 last success 40 h ago while idle shows the late banner', async () => {
    await render(<SyncHomeView {...props({ status: status({ lastSuccessAtMs: NOW - 40 * HOUR }) })} />);
    expect(screen.getByText('Sync is late')).toBeTruthy();
  });

  it('AC-M023-3 shows the last run counts, drops by reason included', async () => {
    const lastRun = { read: 40, dropped: { OTP: 3, PROMO: 5 }, uploaded: 12, accepted: 11, duplicate: 1, rejected: 0, batches: 1, batchesDone: 1 };
    await render(<SyncHomeView {...props({ status: status({ lastRun }) })} />);
    expect(screen.getByLabelText('Uploaded: 12')).toBeTruthy();
    expect(screen.getByLabelText('Dropped, OTP: 3')).toBeTruthy();
    expect(screen.getByLabelText('Dropped, Promotion: 5')).toBeTruthy();
    expect(screen.getByLabelText('Read: 40')).toBeTruthy();
  });

  it('shows last success and next run times in IST', async () => {
    await render(<SyncHomeView {...props()} />);
    expect(screen.getByText(/2 h ago/)).toBeTruthy();
    expect(screen.getByText('3 Dec 2026, 01:30')).toBeTruthy(); // NOW + 8 h = 20:00Z = 01:30 IST next day
  });

  it('the banner action does the fix', async () => {
    const p = props({ perms: { ...allowed, sms: 'denied' } });
    await render(<SyncHomeView {...p} />);
    await fireEvent.press(screen.getByRole('button', { name: 'Grant permission' }));
    expect(p.onGrantPermission).toHaveBeenCalled();
  });

  it('Sync now, See dropped and See rejected call their handlers; Sync now is off while running', async () => {
    const p = props();
    const { rerender } = await render(<SyncHomeView {...p} />);
    await fireEvent.press(screen.getByRole('button', { name: 'Sync now' }));
    await fireEvent.press(screen.getByRole('button', { name: 'See dropped' }));
    await fireEvent.press(screen.getByRole('button', { name: 'See rejected' }));
    expect(p.onSyncNow).toHaveBeenCalledTimes(1);
    expect(p.onSeeDropped).toHaveBeenCalledTimes(1);
    expect(p.onSeeRejected).toHaveBeenCalledTimes(1);

    await rerender(<SyncHomeView {...p} status={status({ state: 'RUNNING' })} />);
    expect(screen.getByText('Running')).toBeTruthy();
    expect(screen.getByRole('button', { name: 'Sync now' })).toBeDisabled();
  });

  it('a bridge error is shown with its code (R-M023-4), not as an empty screen (H-13)', async () => {
    await render(<SyncHomeView {...props({ status: null, error: 'SMS_PERMISSION_MISSING' })} />);
    expect(screen.getByText(/SMS_PERMISSION_MISSING/)).toBeTruthy();
  });
});
