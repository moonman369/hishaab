import MaterialIcons from '@expo/vector-icons/MaterialIcons';
import type { CategoryNode, ListTransactionsParams, MerchantView, TransactionItem, TransactionPage } from '@hishaab/api';
import type { InfiniteData } from '@tanstack/react-query';
import { formatIstDate, type TxnFilter } from '@hishaab/core';
import { radius, space } from '@hishaab/tokens';
import { useInfiniteQuery, useQueryClient } from '@tanstack/react-query';
import { useCallback, useEffect, useMemo, useState } from 'react';
import { ActivityIndicator, Modal, Pressable, ScrollView, SectionList, StyleSheet, View } from 'react-native';
import { AppText } from '../../ui/AppText';
import { PillButton } from '../../ui/PillButton';
import { QueryState } from '../../ui/QueryState';
import { useTheme } from '../../ui/theme';
import { TxnRow } from '../../ui/TxnRow';
import { type ChipNames, chipsFor, groupByDay, pageParams, removeChip, SORTS, uniqueRows } from './filters';
import { FilterSheetView, type FilterOptions } from './FilterSheetView';
import { txnKeys } from './keys';
import { PaymentTypeSheet, paymentTypeOptions } from './paymentType';

function namesOf(categories: CategoryNode[], out: Record<string, string> = {}): Record<string, string> {
  for (const c of categories) {
    if (c.id != null) out[c.id] = c.name ?? 'Unnamed';
    namesOf(c.children ?? [], out);
  }
  return out;
}

/**
 * Transactions (SPEC-M052): server-side filters, sort and cursor paging (R-M052-1), sections by IST day
 * (R-M052-2), removable chips and a filter sheet (R-M052-3). A long press on a row changes its payment type
 * (debit / credit / self transfer, 2026-12-04).
 */
