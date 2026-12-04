import { describe, expect, it } from '@jest/globals';
import type { TransactionItem } from '@hishaab/api';
import { toQuery } from '@hishaab/core';
import {
  CATEGORY_SOURCE_TAG,
  chipsFor,
  filterFromRoute,
  groupByDay,
  needsReview,
  pageParams,
  PAGE_SIZE,
  removeChip,
  uniqueRows,
} from '../../src/features/transactions/filters';

function item(over: Partial<TransactionItem> = {}): TransactionItem {
  return { id: 't1', amountPaise: 45_000, direction: 'DR', status: 'CONFIRMED', openReviewCount: 0, txnTime: '2026-11-03T09:03:00+05:30', ...over };
}

describe('filters (SPEC-M052)', () => {
  it('R-M051-5 / R-M052-1 the dashboard link becomes a filter with the backend names', () => {
    expect(filterFromRoute({ categoryId: 'c-food', from: '2026-11-01', to: '2026-11-30' })).toEqual({
      categoryId: ['c-food'],
      from: '2026-11-01',
      to: '2026-11-30',
    });
    expect(filterFromRoute({ merchantId: 'm-1', unknown: 'x' })).toEqual({ merchantId: ['m-1'] });
    expect(filterFromRoute({})).toEqual({});
  });

  it('AC-M052-1 page params: the filter plus the cursor; no cursor on the first page', () => {
    expect(pageParams({ sort: 'amount_desc' }, undefined)).toEqual({ sort: 'amount_desc', limit: PAGE_SIZE });
    expect(pageParams({ sort: 'amount_desc' }, 'c1')).toEqual({ sort: 'amount_desc', limit: PAGE_SIZE, cursor: 'c1' });
  });

  it('AC-M052-2 "Food" + "UPI" is sent as categoryId=<food>&channel=UPI', () => {
    const q = new URLSearchParams(toQuery({ categoryId: ['c-food'], channel: ['UPI'] }));
    expect(q.getAll('categoryId')).toEqual(['c-food']);
    expect(q.getAll('channel')).toEqual(['UPI']);
    expect([...q.keys()].sort()).toEqual(['categoryId', 'channel']);
  });

  it('R-M052-3 active filters become chips, and a chip can be removed', () => {
    const f = { categoryId: ['c-food', 'c-travel'], channel: ['UPI'], minPaise: 10_000, q: 'cafe', sort: 'amount_desc' };
    const names = { category: { 'c-food': 'Food', 'c-travel': 'Travel' } };
    const chips = chipsFor(f, names);
    expect(chips.map((c) => c.label)).toEqual(['Food', 'Travel', 'UPI', 'Min ₹100.00', '"cafe"']);
    const after = removeChip(f, chips[0]!);
    expect(after.categoryId).toEqual(['c-travel']);
    const none = removeChip(removeChip(after, chipsFor(after, names)[0]!), chipsFor(after, names)[1]!);
    expect(none.categoryId).toBeUndefined();
    expect(none.channel).toBeUndefined();
    expect(none.sort).toBe('amount_desc'); // sort is not a chip
  });

  it('R-M052-4 hidden transactions only when the status filter asks: no status = the backend default', () => {
    expect(chipsFor({}, {})).toEqual([]);
    expect(chipsFor({ status: ['HIDDEN'] }, {}).map((c) => c.label)).toEqual(['Hidden']);
  });

  it('R-M052-2 rows are grouped by IST day, keeping the server order', () => {
    const rows = [
      item({ id: 'a', txnTime: '2026-11-03T23:50:00+05:30' }),
      item({ id: 'b', txnTime: '2026-11-03T18:40:00Z' }), // 4 Nov 00:10 IST
      item({ id: 'c', txnTime: '2026-11-02T10:00:00+05:30' }),
    ];
    const sorted = [rows[1]!, rows[0]!, rows[2]!];
    expect(groupByDay(sorted).map((s) => [s.day, s.data.map((r) => r.id)])).toEqual([
      ['2026-11-04', ['b']],
      ['2026-11-03', ['a']],
      ['2026-11-02', ['c']],
    ]);
  });

  it('AC-M052-3 needs review when PENDING or it has open questions', () => {
    expect(needsReview(item({ status: 'PENDING' }))).toBe(true);
    expect(needsReview(item({ openReviewCount: 1 }))).toBe(true);
    expect(needsReview(item())).toBe(false);
  });

  it('category source tags: You / Rule / AI / none', () => {
    expect(CATEGORY_SOURCE_TAG).toEqual({ USER: 'You', RULE: 'Rule', AI: 'AI', NONE: 'none' });
  });

  it('a row repeated by a later page is shown once', () => {
    expect(uniqueRows([{ items: [item({ id: 'a' }), item({ id: 'b' })] }, { items: [item({ id: 'b' }), item({ id: 'c' })] }]).map((r) => r.id)).toEqual(['a', 'b', 'c']);
  });
});
