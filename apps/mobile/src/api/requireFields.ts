import type { BalancesSummary, Summary } from '@hishaab/api';
import { ApiProblem } from '@hishaab/core';

/**
 * Checks that the money fields a screen shows really arrived as whole numbers. The generated types say they are
 * required, but a server older than the app (not restarted after an update) can still leave one out. Missing
 * money must never show as ₹0 or crash the screen (H-4): it becomes a `BAD_RESPONSE` error the screen shows with
 * Retry, naming the field (2026-12-04, found when `inflowPaise` was added).
 */
function requireWholeNumbers<T extends object>(value: T, fields: readonly (keyof T & string)[], what: string): T {
  const missing = fields.filter((f) => !Number.isSafeInteger((value as Record<string, unknown>)[f]));
  if (missing.length > 0) {
    throw new ApiProblem(200, 'BAD_RESPONSE', `${what} is missing ${missing.join(', ')}; is the server up to date?`);
  }
  return value;
}

const SUMMARY_FIELDS = ['spentPaise', 'receivedPaise', 'inflowPaise', 'refundsPaise', 'investedPaise', 'pendingPaise', 'pendingCount', 'openReviewCount'] as const;

export const checkSummary = (s: Summary): Summary => requireWholeNumbers(s, SUMMARY_FIELDS, 'summary');

export const checkBalances = (b: BalancesSummary): BalancesSummary => requireWholeNumbers(b, ['totalPaise', 'accountsWithoutBalance'] as const, 'balances');
