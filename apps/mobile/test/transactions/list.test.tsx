import { afterEach, describe, expect, it, jest } from '@jest/globals';
import type { ListTransactionsParams, TransactionItem, TransactionPage } from '@hishaab/api';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { fireEvent, render, screen, waitFor } from '@testing-library/react-native';
import { FilterSheetView } from '../../src/features/transactions/FilterSheetView';
import { TransactionsScreen } from '../../src/features/transactions/TransactionsScreen';
import { TxnRow } from '../../src/ui/TxnRow';

function item(n: number, over: Partial<TransactionItem> = {}): TransactionItem {
  return {
    id: `t${n}`,
    amountPaise: 10_000 + n,
    direction: 'DR',
    status: 'CONFIRMED',
    openReviewCount: 0,
    txnTime: '2026-11-03T09:03:00+05:30',
    merchant: { id: `m${n}`, name: `Payee ${n}` },
    account: { id: 'a1', nickname: 'Axis savings' },
    categorySource: 'NONE',
    ...over,
  };
}

// A cold run transforms the list, icon and query modules inside the first tests: give them room.
jest.setTimeout(30_000);

/** Cold first renders (icon font, transforms) can take over the 1 s default wait. */
const SLOW = { timeout: 5000 };
const clients: QueryClient[] = [];
afterEach(() => {
  clients.splice(0).forEach((c) => c.clear()); // no timers left running after the run
});

async function showList(fetchPage: (p: ListTransactionsParams) => Promise<TransactionPage>) {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false, gcTime: Infinity } } });
  clients.push(client);
  await render(
    <QueryClientProvider client={client}>
      <TransactionsScreen initialFilter={{}} fetchPage={fetchPage} onOpen={() => undefined} options={{ categories: [], accounts: [] }} />
    </QueryClientProvider>,
  );
}

describe('transactions list (SPEC-M052)', () => {
  it('AC-M052-1 the end of the list requests the next page with the returned cursor', async () => {
    const fetchPage = jest.fn(async (p: ListTransactionsParams): Promise<TransactionPage> =>
      p.cursor === undefined ? { items: [item(1)], nextCursor: 'c1' } : { items: [item(2)] },
    );
    await showList(fetchPage);
    expect(await screen.findByText('Payee 1', {}, SLOW)).toBeTruthy();
    await fireEvent(screen.getByTestId('txn-list'), 'onEndReached');
    expect(await screen.findByText('Payee 2', {}, SLOW)).toBeTruthy();
    expect(fetchPage.mock.calls[1]?.[0]).toMatchObject({ cursor: 'c1' });
  });

  it('AC-M052-1 changing the sort restarts without a cursor', async () => {
    const fetchPage = jest.fn(async (_p: ListTransactionsParams): Promise<TransactionPage> => ({ items: [item(1)], nextCursor: 'c1' }));
    await showList(fetchPage);
    await screen.findByText('Payee 1', {}, SLOW);
    await fireEvent.press(screen.getByRole('button', { name: /^Sort/ }));
    await fireEvent.press(await screen.findByRole('button', { name: 'Amount: high to low' }));
    await waitFor(() => expect(fetchPage).toHaveBeenLastCalledWith(expect.objectContaining({ sort: 'amount_desc' })), SLOW);
    expect(fetchPage.mock.lastCall?.[0]).not.toHaveProperty('cursor');
  });

  it('a failed page shows the error with Retry, never an empty list', async () => {
    const fetchPage = jest.fn(async (): Promise<TransactionPage> => {
      throw Object.assign(new Error('x'), { code: 'NETWORK' });
    });
    await showList(fetchPage);
    expect(await screen.findByText(/NETWORK/)).toBeTruthy();
    expect(screen.getByRole('button', { name: 'Retry' })).toBeTruthy();
  });

  it('an empty result says so', async () => {
    await showList(jest.fn(async (): Promise<TransactionPage> => ({ items: [] })));
    expect(await screen.findByText(/No transactions match/)).toBeTruthy();
  });

  it('AC-M052-3 a PENDING row shows the needs-review mark; a confirmed one does not', async () => {
    const r = await render(<TxnRow item={item(1, { status: 'PENDING' })} onPress={() => undefined} />);
    expect(screen.getByLabelText('Needs review')).toBeTruthy();
    await r.rerender(<TxnRow item={item(1)} onPress={() => undefined} />);
    expect(screen.queryByLabelText('Needs review')).toBeNull();
  });

  it('R-M052-2 a row shows merchant, amount lockup, account and category with its source tag', async () => {
    await render(<TxnRow item={item(1, { category: { id: 'c', name: 'Food' }, categorySource: 'RULE' })} onPress={() => undefined} />);
    expect(screen.getByText('Payee 1')).toBeTruthy();
    expect(screen.getByLabelText('Debit ₹100.01')).toBeTruthy();
    expect(screen.getByText(/Axis savings/)).toBeTruthy();
    expect(screen.getByText(/Food · Rule/)).toBeTruthy();
  });

  it('a row without a merchant names the kind of payment instead', async () => {
    await render(<TxnRow item={item(1, { merchant: undefined, channel: 'UPI', category: undefined })} onPress={() => undefined} />);
    expect(screen.getByText('UPI payment')).toBeTruthy();
    expect(screen.getByText(/Uncategorised/)).toBeTruthy();
  });
});