export function TransactionsScreen({
  initialFilter,
  fetchPage,
  onOpen,
  options,
  searchMerchants = async () => [],
  initialNames = {},
  setKind,
}: {
  initialFilter: TxnFilter;
  fetchPage: (p: ListTransactionsParams) => Promise<TransactionPage>;
  /** SPEC-M053 (detail); rows are not tappable until then. */
  onOpen?: (id: string) => void;
  options: FilterOptions;
  searchMerchants?: (q: string) => Promise<MerchantView[]>;
  /** Names for chips that came in from a link (e.g. the dashboard's merchant). */
  initialNames?: ChipNames;
  /** `PATCH /transactions/{id} {kind}`; the caller also refreshes totals. Absent = no long press. */
  setKind?: (id: string, kind: string) => Promise<void>;
}) {
  const t = useTheme();
  const [filter, setFilter] = useState<TxnFilter>(initialFilter);
  const [sheet, setSheet] = useState<'none' | 'sort' | 'filters'>('none');
  const [merchantNames, setMerchantNames] = useState<Record<string, string>>(initialNames.merchant ?? {});
  const [typeFor, setTypeFor] = useState<TransactionItem | null>(null);
  const [toast, setToast] = useState<{ text: string; undo?: () => void } | null>(null);
  const queryClient = useQueryClient();

  // The confirmation bar goes away by itself after a few seconds.
  useEffect(() => {
    if (toast === null) return;
    const timer = setTimeout(() => setToast(null), 6000);
    return () => clearTimeout(timer);
  }, [toast]);

  /** Shows a kind on the row at once (optimistic); the caller puts it back on failure. */
  const showKind = useCallback(
    (id: string, kind: string | undefined) =>
      queryClient.setQueryData<InfiniteData<TransactionPage>>(txnKeys.list(filter), (old) =>
        old === undefined
          ? old
          : { ...old, pages: old.pages.map((p) => ({ ...p, items: p.items?.map((it) => (it.id === id ? { ...it, kind } : it)) })) },
      ),
    [queryClient, filter],
  );

  /** Payment type change (R-M052-6): visible on the row before the server answers, put back if it refuses. */
  const changeKind = useCallback(
    async (item: TransactionItem, kind: string): Promise<void> => {
      if (setKind === undefined || item.id == null) return;
      const id = item.id;
      const before = item.kind ?? undefined;
      showKind(id, kind);
      try {
        await setKind(id, kind);
      } catch (e) {
        showKind(id, before);
        throw e;
      }
      const label = paymentTypeOptions(item.direction === 'CR' ? 'CR' : 'DR').find((o) => o.kind === kind)?.label ?? kind;
      setToast({
        text: `Marked as ${label}`,
        undo:
          before === undefined
            ? undefined
            : () => {
                setToast(null);
                void changeKind({ ...item, kind }, before).catch(() => setToast({ text: 'Undo failed. Change it again from the row.' }));
              },
      });
      void queryClient.invalidateQueries({ queryKey: txnKeys.all });
    },
    [setKind, showKind, queryClient],
  );

  // A new filter or sort is a new query key: paging restarts without a cursor (R-M052-1, AC-M052-1).
  const query = useInfiniteQuery({
    queryKey: txnKeys.list(filter),
    queryFn: ({ pageParam }) => fetchPage(pageParams(filter, pageParam)),
    initialPageParam: undefined as string | undefined,
    getNextPageParam: (last) => last.nextCursor ?? undefined,
  });

  const names: ChipNames = useMemo(
    () => ({
      category: { ...namesOf(options.categories), ...initialNames.category },
      account: Object.fromEntries(options.accounts.filter((a) => a.id != null).map((a) => [a.id as string, a.nickname ?? 'Account'])),
      merchant: merchantNames,
    }),
    [options, initialNames.category, merchantNames],
  );
  const chips = chipsFor(filter, names);
  const sortLabel = SORTS.find((s) => s.value === (filter.sort ?? 'time_desc'))?.label ?? 'Newest first';

  const setSort = (value: string) => {
    setSheet('none');
    setFilter((f) => {
      const next = { ...f };
      if (value === 'time_desc') delete next.sort;
      else next.sort = value;
      return next;
    });
  };

  return (
    <View style={styles.page}>
      <View style={styles.toolbar}>
        <Pressable accessibilityRole="button" accessibilityLabel={`Sort: ${sortLabel}`} onPress={() => setSheet(sheet === 'sort' ? 'none' : 'sort')} style={[styles.tool, { backgroundColor: t.bg.control }]}>
          <MaterialIcons name="sort" size={18} color={t.text.primary} />
          <AppText>{sortLabel}</AppText>
        </Pressable>
        <Pressable accessibilityRole="button" accessibilityLabel={`Filters${chips.length > 0 ? ` (${chips.length})` : ''}`} onPress={() => setSheet('filters')} style={[styles.tool, { backgroundColor: t.bg.control }]}>
          <MaterialIcons name="filter-list" size={18} color={t.text.primary} />
          <AppText>{chips.length > 0 ? `Filters (${chips.length})` : 'Filters'}</AppText>
        </Pressable>
      </View>

      {sheet === 'sort' && (
        <View style={[styles.sortList, { backgroundColor: t.bg.panel }]}>
          {SORTS.map((s) => (
            <PillButton key={s.value} label={s.label} kind={s.label === sortLabel ? 'primary' : 'secondary'} onPress={() => setSort(s.value)} />
          ))}
        </View>
      )}

      {chips.length > 0 && (
        <ScrollView horizontal showsHorizontalScrollIndicator={false} contentContainerStyle={styles.chips}>
          {chips.map((c) => (
            <Pressable
              key={`${c.key}:${c.value ?? ''}`}
              accessibilityRole="button"
              accessibilityLabel={`Remove filter ${c.label}`}
              onPress={() => setFilter((f) => removeChip(f, c))}
              style={[styles.chip, { backgroundColor: t.inverse }]}
            >
              <AppText style={{ color: t.onInverse }}>{c.label}</AppText>
              <MaterialIcons name="close" size={14} color={t.onInverse} />
            </Pressable>
          ))}
        </ScrollView>
      )}

      <QueryState
        query={{ ...query, data: query.data }}
        isEmpty={(d) => d.pages.every((p) => (p.items ?? []).length === 0)}
        empty={<AppText tone="soft">No transactions match these filters.</AppText>}
      >
        {(data) => (
          <SectionList
            testID="txn-list"
            sections={groupByDay(uniqueRows(data.pages))}
            keyExtractor={(it, i) => it.id ?? `row-${i}`}
            renderSectionHeader={({ section }) => (
              <AppText variant="caption" tone="muted" style={[styles.day, { backgroundColor: t.bg.page }]}>
                {section.day === 'unknown' ? 'Unknown date' : formatIstDate(section.day)}
              </AppText>
            )}
            renderItem={({ item }) => (
              <View style={styles.rowPad}>
                <TxnRow
                  item={item}
                  onPress={onOpen === undefined || item.id == null ? undefined : () => onOpen(item.id as string)}
                  onLongPress={setKind === undefined || item.id == null ? undefined : () => setTypeFor(item)}
                />
              </View>
            )}
            onEndReached={() => {
              if (query.hasNextPage && !query.isFetchingNextPage) void query.fetchNextPage();
            }}
            onEndReachedThreshold={0.5}
            onRefresh={() => void query.refetch()}
            refreshing={query.isRefetching && !query.isFetchingNextPage}
            ListFooterComponent={
              query.isFetchingNextPage ? (
                <ActivityIndicator style={{ padding: space.l }} />
              ) : query.isFetchNextPageError ? (
                <View style={{ padding: space.l }}>
                  <PillButton label="Load more" onPress={() => void query.fetchNextPage()} />
                </View>
              ) : undefined
            }
            stickySectionHeadersEnabled
          />
        )}
      </QueryState>

      <Modal visible={typeFor !== null} transparent animationType="slide" onRequestClose={() => setTypeFor(null)}>
        <View style={styles.sheetBackdrop}>
          {typeFor !== null && setKind !== undefined && (
            <PaymentTypeSheet
              item={typeFor}
              setKind={(_id, kind) => changeKind(typeFor, kind)}
              onCancel={() => setTypeFor(null)}
              onDone={() => setTypeFor(null)}
            />
          )}
        </View>
      </Modal>

      {toast !== null && (
        <View accessibilityLiveRegion="polite" style={[styles.toast, { backgroundColor: t.inverse }]}>
          <AppText style={{ color: t.onInverse, flex: 1 }}>{toast.text}</AppText>
          {toast.undo !== undefined && (
            <Pressable accessibilityRole="button" accessibilityLabel="Undo" onPress={toast.undo} hitSlop={8}>
              <AppText style={{ color: t.onInverse, fontWeight: '700' }}>Undo</AppText>
            </Pressable>
          )}
        </View>
      )}

      <Modal visible={sheet === 'filters'} animationType="slide" onRequestClose={() => setSheet('none')}>
        <FilterSheetView
          initial={filter}
          options={options}
          searchMerchants={searchMerchants}
          onNamesLearned={(n) => setMerchantNames((prev) => ({ ...prev, ...n }))}
          onCancel={() => setSheet('none')}
          onApply={(f) => {
            setSheet('none');
            setFilter(f);
          }}
        />
      </Modal>
    </View>
  );
}

