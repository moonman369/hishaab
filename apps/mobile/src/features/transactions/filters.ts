import type { ListTransactionsParams, TransactionItem } from '@hishaab/api';
import { formatInr, formatIstDate, istDay, paise, type TxnFilter } from '@hishaab/core';

/** R-M052-1: one page from the server; the cursor comes back as `nextCursor`. */
export const PAGE_SIZE = 50;

export function pageParams(filter: TxnFilter, cursor: string | undefined): ListTransactionsParams {
  return cursor === undefined ? { ...filter, limit: PAGE_SIZE } : { ...filter, limit: PAGE_SIZE, cursor };
}

export const SORTS = [
  { value: 'time_desc', label: 'Newest first' },
  { value: 'time_asc', label: 'Oldest first' },
  { value: 'amount_desc', label: 'Amount: high to low' },
  { value: 'amount_asc', label: 'Amount: low to high' },
  { value: 'merchant_asc', label: 'Merchant A–Z' },
] as const;

export const KIND_LABEL: Record<string, string> = {
  SPEND: 'Spend',
  INCOME: 'Income',
  TRANSFER: 'Transfer',
  REFUND: 'Refund',
  CC_PAYMENT: 'Card payment',
  REVERSAL: 'Reversal',
  INVESTMENT: 'Investment',
};
export const CHANNELS = ['UPI', 'CARD', 'NEFT', 'IMPS', 'RTGS', 'ATM', 'AUTOPAY', 'OTHER'] as const;
export const STATUS_LABEL: Record<string, string> = { CONFIRMED: 'Confirmed', PENDING: 'Pending', HIDDEN: 'Hidden' };
export const SOURCE_LABEL: Record<string, string> = { SMS: 'SMS only', EMAIL: 'Email only', BOTH: 'SMS + email' };
export const DIRECTION_LABEL: Record<string, string> = { DR: 'Debit', CR: 'Credit' };
/** R-M052-2: where a category came from (HLD §6.6). */
export const CATEGORY_SOURCE_TAG: Record<string, string> = { USER: 'You', RULE: 'Rule', AI: 'AI', NONE: 'none' };

/** Dashboard links (R-M051-5) arrive as route params; only known filter names are taken. */
export function filterFromRoute(params: Record<string, string | string[] | undefined>): TxnFilter {
  const one = (k: string) => {
    const v = params[k];
    return typeof v === 'string' && v !== '' ? v : undefined;
  };
  const f: TxnFilter = {};
  const from = one('from');
  const to = one('to');
  const categoryId = one('categoryId');
  const merchantId = one('merchantId');
  if (categoryId !== undefined) f.categoryId = [categoryId];
  if (merchantId !== undefined) f.merchantId = [merchantId];
  if (from !== undefined) f.from = from;
  if (to !== undefined) f.to = to;
  return f;
}

export interface Chip {
  key: keyof TxnFilter;
  /** For list filters: the one value this chip removes. */
  value?: string;
  label: string;
}

/** Names for ids, so chips read "Food" and not a UUID. */
export interface ChipNames {
  category?: Record<string, string>;
  merchant?: Record<string, string>;
  account?: Record<string, string>;
}

/** R-M052-3: one removable chip per active value. The sort is not a filter, so it has no chip. */
export function chipsFor(f: TxnFilter, names: ChipNames): Chip[] {
  const chips: Chip[] = [];
  const list = (key: keyof TxnFilter, values: string[] | undefined, label: (v: string) => string) =>
    values?.forEach((value) => chips.push({ key, value, label: label(value) }));
  if (f.from) chips.push({ key: 'from', label: `From ${formatIstDate(f.from)}` });
  if (f.to) chips.push({ key: 'to', label: `To ${formatIstDate(f.to)}` });
  if (f.direction) chips.push({ key: 'direction', label: DIRECTION_LABEL[f.direction] ?? f.direction });
  list('kind', f.kind, (v) => KIND_LABEL[v] ?? v);
  list('accountId', f.accountId, (v) => names.account?.[v] ?? 'Account');
  list('categoryId', f.categoryId, (v) => names.category?.[v] ?? 'Category');
  list('merchantId', f.merchantId, (v) => names.merchant?.[v] ?? 'Merchant');
  list('channel', f.channel, (v) => v);
  if (f.minPaise !== undefined) chips.push({ key: 'minPaise', label: `Min ${formatInr(paise(f.minPaise))}` });
  if (f.maxPaise !== undefined) chips.push({ key: 'maxPaise', label: `Max ${formatInr(paise(f.maxPaise))}` });
  if (f.source) chips.push({ key: 'source', label: SOURCE_LABEL[f.source] ?? f.source });
  list('categorySource', f.categorySource, (v) => `Category: ${CATEGORY_SOURCE_TAG[v] ?? v}`);
  list('status', f.status, (v) => STATUS_LABEL[v] ?? v);
  if (f.q) chips.push({ key: 'q', label: `"${f.q}"` });
  return chips;
}

export function removeChip(f: TxnFilter, chip: Chip): TxnFilter {
  const next: Record<string, unknown> = { ...f };
  const current = next[chip.key];
  if (chip.value !== undefined && Array.isArray(current)) {
    const rest = current.filter((v) => v !== chip.value);
    if (rest.length > 0) next[chip.key] = rest;
    else delete next[chip.key];
  } else {
    delete next[chip.key];
  }
  return next as TxnFilter;
}

/** R-M052-2: sections by IST day, in the order the server sent the rows. */
export function groupByDay(items: TransactionItem[]): { day: string; data: TransactionItem[] }[] {
  const sections: { day: string; data: TransactionItem[] }[] = [];
  for (const it of items) {
    const day = it.txnTime == null ? 'unknown' : istDay(it.txnTime);
    const last = sections.at(-1);
    if (last?.day === day) last.data.push(it);
    else sections.push({ day, data: [it] });
  }
  return sections;
}

/** Rows of all pages in order; a row repeated by a later page is shown once. */
export function uniqueRows(pages: { items?: TransactionItem[] }[]): TransactionItem[] {
  const seen = new Set<string>();
  return pages.flatMap((p) => p.items ?? []).filter((it) => it.id == null || (!seen.has(it.id) && (seen.add(it.id), true)));
}

/** AC-M052-3: held out of totals, or has an open question. */
export function needsReview(it: TransactionItem): boolean {
  return it.status === 'PENDING' || it.openReviewCount > 0;
}
