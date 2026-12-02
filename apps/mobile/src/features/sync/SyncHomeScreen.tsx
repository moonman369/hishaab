import { useEffect, useState } from 'react';
import { HishaabSync, type HishaabSyncApi } from '../../../modules/hishaab-sync';
import { errorCode } from '../../auth/signInErrors';
import { SyncHomeView } from './SyncHomeView';
import { useSyncStatus } from './useSyncStatus';

export type SyncRoute = '/setup' | '/sync/dropped' | '/sync/rejected';

/** Sync home wired to the bridge (SPEC-M023). Navigation and sign-out come from the route. */
export function SyncHomeScreen({ navigate, onSignOut, bridge = HishaabSync }: {
  navigate: (route: SyncRoute) => void;
  onSignOut?: () => void;
  bridge?: HishaabSyncApi;
}) {
  const { status, perms, error, nowMs, refresh } = useSyncStatus(bridge);
  const [actionError, setActionError] = useState<string | null>(null);

  // R-M022-2: make sure the daily run exists whenever the app starts on a set-up phone.
  useEffect(() => {
    void (async () => {
      try {
        if (await bridge.isConfigured()) await bridge.ensureScheduled();
      } catch (e) {
        setActionError(errorCode(e));
      }
    })();
  }, [bridge]);

  async function act(f: () => Promise<unknown>) {
    setActionError(null);
    try {
      await f();
    } catch (e) {
      setActionError(errorCode(e));
    }
    await refresh();
  }

  return (
    <SyncHomeView
      status={status}
      perms={perms}
      nowMs={nowMs}
      error={actionError ?? error}
      onSyncNow={() => void act(() => bridge.syncNow())}
      onOpenSetup={() => navigate('/setup')}
      onGrantPermission={() =>
        void act(async () => {
          // 'blocked' means Android will not show the prompt again: App info is the only way.
          if (perms?.sms === 'blocked' || (await bridge.requestSmsPermission()) === 'blocked') await bridge.openAppSettings();
        })
      }
      onSeeDropped={() => navigate('/sync/dropped')}
      onSeeRejected={() => navigate('/sync/rejected')}
      onSignOut={onSignOut}
    />
  );
}