const styles = StyleSheet.create({
  page: { flex: 1 },
  toolbar: { flexDirection: 'row', gap: space.s, paddingHorizontal: space.l, paddingTop: space.m },
  tool: { flexDirection: 'row', alignItems: 'center', gap: space.xs, borderRadius: radius.pill, paddingVertical: space.s, paddingHorizontal: space.m },
  sortList: { margin: space.l, marginBottom: 0, padding: space.m, gap: space.s, borderRadius: radius.card },
  chips: { gap: space.s, paddingHorizontal: space.l, paddingTop: space.m },
  chip: { flexDirection: 'row', alignItems: 'center', gap: space.xs, borderRadius: radius.pill, paddingVertical: space.xs, paddingHorizontal: space.m },
  day: { paddingHorizontal: space.l, paddingTop: space.m, paddingBottom: space.xs },
  rowPad: { paddingHorizontal: space.l },
  toast: {
    position: 'absolute',
    left: space.l,
    right: space.l,
    bottom: space.l,
    flexDirection: 'row',
    alignItems: 'center',
    gap: space.m,
    borderRadius: radius.pill,
    paddingVertical: space.m,
    paddingHorizontal: space.l,
  },
  sheetBackdrop: { flex: 1, justifyContent: 'flex-end', backgroundColor: 'rgba(0,0,0,0.5)' },
});
