import type { ListTransactionsParams } from '@hishaab/api';

/**
 * The transaction filter, with exactly the backend's parameter names (R-M001-5). Derived from the
 * generated `ListTransactionsParams`, so a renamed or removed backend parameter is a type error.
 * Paging (`cursor`, `limit`) is not part of the filter: the list adds it.
 */
export type TxnFilter = Omit<ListTransactionsParams, 'cursor' | 'limit'>;

type Exact<T, K extends readonly (keyof T)[]> = Exclude<keyof T, K[number]> extends never ? K : never;
const keys = [
  'from', 'to', 'direction', 'kind', 'accountId', 'categoryId', 'merchantId', 'minPaise', 'maxPaise',
  'channel', 'source', 'categorySource', 'q', 'status', 'sort',
] as const;
/** Every filter key; the type fails to compile if this list and the backend's parameters differ. */
export const TXN_FILTER_KEYS: Exact<Required<TxnFilter>, typeof keys> = keys;

/**
 * `{kind:['SPEND','INCOME'], from:'2026-11-01'}` → `kind=SPEND&kind=INCOME&from=2026-11-01`.
 * Multi-values become repeated params; empty strings, empty lists and undefined are left out.
 */
export function toQuery(filter: TxnFilter): string {
  const params = new URLSearchParams();
  for (const [key, value] of Object.entries(filter) as [string, unknown][]) {
    if (value === undefined || value === null || value === '') continue;
    if (Array.isArray(value)) {
      for (const v of value) params.append(key, String(v));
    } else {
      params.append(key, String(value));
    }
  }
  return params.toString();
}
