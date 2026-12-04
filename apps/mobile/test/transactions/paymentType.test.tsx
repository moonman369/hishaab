import { afterEach, describe, expect, it, jest } from '@jest/globals';
import type { TransactionItem, TransactionPage } from '@hishaab/api';
import { themes } from '@hishaab/tokens';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { act, fireEvent, render, screen, waitFor } from '@testing-library/react-native';
import { TransactionsScreen } from '../../src/features/transactions/TransactionsScreen';
import { kindTag, PaymentTypeSheet, paymentTypeOptions } from '../../src/features/transactions/paymentType';
import { TxnRow } from '../../src/ui/TxnRow';

const SLOW = { timeout: 5000 };
const clients: QueryClient[] = [];
afterEach(() => {
  clients.splice(0).forEach((c) => c.clear());
});

async function showList(setKind: (id: string, kind: string) => Promise<void>) {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false, gcTime: Infinity } } });
  clients.push(client);
  await render(
    <QueryClientProvider client={client}>
      <TransactionsScreen initialFilter={{}} fetchPage={async (): Promise<TransactionPage> => ({ items: [item()] })} options={{ categories: [], accounts: [] }} setKind={setKind} />
    </QueryClientProvider>,
  );
}

function item(over: Partial<TransactionItem> = {}): TransactionItem {
  return {
    id: 't1',
    amountPaise: 2_000_000,
    direction: 'DR',
    kind: 'SPEND',
    status: 'CONFIRMED',
    openReviewCount: 0,
    txnTime: '2026-12-01T01:16:00+05:30',
    merchant: { id: 'm1', name: 'Own name' },
    account: { id: 'a1', nickname: 'Axis savings' },
    category: { id: 'c1', name: 'Family' },
    categorySource: 'USER',
    ...over,
  };
}

describe('payment type: debit / credit / self transfer (Ayan, 2026-12-04)', () => {
  it('a debit can be spend or a self transfer; a credit can be income or a self transfer', () => {
    expect(paymentTypeOptions('DR')).toEqual([
      { kind: 'SPEND', label: 'Debit (spend)' },
      { kind: 'TRANSFER', label: 'Self transfer' },
    ]);
    expect(paymentTypeOptions('CR')).toEqual([
      { kind: 'INCOME', label: 'Credit (income)' },
      { kind: 'TRANSFER', label: 'Self transfer' },
    ]);
  });

  it('marking an own-account debit as a self transfer sends kind=TRANSFER only (the category is untouched)', async () => {
    const setKind = jest.fn(async (_id: string, _kind: string) => undefined);
    const onDone = jest.fn();
    await render(<PaymentTypeSheet item={item()} setKind={setKind} onDone={onDone} onCancel={() => undefined} />);
    expect(screen.getByRole('radio', { name: 'Debit (spend)' }).props.accessibilityState).toMatchObject({ checked: true });
    expect(screen.queryByRole('radio', { name: 'Credit (income)' })).toBeNull();
    await fireEvent.press(screen.getByRole('radio', { name: 'Self transfer' }));
    await fireEvent.press(screen.getByRole('button', { name: 'Save' }));
    expect(setKind).toHaveBeenCalledWith('t1', 'TRANSFER');
    expect(onDone).toHaveBeenCalled();
    expect(screen.getByText(/category stays/i)).toBeTruthy();
  });

  it('Save is disabled until the type changes; a failure shows its code and keeps the sheet open', async () => {
    const setKind = jest.fn(async (_id: string, _kind: string) => {
      throw Object.assign(new Error('x'), { code: 'VALIDATION_FAILED' });
    });
    const onDone = jest.fn();
    await render(<PaymentTypeSheet item={item()} setKind={setKind} onDone={onDone} onCancel={() => undefined} />);
    expect(screen.getByRole('button', { name: 'Save' })).toBeDisabled();
    await fireEvent.press(screen.getByRole('radio', { name: 'Self transfer' }));
    await fireEvent.press(screen.getByRole('button', { name: 'Save' }));
    expect(await screen.findByText(/VALIDATION_FAILED/)).toBeTruthy();
    expect(onDone).not.toHaveBeenCalled();
  });

  it('another kind (e.g. card bill payment) is shown as current and can be changed to one of the three', async () => {
    await render(<PaymentTypeSheet item={item({ kind: 'CC_PAYMENT' })} setKind={async () => undefined} onDone={() => undefined} onCancel={() => undefined} />);
    expect(screen.getByText(/Now: Card payment/)).toBeTruthy();
    expect(screen.getByRole('button', { name: 'Save' })).toBeDisabled();
  });

  it('rows show the type when it is not plain spend or income', async () => {
    expect(kindTag(item({ kind: 'TRANSFER' }))).toBe('Self transfer');
    expect(kindTag(item({ kind: 'SPEND' }))).toBeNull();
    expect(kindTag(item({ kind: 'INCOME', direction: 'CR' }))).toBeNull();
    expect(kindTag(item({ kind: 'CC_PAYMENT' }))).toBe('Card payment');
    await render(<TxnRow item={item({ kind: 'TRANSFER' })} />);
    expect(screen.getByText(/Self transfer/)).toBeTruthy();
  });

  it('a long press on a row offers the payment type', async () => {
    const onLongPress = jest.fn();
    await render(<TxnRow item={item()} onLongPress={onLongPress} />);
    await fireEvent(screen.getByTestId('txn-row-t1'), 'onLongPress');
    expect(onLongPress).toHaveBeenCalled();
  });
});

