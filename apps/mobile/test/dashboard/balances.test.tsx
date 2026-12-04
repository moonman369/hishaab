import { describe, expect, it, jest } from '@jest/globals';
import type { BalancesSummary } from '@hishaab/api';
import { fireEvent, render, screen } from '@testing-library/react-native';
import { asOfFor, BalanceCard, SetBalanceSheet } from '../../src/features/dashboard/balances';

const NOW = Date.parse('2026-12-04T12:00:00Z');

/** Synthetic values. The total is deliberately not the sum of the rows: the app shows the server's number. */
const summary: BalancesSummary = {
  totalPaise: 1_234_500,
  accountsWithoutBalance: 1,
  accounts: [
    { accountId: 'a1', nickname: 'Axis savings', amountPaise: 1_000_000, asOf: '2026-12-03T10:00:00Z', anchorSource: 'USER', anchorPaise: 900_000, anchorAt: '2026-12-01T10:00:00Z' },
    { accountId: 'a2', nickname: 'SBI savings', amountPaise: 234_500, asOf: '2026-12-02T10:00:00Z', anchorSource: 'SMS', anchorPaise: 234_500, anchorAt: '2026-12-02T10:00:00Z' },
    JSON.parse('{"accountId":"a3","nickname":"Other savings","amountPaise":null,"asOf":null,"anchorSource":null}'),
  ],
};

describe('current balance (Ayan, 2026-12-04)', () => {
  it('the total is the server total; each account shows its balance and where it started from', async () => {
    await render(<BalanceCard balances={summary} onSet={() => undefined} />);
    expect(screen.getByLabelText('Total balance: ₹12,345.00')).toBeTruthy();
    expect(screen.getByLabelText('Axis savings: ₹10,000.00')).toBeTruthy();
    expect(screen.getByText(/set by you/)).toBeTruthy();
    expect(screen.getByText(/from bank SMS/)).toBeTruthy();
    expect(screen.getByText('No balance yet')).toBeTruthy();
    expect(screen.getByText(/1 account without a balance is not in the total/)).toBeTruthy();
  });

  it('every account offers Set balance', async () => {
    const onSet = jest.fn();
    await render(<BalanceCard balances={summary} onSet={onSet} />);
    await fireEvent.press(screen.getByRole('button', { name: 'Set balance for Other savings' }));
    expect(onSet).toHaveBeenCalledWith(expect.objectContaining({ accountId: 'a3' }));
  });

  it('a date means the end of that IST day, never later than now; no date = now (server time)', () => {
    expect(asOfFor('', NOW)).toBeUndefined();
    expect(asOfFor('2026-12-01', NOW)).toBe('2026-12-01T18:29:59.000Z');
    expect(asOfFor('2026-12-04', NOW)).toBe(new Date(NOW).toISOString());
    expect(asOfFor('2026-13-01', NOW)).toBeNull();
    expect(asOfFor('2026-12-09', NOW)).toBe(new Date(NOW).toISOString());
  });

  it('the sheet sends paise and the date; a bad amount blocks Save; Remove is offered for a balance you set', async () => {
    const onSave = jest.fn(async (_id: string, _paise: number, _asOf: string | undefined) => undefined);
    const onClear = jest.fn(async (_id: string) => undefined);
    const account = summary.accounts![0]!;
    await render(<SetBalanceSheet account={account} nowMs={NOW} onSave={onSave} onClear={onClear} onClose={() => undefined} />);
    await fireEvent.changeText(screen.getByLabelText('Balance amount'), '12,345.5');
    await fireEvent.changeText(screen.getByLabelText('Balance date'), '2026-12-01');
    await fireEvent.press(screen.getByRole('button', { name: 'Save' }));
    expect(onSave).toHaveBeenCalledWith('a1', 1_234_550, '2026-12-01T18:29:59.000Z');

    await fireEvent.changeText(screen.getByLabelText('Balance amount'), '12.345');
    expect(screen.getByRole('button', { name: 'Save' })).toBeDisabled();

    await fireEvent.press(screen.getByRole('button', { name: 'Remove my balance' }));
    expect(onClear).toHaveBeenCalledWith('a1');
  });

  it('no Remove for a balance that came from an SMS', async () => {
    await render(<SetBalanceSheet account={summary.accounts![1]!} nowMs={NOW} onSave={async () => undefined} onClear={async () => undefined} onClose={() => undefined} />);
    expect(screen.queryByRole('button', { name: 'Remove my balance' })).toBeNull();
  });
});
