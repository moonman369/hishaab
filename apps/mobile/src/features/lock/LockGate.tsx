import { space } from '@hishaab/tokens';
import { type ReactNode, useCallback, useEffect, useRef, useState } from 'react';
import { AppState, StyleSheet, View } from 'react-native';
import { AppText } from '../../ui/AppText';
import { PillButton } from '../../ui/PillButton';
import { useTheme } from '../../ui/theme';

/** R-M050-3: the app locks again after this long in the background. */
export const LOCK_AFTER_BACKGROUND_MS = 5 * 60_000;

export function lockedAfterResume(enabled: boolean, backgroundedAtMs: number | null, nowMs: number): boolean {
  return enabled && backgroundedAtMs !== null && nowMs - backgroundedAtMs >= LOCK_AFTER_BACKGROUND_MS;
}

/** Fingerprint / screen lock and the recent-apps cover (mocked in tests). */
export interface LockApi {
  /** A fingerprint, face or screen lock (PIN, pattern, password) is set up on the phone. */
  canAuthenticate(): Promise<boolean>;
  /** Shows the system prompt; true when it succeeded. */
  authenticate(): Promise<boolean>;
  /** FLAG_SECURE: hide the app in recent apps while the lock is on. */
  setSecureScreen(on: boolean): Promise<void>;
}

/**
 * App lock (R-M050-3, Q-M3 off by default). When on: asks on open and after 5 min in the background, and the
 * app is hidden in recent apps. On open nothing of the app is rendered until unlocked; later locks cover the app
 * (so the screen you were on is kept) with an opaque lock screen.
 */
export function LockGate({ enabled, api, children }: { enabled: boolean; api: LockApi; children: ReactNode }) {
  const t = useTheme();
  const [locked, setLocked] = useState(enabled);
  const [unlockedOnce, setUnlockedOnce] = useState(!enabled);
  const backgroundedAt = useRef<number | null>(null);
  const asking = useRef(false);

  useEffect(() => {
    api.setSecureScreen(enabled).catch(() => undefined);
    if (!enabled) {
      setLocked(false);
      setUnlockedOnce(true);
    }
  }, [api, enabled]);

  useEffect(() => {
    const sub = AppState.addEventListener('change', (state) => {
      if (state === 'background') {
        backgroundedAt.current = Date.now();
      } else if (state === 'active') {
        if (lockedAfterResume(enabled, backgroundedAt.current, Date.now())) setLocked(true);
        backgroundedAt.current = null;
      }
    });
    return () => sub.remove();
  }, [enabled]);

  const unlock = useCallback(async () => {
    if (asking.current) return;
    asking.current = true;
    try {
      if (await api.authenticate()) {
        setLocked(false);
        setUnlockedOnce(true);
      }
    } catch {
      // stays locked; the Unlock button tries again
    } finally {
      asking.current = false;
    }
  }, [api]);

  useEffect(() => {
    if (locked) void unlock();
  }, [locked, unlock]);

  const lockScreen = (
    <View style={[StyleSheet.absoluteFill, styles.lock, { backgroundColor: t.bg.page }]}>
      <AppText variant="heading">Hishaab is locked</AppText>
      <AppText tone="soft">Use your fingerprint or screen lock to open it.</AppText>
      <PillButton label="Unlock" onPress={() => void unlock()} />
    </View>
  );

  if (!unlockedOnce) return lockScreen;
  return (
    <View style={styles.fill}>
      {children}
      {locked && lockScreen}
    </View>
  );
}

const styles = StyleSheet.create({
  fill: { flex: 1 },
  lock: { alignItems: 'center', justifyContent: 'center', gap: space.l, padding: space.xl },
});
