import { useCallback, useEffect, useState } from 'react';
import { AppState } from 'react-native';
import { HishaabSync, type HishaabSyncApi, type Permissions, type SyncStatus } from '../../../modules/hishaab-sync';
import { errorCode } from '../../auth/signInErrors';

/**
 * Live sync status for Sync home (SPEC-M023): read on mount and whenever the app comes back to the
 * foreground (a revoked permission shows up there, R-M030-4), plus every status event from Kotlin (R-M022-9).
 */
export function useSyncStatus(bridge: HishaabSyncApi = HishaabSync) {
  const [status, setStatus] = useState<SyncStatus | null>(null);
  const [perms, setPerms] = useState<Permissions | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [nowMs, setNowMs] = useState(() => Date.now());

  const refresh = useCallback(async () => {
    try {
      const [s, p] = await Promise.all([bridge.getStatus(), bridge.checkPermissions()]);
      setStatus(s);
      setPerms(p);
      setError(null);
    } catch (e) {
      setError(errorCode(e));
    }
    setNowMs(Date.now());
  }, [bridge]);

  useEffect(() => {
    void refresh();
    const sub = bridge.addStatusListener((s) => {
      setStatus(s);
      setNowMs(Date.now());
    });
    const app = AppState.addEventListener('change', (state) => {
      if (state === 'active') void refresh();
    });
    const tick = setInterval(() => setNowMs(Date.now()), 60_000);
    return () => {
      sub.remove();
      app.remove();
      clearInterval(tick);
    };
  }, [bridge, refresh]);

  return { status, perms, error, nowMs, refresh };
}
