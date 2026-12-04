import { getTransaction, updateTransaction, useListCategories, type CategoryNode } from '@hishaab/api';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { Stack, useLocalSearchParams, useRouter } from 'expo-router';
import { useMemo } from 'react';
import { editTransaction } from '../../src/features/transactions/edit';
import { txnKeys } from '../../src/features/transactions/keys';
import { TransactionDetailView } from '../../src/features/transactions/TransactionDetailView';
import { QueryState } from '../../src/ui/QueryState';

function namesOf(nodes: CategoryNode[], out: Record<string, string> = {}): Record<string, string> {
  for (const n of nodes) {
    if (n.id != null) out[n.id] = n.name ?? 'Unnamed';
    namesOf(n.children ?? [], out);
  }
  return out;
}

/** Transaction detail (SPEC-M053): `GET /transactions/{id}`; edits go through `editTransaction` (optimistic, R-M053-5). */
export default function TransactionScreen() {
  const { id } = useLocalSearchParams<{ id: string }>();
  const router = useRouter();
  const qc = useQueryClient();
  const query = useQuery({ queryKey: txnKeys.detail(id), queryFn: () => getTransaction(id) });
  const categories = useListCategories();
  const names = useMemo(() => namesOf(categories.data ?? []), [categories.data]);

  return (
    <>
      <Stack.Screen options={{ title: 'Transaction' }} />
      <QueryState query={query}>
        {(detail) => (
          <TransactionDetailView
            // A refetched note (e.g. after a conflict) resets the form.
            key={`${detail.transaction?.id ?? id}:${detail.note ?? ''}`}
            detail={detail}
            categories={categories.data ?? []}
            onEdit={(patch) => editTransaction(qc, id, patch, names, (txnId, p) => updateTransaction(txnId, { ...p }))}
            onOpenTransaction={(other) => router.push({ pathname: '/transaction/[id]', params: { id: other } })}
          />
        )}
      </QueryState>
    </>
  );
}