describe('filter sheet (R-M052-3)', () => {
  const options = {
    categories: [{ id: 'c-food', name: 'Food', children: [{ id: 'c-cafe', name: 'Cafe', parentId: 'c-food' }] }],
    accounts: [{ id: 'a1', nickname: 'Axis savings' }],
  };

  it('AC-M052-2 picking Food and UPI applies categoryId=[food] and channel=[UPI]', async () => {
    const onApply = jest.fn();
    await render(<FilterSheetView initial={{}} options={options} searchMerchants={async () => []} onApply={onApply} onCancel={() => undefined} />);
    await fireEvent.press(screen.getByRole('checkbox', { name: 'Food' }));
    await fireEvent.press(screen.getByRole('checkbox', { name: 'UPI' }));
    await fireEvent.press(screen.getByRole('button', { name: 'Apply' }));
    expect(onApply).toHaveBeenCalledWith({ categoryId: ['c-food'], channel: ['UPI'] });
  });

  it('covers every backend filter', async () => {
    await render(<FilterSheetView initial={{}} options={options} searchMerchants={async () => []} onApply={() => undefined} onCancel={() => undefined} />);
    for (const section of ['Dates', 'Direction', 'Kind', 'Account', 'Category', 'Merchant', 'Amount', 'Channel', 'Source', 'Category source', 'Status', 'Search']) {
      expect(screen.getByText(section)).toBeTruthy();
    }
    expect(screen.getByRole('checkbox', { name: 'Cafe' })).toBeTruthy(); // subcategories are listed too
    expect(screen.getByRole('checkbox', { name: 'Hidden' })).toBeTruthy(); // R-M052-4
  });

  it('amounts are typed in rupees and sent in paise; a bad amount blocks Apply', async () => {
    const onApply = jest.fn();
    await render(<FilterSheetView initial={{}} options={options} searchMerchants={async () => []} onApply={onApply} onCancel={() => undefined} />);
    await fireEvent.changeText(screen.getByLabelText('Minimum amount'), '1,250.5');
    await fireEvent.press(screen.getByRole('button', { name: 'Apply' }));
    expect(onApply).toHaveBeenLastCalledWith({ minPaise: 125_050 });
    await fireEvent.changeText(screen.getByLabelText('Maximum amount'), '12.345');
    expect(screen.getByRole('button', { name: 'Apply' })).toBeDisabled();
  });

  it('merchants are searched on the server and picked by id', async () => {
    const onApply = jest.fn();
    const search = jest.fn(async (_q: string) => [{ id: 'm-1', name: 'Cafe One', alwaysAsk: false }]);
    await render(<FilterSheetView initial={{}} options={options} searchMerchants={search} onApply={onApply} onCancel={() => undefined} />);
    await fireEvent.changeText(screen.getByLabelText('Search merchants'), 'caf');
    await fireEvent.press(await screen.findByRole('checkbox', { name: 'Cafe One' }));
    await fireEvent.press(screen.getByRole('button', { name: 'Apply' }));
    expect(search).toHaveBeenCalledWith('caf');
    expect(onApply).toHaveBeenLastCalledWith({ merchantId: ['m-1'] });
  });

  it('Clear all keeps only the sort', async () => {
    const onApply = jest.fn();
    await render(
      <FilterSheetView initial={{ channel: ['UPI'], sort: 'amount_asc' }} options={options} searchMerchants={async () => []} onApply={onApply} onCancel={() => undefined} />,
    );
    await fireEvent.press(screen.getByRole('button', { name: 'Clear all' }));
    await fireEvent.press(screen.getByRole('button', { name: 'Apply' }));
    expect(onApply).toHaveBeenLastCalledWith({ sort: 'amount_asc' });
  });
});
