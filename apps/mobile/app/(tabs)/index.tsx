import { type BalancesAccountBalance, clearAccountBalance, getGetBalancesQueryKey, setAccountBalance, useGetBalances, useGetSummary } from '@hishaab/api';
import { space } from '@hishaab/tokens';
import { useQueryClient } from '@tanstack/react-query';
import { useRouter } from 'expo-router';
import { useState } from 'react';
import { Modal, RefreshControl, ScrollView, View } from 'react-native';
import { checkBalances, checkSummary } from '../../src/api/requireFields';
import { BalanceCard, SetBalanceSheet } from '../../src/features/dashboard/balances';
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
  // Money fields are checked as they arrive: a missing one is an error state with Retry, never a crash or ₹0.
  const byCategory = useGetSummary({ ...range, groupBy: 'category' }, { query: { select: checkSummary } });
  const byMerchant = useGetSummary({ ...range, groupBy: 'merchant' }, { query: { select: checkSummary } });
  const balances = useGetBalances({ query: { select: checkBalances } });
  const queryClient = useQueryClient();
  const [balanceFor, setBalanceFor] = useState<BalancesAccountBalance | null>(null);
  const refreshBalances = () => queryClient.invalidateQueries({ queryKey: getGetBalancesQueryKey() });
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
          onRefresh={() => void Promise.all([byCategory.refetch(), byMerchant.refetch(), balances.refetch()])}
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
      <View style={{ paddingHorizontal: space.l, paddingTop: space.l }}>
        <QueryState query={balances}>{(b) => <BalanceCard balances={b} onSet={setBalanceFor} />}</QueryState>
      </View>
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
      <Modal visible={balanceFor !== null} transparent animationType="slide" onRequestClose={() => setBalanceFor(null)}>
        <View style={{ flex: 1, justifyContent: 'flex-end', backgroundColor: 'rgba(0,0,0,0.5)' }}>
          {balanceFor !== null && (
            <SetBalanceSheet
              account={balanceFor}
              nowMs={Date.now()}
              onClose={() => setBalanceFor(null)}
              onSave={async (id, amountPaise, asOf) => {
                await setAccountBalance(id, asOf === undefined ? { amountPaise } : { amountPaise, asOf });
                await refreshBalances();
              }}
              onClear={async (id) => {
                await clearAccountBalance(id);
                await refreshBalances();
              }}
            />
          )}
        </View>
      </Modal>
    </ScrollView>
  );
}
