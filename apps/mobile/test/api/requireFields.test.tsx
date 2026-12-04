import { describe, expect, it } from '@jest/globals';
import type { Summary } from '@hishaab/api';
import { ApiProblem } from '@hishaab/core';
import { QueryClient, QueryClientProvider, useQuery } from '@tanstack/react-query';
import { render, screen } from '@testing-library/react-native';
import { Text } from 'react-native';
import { checkBalances, checkSummary } from '../../src/api/requireFields';
import { QueryState } from '../../src/ui/QueryState';

const good = {
  spentPaise: 1,
  receivedPaise: 2,
  inflowPaise: 3,
  refundsPaise: 0,
  investedPaise: 0,
  pendingPaise: 0,
  pendingCount: 0,
  openReviewCount: 0,
} as Summary;

describe('responses missing a required money field fail loudly, never as ₹0 or a crash (H-4)', () => {
  it('a complete summary passes through unchanged', () => {
    expect(checkSummary(good)).toBe(good);
  });

  it('an older server without inflowPaise is a BAD_RESPONSE error naming the field', () => {
    const old = { ...good } as Partial<Summary>;
    delete old.inflowPaise;
    let error: unknown;
    try {
      checkSummary(old as Summary);
    } catch (e) {
      error = e;
    }
    expect(error).toBeInstanceOf(ApiProblem);
    expect((error as ApiProblem).code).toBe('BAD_RESPONSE');
    expect((error as ApiProblem).detail).toContain('inflowPaise');
  });

  it('null or a fraction is not a whole number of paise either', () => {
    expect(() => checkSummary({ ...good, spentPaise: null } as unknown as Summary)).toThrow(ApiProblem);
    expect(() => checkSummary({ ...good, spentPaise: 1.5 })).toThrow(ApiProblem);
  });

  it('balances need their total and count', () => {
    expect(() => checkBalances({ accounts: [] } as never)).toThrow(ApiProblem);
    expect(checkBalances({ totalPaise: 0, accountsWithoutBalance: 0, accounts: [] })).toEqual({ totalPaise: 0, accountsWithoutBalance: 0, accounts: [] });
  });
});

describe('wired as a query select, a bad response is an error state, not a crash', () => {
  it('QueryState shows BAD_RESPONSE with Retry', async () => {
    const old = { ...good } as Partial<Summary>;
    delete old.inflowPaise;
    const client = new QueryClient({ defaultOptions: { queries: { retry: false, gcTime: Infinity } } });
    function Screen() {
      const q = useQuery({ queryKey: ['summary-test'], queryFn: async () => old as Summary, select: checkSummary });
      return <QueryState query={q}>{(s) => <Text>{s.inflowPaise}</Text>}</QueryState>;
    }
    await render(
      <QueryClientProvider client={client}>
        <Screen />
      </QueryClientProvider>,
    );
    expect(await screen.findByText(/BAD_RESPONSE/)).toBeTruthy();
    expect(screen.getByRole('button', { name: 'Retry' })).toBeTruthy();
    client.clear();
  });
});
