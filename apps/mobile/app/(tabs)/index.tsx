import { space } from '@hishaab/tokens';
import { useRouter } from 'expo-router';
import { useState } from 'react';
import { ScrollView } from 'react-native';
import { ENABLE_MESSAGE, enableAppLock, LockPromptCard } from '../../src/features/lock/enable';
import { lockApi } from '../../src/features/lock/instance';
import { useSyncStatus } from '../../src/features/sync/useSyncStatus';
import { prefsStore, usePrefs } from '../../src/prefsContext';
import { AppText } from '../../src/ui/AppText';
import { Card } from '../../src/ui/Card';
import { SyncStatusBar } from '../../src/ui/SyncStatusBar';

/** Home (SPEC-M050 shell). The dashboard (SPEC-M051) fills this in; freshness is shown from day one (HLD §6.6). */
export default function Home() {
  const router = useRouter();
  const { status, perms, nowMs } = useSyncStatus();
  const { prefs, update, reload } = usePrefs();
  const [lockMessage, setLockMessage] = useState<string | null>(null);

  const turnOn = async () => {
    const r = await enableAppLock(lockApi, prefsStore).catch(() => 'CANCELLED' as const);
    if (r === 'ENABLED') await reload();
    else setLockMessage(ENABLE_MESSAGE[r]);
  };

  return (
    <ScrollView contentContainerStyle={{ padding: space.l, gap: space.l }}>
      <SyncStatusBar status={status} perms={perms} nowMs={nowMs} onPress={() => router.push('/sync')} />
      {prefs !== null && !prefs.appLock && !prefs.lockPromptAnswered && (
        <LockPromptCard message={lockMessage} onTurnOn={() => void turnOn()} onNotNow={() => void update({ lockPromptAnswered: true })} />
      )}
      <Card>
        <AppText variant="title">This month</AppText>
        <AppText tone="soft">Spending, income and categories will appear here with the dashboard.</AppText>
      </Card>
    </ScrollView>
  );
}
