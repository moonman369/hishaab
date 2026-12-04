import { useGetSummary } from '@hishaab/api';
import { space } from '@hishaab/tokens';
import { useRouter } from 'expo-router';
import { useState } from 'react';
import { RefreshControl, ScrollView, View } from 'react-native';
import { DashboardView, monthLabel, monthParams } from '../../src/features/dashboard/DashboardView';
import { ENABLE_MESSAGE, enableAppLock, LockPromptCard } from '../../src/features/lock/enable';
import { lockApi } from '../../src/features/lock/instance';
import { useSyncStatus } from '../../src/features/sync/useSyncStatus';
import { prefsStore, usePrefs } from '../../src/prefsContext';
import { QueryState } from '../../src/ui/QueryState';
import { SyncStatusBar, syncStatusLine } from '../../src/ui/SyncStatusBar';
import { useTheme } from '../../src/ui/theme';

/** Home: the dashboard (SPEC-M051), the phone's own sync problems (loud, HLD §6.6) and the one-time lock offer (Q-M3). */
export default function Home() {
  const router = useRouter();
  const t = useTheme();
  const { status, perms, nowMs } = useSyncStatus();
  const { prefs, update, reload } = usePrefs();
  const [lockMessage, setLockMessage] = useState<string | null>(null);
  const [offset, setOffset] = useState(0);

  const range = monthParams(offset, nowMs);
  const byCategory = useGetSummary({ ...range, groupBy: 'category' });
  const byMerchant = useGetSummary({ ...range, groupBy: 'merchant' });
  const phone = syncStatusLine(status, perms, nowMs);

  const turnOn = async () => {
    const r = await enableAppLock(lockApi, prefsStore).catch(() => 'CANCELLED' as const);
    if (r === 'ENABLED') await reload();
    else setLockMessage(ENABLE_MESSAGE[r]);
  };

  // R-M051-5: Transactions reads these filters (SPEC-M052).
  const openTransactions = (filter: { categoryId?: string; merchantId?: string }, label: string | undefined) =>
    router.push({ pathname: '/transactions', params: { ...filter, ...range, ...(label == null ? {} : { label }) } });
  const labelOf = (groups: { key?: string; label?: string }[] | undefined, key: string) => groups?.find((g) => g.key === key)?.label;

  return (
    <ScrollView
      refreshControl={
        <RefreshControl
          refreshing={byCategory.isRefetching}
          onRefresh={() => void Promise.all([byCategory.refetch(), byMerchant.refetch()])}
          tintColor={t.text.soft}
        />
      }
    >
      {(phone.tone === 'error' || (prefs !== null && !prefs.appLock && !prefs.lockPromptAnswered)) && (
        <View style={{ padding: space.l, paddingBottom: 0, gap: space.l }}>
          {phone.tone === 'error' && <SyncStatusBar status={status} perms={perms} nowMs={nowMs} onPress={() => router.push('/sync')} />}
          {prefs !== null && !prefs.appLock && !prefs.lockPromptAnswered && (
            <LockPromptCard message={lockMessage} onTurnOn={() => void turnOn()} onNotNow={() => void update({ lockPromptAnswered: true })} />
          )}
        </View>
      )}
      <QueryState query={byCategory}>
        {(summary) => (
          <DashboardView
            summary={summary}
            merchants={byMerchant.data ?? null}
            nowMs={nowMs}
            month={monthLabel(range.from)}
            canGoForward={offset < 0}
            onPrevMonth={() => setOffset((o) => o - 1)}
            onNextMonth={() => setOffset((o) => Math.min(0, o + 1))}
            onOpenCategory={(categoryId) => openTransactions({ categoryId }, labelOf(summary.groups, categoryId))}
            onOpenMerchant={(merchantId) => openTransactions({ merchantId }, labelOf(byMerchant.data?.groups, merchantId))}
            onOpenReview={() => router.push('/review')}
          />
        )}
      </QueryState>
    </ScrollView>
  );
}
