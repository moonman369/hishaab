import { describe, expect, it } from '@jest/globals';
import { syncBanner } from '../../src/features/sync/banner';
import { HOUR, NOW, allowed, status } from './fixtures';

describe('Sync home banner (R-M023-2)', () => {
  it('AC-M023-1 FAILED with HASH_MISMATCH gives a red banner carrying the code', () => {
    const b = syncBanner(status({ state: 'FAILED', lastError: { code: 'HASH_MISMATCH', at: NOW } }), allowed, NOW);
    expect(b).toMatchObject({ code: 'HASH_MISMATCH', action: 'SYNC_NOW' });
  });

  it('AC-M023-2 no success for 40 h while IDLE says sync is late', () => {
    const b = syncBanner(status({ lastSuccessAtMs: NOW - 40 * HOUR }), allowed, NOW);
    expect(b).toMatchObject({ code: 'SYNC_LATE', title: 'Sync is late', action: 'SYNC_NOW' });
    expect(b?.detail).toContain('40 h ago');
  });

  it('35 h is not late yet; a running sync is not late', () => {
    expect(syncBanner(status({ lastSuccessAtMs: NOW - 35 * HOUR }), allowed, NOW)).toBeNull();
    expect(syncBanner(status({ state: 'RUNNING', lastSuccessAtMs: NOW - 40 * HOUR }), allowed, NOW)).toBeNull();
  });

  it('never synced (but set up) is shown, not hidden (H-13)', () => {
    expect(syncBanner(status({ lastSuccessAtMs: null }), allowed, NOW)).toMatchObject({ code: 'SYNC_LATE', detail: 'No successful sync yet.' });
  });

  it('a missing SMS permission asks you to grant it', () => {
    expect(syncBanner(status(), { ...allowed, sms: 'denied' }, NOW)).toMatchObject({ code: 'SMS_PERMISSION_MISSING', action: 'GRANT_PERMISSION' });
    expect(syncBanner(status(), { ...allowed, sms: 'blocked' }, NOW)).toMatchObject({ action: 'GRANT_PERMISSION' });
  });

  it('a removed phone says so and opens setup (SPEC §4.6)', () => {
    const b = syncBanner(status({ state: 'NEEDS_SETUP', lastError: { code: 'DEVICE_REVOKED', at: NOW } }), allowed, NOW);
    expect(b).toMatchObject({ code: 'DEVICE_REVOKED', title: 'This phone was removed', action: 'OPEN_SETUP' });
  });

  it('a phone that was never set up opens setup', () => {
    expect(syncBanner(status({ state: 'NEEDS_SETUP', lastError: { code: 'NOT_CONFIGURED', at: NOW } }), allowed, NOW))
      .toMatchObject({ code: 'NOT_CONFIGURED', action: 'OPEN_SETUP' });
  });

  it('a healthy phone has no banner', () => {
    expect(syncBanner(status(), allowed, NOW)).toBeNull();
  });
});
