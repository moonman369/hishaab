import { getGetSummaryQueryKey, type TransactionDetail, type TransactionItem, type TransactionPage } from '@hishaab/api';
import { ApiProblem } from '@hishaab/core';
import type { InfiniteData, QueryClient } from '@tanstack/react-query';
import { errorCode } from '../../auth/signInErrors';
import { txnKeys } from './keys';

/** `PATCH /transactions/{id}` (BACKEND-FOR-ANDROID §5.3). `null` clears the note / withdraws your category. */
export interface TxnPatch {
  kind?: string;
  note?: string | null;
  hidden?: boolean;
  categoryId?: string | null;
  categoryScope?: 'ONCE' | 'ALWAYS';
  applyPast?: boolean;
}

/** What the edit form holds. */
export interface TxnDraft {
  categoryId: string | null;
  note: string;
  hidden: boolean;
  kind: string | null;
}

/** R-M053-2: only the changed fields; the category scope goes with a category change only. */
export function buildPatch(before: TxnDraft, after: TxnDraft, scope?: { scope: 'ONCE' | 'ALWAYS'; applyPast: boolean }): TxnPatch {
  const p: TxnPatch = {};
  if (after.categoryId !== before.categoryId) {
    p.categoryId = after.categoryId;
    if (after.categoryId !== null && scope?.scope === 'ALWAYS') {
      p.categoryScope = 'ALWAYS';
      if (scope.applyPast) p.applyPast = true;
    }
  }
  const note = after.note.trim();
  if (note !== before.note.trim()) p.note = note === '' ? null : note;
  if (after.hidden !== before.hidden) p.hidden = after.hidden;
  if (after.kind !== null && after.kind !== before.kind) p.kind = after.kind;
  return p;
}

/** The edit as the server will show it, for the optimistic update. */
export function applyPatch(it: TransactionItem, p: TxnPatch, categoryNames: Record<string, string>): TransactionItem {
  const next: TransactionItem = { ...it };
  if ('categoryId' in p) {
    if (p.categoryId == null) {
      next.category = undefined;
      next.categorySource = 'NONE';
    } else {
      next.category = { id: p.categoryId, name: categoryNames[p.categoryId] ?? it.category?.name };
      next.categorySource = 'USER';
    }
  }
  if (p.hidden === true) next.status = 'HIDDEN';
  if (p.hidden === false && it.status === 'HIDDEN') next.status = 'CONFIRMED';
  if (p.kind !== undefined) next.kind = p.kind;
  return next;
}

export type EditResult = { ok: true } | { ok: false; code: string; conflict: boolean };

/**
 * R-M053-5: show the edit at once in the detail and every loaded list, send it, then take the server's answer.
 * On an error everything goes back (AC-M053-3); on a 409 the detail is also marked stale so the screen refetches
 * and shows "This changed, here is the latest" (SPEC §4.6).
 */
export async function editTransaction(
  qc: QueryClient,
  id: string,
  patch: TxnPatch,
  categoryNames: Record<string, string>,
  run: (id: string, patch: TxnPatch) => Promise<TransactionDetail>,
): Promise<EditResult> {
  const detailKey = txnKeys.detail(id);
  const previousDetail = qc.getQueryData<TransactionDetail>(detailKey);
  const previousLists = qc.getQueriesData<InfiniteData<TransactionPage>>({ queryKey: [...txnKeys.all, 'list'] });

  if (previousDetail?.transaction !== undefined) {
    qc.setQueryData<TransactionDetail>(detailKey, {
      ...previousDetail,
      transaction: applyPatch(previousDetail.transaction, patch, categoryNames),
      ...('note' in patch ? { note: patch.note ?? undefined } : {}),
    });
  }
  for (const [key, data] of previousLists) {
    if (data === undefined) continue;
    qc.setQueryData<InfiniteData<TransactionPage>>(key, {
      ...data,
      pages: data.pages.map((pg) => ({ ...pg, items: pg.items?.map((it) => (it.id === id ? applyPatch(it, patch, categoryNames) : it)) })),
    });
  }

  try {
    const fresh = await run(id, patch);
    qc.setQueryData(detailKey, fresh);
    void qc.invalidateQueries({ queryKey: [...txnKeys.all, 'list'] });
    void qc.invalidateQueries({ queryKey: getGetSummaryQueryKey() });
    return { ok: true };
  } catch (e) {
    if (previousDetail !== undefined) qc.setQueryData(detailKey, previousDetail);
    for (const [key, data] of previousLists) qc.setQueryData(key, data);
    const conflict = e instanceof ApiProblem && e.status === 409;
    if (conflict) void qc.invalidateQueries({ queryKey: detailKey });
    return { ok: false, code: errorCode(e), conflict };
  }
}
