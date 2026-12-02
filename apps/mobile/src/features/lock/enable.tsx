import { space } from '@hishaab/tokens';
import { View } from 'react-native';
import type { PrefsStore } from '../../prefs';
import { AppText } from '../../ui/AppText';
import { Card } from '../../ui/Card';
import { PillButton } from '../../ui/PillButton';
import type { LockApi } from './LockGate';

export type EnableResult = 'ENABLED' | 'CANCELLED' | 'NO_SCREEN_LOCK';

/** Turns the app lock on only after one successful check, so you cannot lock yourself out by accident. */
export async function enableAppLock(api: LockApi, prefs: Pick<PrefsStore, 'update'>): Promise<EnableResult> {
  if (!(await api.canAuthenticate())) return 'NO_SCREEN_LOCK';
  if (!(await api.authenticate())) return 'CANCELLED';
  await prefs.update({ appLock: true, lockPromptAnswered: true });
  return 'ENABLED';
}

export const ENABLE_MESSAGE: Record<Exclude<EnableResult, 'ENABLED'>, string> = {
  NO_SCREEN_LOCK: 'Set up a fingerprint or screen lock on this phone first (Android Settings → Security).',
  CANCELLED: 'The check did not finish, so the lock is still off.',
};

/** Q-M3: the lock is off by default; Home offers it once. */
export function LockPromptCard({ onTurnOn, onNotNow, message }: { onTurnOn: () => void; onNotNow: () => void; message: string | null }) {
  return (
    <Card>
      <AppText variant="title">Lock Hishaab?</AppText>
      <AppText tone="soft">
        Ask for your fingerprint or screen lock when the app opens, and hide it in recent apps. You can change this later in
        Settings.
      </AppText>
      {message !== null && <AppText tone="soft">{message}</AppText>}
      <View style={{ flexDirection: 'row', gap: space.s }}>
        <PillButton label="Turn on" onPress={onTurnOn} />
        <PillButton label="Not now" kind="secondary" onPress={onNotNow} />
      </View>
    </Card>
  );
}
