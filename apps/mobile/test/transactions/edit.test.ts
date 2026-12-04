import { describe, expect, it, jest } from '@jest/globals';
import type { TransactionDetail, TransactionItem, TransactionPage } from '@hishaab/api';
import { ApiProblem } from '@hishaab/core';
import { type InfiniteData, QueryClient } from '@tanstack/react-query';
import { applyPatch, buildPatch, editTransaction, type TxnDraft } from '../../src/features/transactions/edit';
import { txnKeys } from '../../src/features/transactions/keys';

function item(over: Partial<TransactionItem> = {}): TransactionItem {
  return {
    id: 't1',
    amountPaise: 45_000,
    direction: 'DR',
    kind: 'SPEND',
    status: 'CONFIRMED',
    openReviewCount: 0,
    merchant: { id: 'm1', name: 'Cafe One' },
    category: { id: 'c-food', name: 'Food' },
    categorySource: 'RULE',
    ...over,
  };
}
const detail = (over: Partial<TransactionItem> = {}, note?: string): TransactionDetail => ({ transaction: item(over), note, evidence: [], history: [] });
const draftOf = (d: TransactionDetail): TxnDraft => ({ categoryId: d.transaction?.category?.id ?? null, note: d.note ?? '', hidden: d.transaction?.status === 'HIDDEN', kind: d.transaction?.kind ?? null });

function seeded() {
  const qc = new QueryClient({ defaultOptions: { queries: { gcTime: Infinity } } });
  qc.setQueryData(txnKeys.detail('t1'), detail());
  const page: InfiniteData<TransactionPage> = { pages: [{ items: [item(), item({ id: 't2' })] }], pageParams: [undefined] };
  qc.setQueryData(txnKeys.list({}), page);
  return qc;
}
const listItem = (qc: QueryClient, id = 't1') =>
  qc.getQueryData<InfiniteData<TransactionPage>>(txnKeys.list({}))?.pages[0]?.items?.find((i) => i.id === id);

describe('transaction edits (SPEC-M053)', () => {
  it('R-M053-2 the PATCH carries only what changed', () => {
    const d = detail({}, 'old note');
    const base = draftOf(d);
    expect(buildPatch(base, { ...base })).toEqual({});
    expect(buildPatch(base, { ...base, note: 'new' })).toEqual({ note: 'new' });
    expect(buildPatch(base, { ...base, note: '  ' })).toEqual({ note: null }); // an empty note clears it
    expect(buildPatch(base, { ...base, hidden: true })).toEqual({ hidden: true });
    expect(buildPatch(base, { ...base, kind: 'TRANSFER' })).toEqual({ kind: 'TRANSFER' });
    expect(buildPatch(base, { ...base, categoryId: 'c-travel' }, { scope: 'ALWAYS', applyPast: true })).toEqual({
      categoryId: 'c-travel',
      categoryScope: 'ALWAYS',
      applyPast: true,
    });
    expect(buildPatch(base, { ...base, categoryId: null })).toEqual({ categoryId: null }); // withdraw your category
    expect(buildPatch(base, { ...base, note: 'x' }, { scope: 'ALWAYS', applyPast: true })).toEqual({ note: 'x' }); // scope only with a category
  });

  it('applyPatch shows the edit on an item the way the server will', () => {
    expect(applyPatch(item(), { categoryId: 'c-travel' }, { 'c-travel': 'Travel' })).toMatchObject({ category: { id: 'c-travel', name: 'Travel' }, categorySource: 'USER' });
    expect(applyPatch(item(), { categoryId: null }, {})).toMatchObject({ category: undefined, categorySource: 'NONE' });
    expect(applyPatch(item(), { hidden: true }, {}).status).toBe('HIDDEN');
    expect(applyPatch(item(), { kind: 'TRANSFER' }, {}).kind).toBe('TRANSFER');
  });

  it('R-M053-5 an edit shows at once in the detail and the list, and the server answer replaces it', async () => {
    const qc = seeded();
    let finish: (d: TransactionDetail) => void = () => undefined;
    const run = jest.fn(() => new Promise<TransactionDetail>((resolve) => (finish = resolve)));
    const done = editTransaction(qc, 't1', { categoryId: 'c-travel' }, { 'c-travel': 'Travel' }, run);
    expect(listItem(qc)?.category?.name).toBe('Travel');
    expect(qc.getQueryData<TransactionDetail>(txnKeys.detail('t1'))?.transaction?.category?.name).toBe('Travel');
    expect(listItem(qc, 't2')?.category?.name).toBe('Food'); // other rows untouched
    finish(detail({ category: { id: 'c-travel', name: 'Travel (server)' }, categorySource: 'USER' }));
    await expect(done).resolves.toEqual({ ok: true });
    expect(qc.getQueryData<TransactionDetail>(txnKeys.detail('t1'))?.transaction?.category?.name).toBe('Travel (server)');
  });

  it('AC-M053-3 a failed PATCH restores the previous category in the list (and the detail)', async () => {
    const qc = seeded();
    const run = jest.fn(async (): Promise<TransactionDetail> => {
      throw new ApiProblem(500, 'INTERNAL_ERROR', null);
    });
    await expect(editTransaction(qc, 't1', { categoryId: 'c-travel' }, { 'c-travel': 'Travel' }, run)).resolves.toEqual({ ok: false, code: 'INTERNAL_ERROR', conflict: false });
    expect(listItem(qc)?.category?.name).toBe('Food');
    expect(qc.getQueryData<TransactionDetail>(txnKeys.detail('t1'))?.transaction?.category?.name).toBe('Food');
  });

  it('R-M053-5 a 409 also rolls back and says so, so the screen refetches and shows the latest', async () => {
    const qc = seeded();
    const run = jest.fn(async (): Promise<TransactionDetail> => {
      throw new ApiProblem(409, 'REVIEW_STALE', null);
    });
    await expect(editTransaction(qc, 't1', { note: 'x' }, {}, run)).resolves.toEqual({ ok: false, code: 'REVIEW_STALE', conflict: true });
    expect(qc.getQueryState(txnKeys.detail('t1'))?.isInvalidated).toBe(true);
  });
});
