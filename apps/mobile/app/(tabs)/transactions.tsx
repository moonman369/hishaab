import { getGetSummaryQueryKey, listTransactions, searchMerchants, updateTransaction, useListAccounts, useListCategories } from '@hishaab/api';
import { useQueryClient } from '@tanstack/react-query';
import { useLocalSearchParams, useRouter } from 'expo-router';
import { useMemo } from 'react';
import { filterFromRoute } from '../../src/features/transactions/filters';
import { TransactionsScreen } from '../../src/features/transactions/TransactionsScreen';

/**
 * Transactions tab (SPEC-M052). The dashboard opens it with `categoryId` or `merchantId` plus the month
 * (R-M051-5); `label` is that category's or merchant's name, only for the chip.
 */
export default function Transactions() {
  const params = useLocalSearchParams<Record<string, string>>();
  const categories = useListCategories();
  const accounts = useListAccounts();
  const queryClient = useQueryClient();
  const router = useRouter();

  const initialFilter = useMemo(() => filterFromRoute(params), [params]);
  const initialNames = useMemo(() => {
    const label = typeof params.label === 'string' ? params.label : undefined;
    if (label === undefined) return {};
    if (params.categoryId) return { category: { [params.categoryId]: label } };
    if (params.merchantId) return { merchant: { [params.merchantId]: label } };
    return {};
  }, [params]);
  const options = useMemo(() => ({ categories: categories.data ?? [], accounts: accounts.data ?? [] }), [categories.data, accounts.data]);

  return (
    <TransactionsScreen
      // A new link from the dashboard starts a fresh list with its filter.
      key={JSON.stringify(initialFilter)}
      initialFilter={initialFilter}
      initialNames={initialNames}
      fetchPage={(p) => listTransactions(p)}
      onOpen={(id) => router.push({ pathname: '/transaction/[id]', params: { id } })}
      options={options}
      searchMerchants={(q) => searchMerchants({ q, limit: 20 })}
      setKind={async (id, kind) => {
        await updateTransaction(id, { kind });
        // Spend / income totals change with the type: refresh every summary (the dashboard).
        await queryClient.invalidateQueries({ queryKey: getGetSummaryQueryKey() });
      }}
    />
  );
}
