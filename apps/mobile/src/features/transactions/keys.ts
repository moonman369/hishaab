import type { TxnFilter } from '@hishaab/core';

/** Query keys for transactions (SPEC §2.4: one factory per resource). Edits in SPEC-M053 invalidate `all`. */
export const txnKeys = {
  all: ['transactions'] as const,
  list: (filter: TxnFilter) => ['transactions', 'list', filter] as const,
  detail: (id: string) => ['transactions', 'detail', id] as const,
};