describe('the change shows on the row at once (Ayan, 2026-12-04)', () => {
  it('a self transfer row has a visible badge and a neutral amount colour', async () => {
    await render(<TxnRow item={item({ kind: 'TRANSFER' })} />);
    expect(screen.getByLabelText('Type: Self transfer')).toBeTruthy();
    expect(screen.getByTestId('amount-text').props.style).toEqual(
      expect.arrayContaining([expect.objectContaining({ color: themes.dark.text.soft })]),
    );
  });

  it('saving updates the row before the server answers, then confirms with Undo', async () => {
    let finish: () => void = () => undefined;
    const setKind = jest.fn((_id: string, _kind: string) => new Promise<void>((resolve) => (finish = resolve)));
    await showList(setKind);
    await fireEvent(await screen.findByTestId('txn-row-t1', {}, SLOW), 'onLongPress');
    await fireEvent.press(screen.getByRole('radio', { name: 'Self transfer' }));
    await fireEvent.press(screen.getByRole('button', { name: 'Save' }));
    expect(await screen.findByLabelText('Type: Self transfer')).toBeTruthy(); // optimistic, server still busy
    await act(async () => finish());
    expect(await screen.findByText('Marked as Self transfer')).toBeTruthy();

    setKind.mockImplementation(async () => undefined);
    await fireEvent.press(screen.getByRole('button', { name: 'Undo' }));
    expect(setKind).toHaveBeenLastCalledWith('t1', 'SPEND');
    await waitFor(() => expect(screen.queryByLabelText('Type: Self transfer')).toBeNull());
  });

  it('a refused change puts the row back and keeps the sheet open with the code', async () => {
    const setKind = jest.fn(async (_id: string, _kind: string) => {
      throw Object.assign(new Error('x'), { code: 'INTERNAL_ERROR' });
    });
    await showList(setKind);
    await fireEvent(await screen.findByTestId('txn-row-t1', {}, SLOW), 'onLongPress');
    await fireEvent.press(screen.getByRole('radio', { name: 'Self transfer' }));
    await fireEvent.press(screen.getByRole('button', { name: 'Save' }));
    expect(await screen.findByText(/INTERNAL_ERROR/)).toBeTruthy();
    expect(screen.queryByLabelText('Type: Self transfer')).toBeNull();
  });
});
