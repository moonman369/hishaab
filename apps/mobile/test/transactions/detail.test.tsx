import { describe, expect, it, jest } from '@jest/globals';
import type { CategoryNode, TransactionDetail } from '@hishaab/api';
import { fireEvent, render, screen } from '@testing-library/react-native';
import type { EditResult, TxnPatch } from '../../src/features/transactions/edit';
import { TransactionDetailView } from '../../src/features/transactions/TransactionDetailView';

/** Synthetic message text (HLD D-25). */
const BODY = 'INR 450.00 debited from A/c no. XX0000 on CAFE ONE 03-11-2026 09:03:00 IST. Not you? SMS BLOCKCARD XX0000 to +910000000000 - Axis Bank';

function detail(over: Partial<TransactionDetail> = {}, txn: Partial<NonNullable<TransactionDetail['transaction']>> = {}): TransactionDetail {
  return {
    transaction: {
      id: 't1',
      amountPaise: 45_000,
      direction: 'DR',
      kind: 'SPEND',
      status: 'CONFIRMED',
      openReviewCount: 0,
      txnTime: '2026-11-03T09:03:00+05:30',
      merchant: { id: 'm1', name: 'Cafe One' },
      account: { id: 'a1', nickname: 'Axis savings' },
      category: { id: 'c-food', name: 'Food' },
      categorySource: 'RULE',
      ...txn,
    },
    note: 'with friends',
    evidence: [{ evidenceId: 'e1', sender: 'AX-AXISBK-S', body: BODY, receivedAt: '2026-11-03T03:34:00Z', source: 'SMS', matchMethod: 'FIRST' }],
    history: [{ action: 'CATEGORY', actor: 'USER', at: '2026-11-04T10:00:00Z' }],
    ...over,
  };
}

const categories: CategoryNode[] = [
  { id: 'c-food', name: 'Food' },
  { id: 'c-travel', name: 'Travel', children: [{ id: 'c-cab', name: 'Cab', parentId: 'c-travel' }] },
];

async function show(d: TransactionDetail, onEdit = jest.fn(async (_p: TxnPatch): Promise<EditResult> => ({ ok: true }))) {
  const handlers = { onEdit, onOpenTransaction: jest.fn() };
  await render(<TransactionDetailView detail={d} categories={categories} {...handlers} />);
  return handlers;
}

describe('transaction detail (SPEC-M053)', () => {
  it('R-M053-1 shows every message in full, the history and the note', async () => {
    await show(detail());
    expect(screen.getByText(BODY)).toBeTruthy();
    expect(screen.getByText(/AX-AXISBK-S/)).toBeTruthy();
    expect(screen.getByText(/Category changed/)).toBeTruthy();
    expect(screen.getByDisplayValue('with friends')).toBeTruthy();
    expect(screen.getByLabelText('Debit ₹450.00')).toBeTruthy();
  });

  it('R-M053-1 the linked transaction and the parent of a part open', async () => {
    const h = await show(detail({ linkedTxn: { id: 't9', amountPaise: 45_000, direction: 'CR', kind: 'REFUND', txnTime: '2026-11-05T10:00:00+05:30' } }, { parentId: 'p1' }));
    await fireEvent.press(screen.getByRole('button', { name: /Linked refund/ }));
    expect(h.onOpenTransaction).toHaveBeenCalledWith('t9');
    await fireEvent.press(screen.getByRole('button', { name: 'Open the whole payment' }));
    expect(h.onOpenTransaction).toHaveBeenCalledWith('p1');
  });

  it('R-M053-1 a split lists its parts', async () => {
    await show(detail({ parts: [{ id: 'p1', amountPaise: 30_000, category: { id: 'c-food', name: 'Food' } }, { id: 'p2', amountPaise: 15_000, note: 'tip' }] }, { status: 'HIDDEN' }));
    expect(screen.getByText(/Split into 2 parts/)).toBeTruthy();
    expect(screen.getByLabelText('Part: ₹300.00, Food')).toBeTruthy();
    expect(screen.getByLabelText('Part: ₹150.00, Uncategorised, tip')).toBeTruthy();
  });

  it('R-M053-2 category: "Always for this merchant" + "Also fix past ones" sends only those fields', async () => {
    const h = await show(detail());
    await fireEvent.press(screen.getByRole('button', { name: 'Change category' }));
    await fireEvent.press(screen.getByRole('radio', { name: 'Cab' }));
    await fireEvent.press(screen.getByRole('radio', { name: 'Always for this merchant' }));
    await fireEvent.press(screen.getByRole('checkbox', { name: 'Also fix past ones' }));
    await fireEvent.press(screen.getByRole('button', { name: 'Save category' }));
    expect(h.onEdit).toHaveBeenCalledWith({ categoryId: 'c-cab', categoryScope: 'ALWAYS', applyPast: true });
  });

  it('R-M053-2 "Just this one" is the default and sends no scope', async () => {
    const h = await show(detail());
    await fireEvent.press(screen.getByRole('button', { name: 'Change category' }));
    await fireEvent.press(screen.getByRole('radio', { name: 'Travel' }));
    await fireEvent.press(screen.getByRole('button', { name: 'Save category' }));
    expect(h.onEdit).toHaveBeenCalledWith({ categoryId: 'c-travel' });
  });

  it('note and hide send one field each', async () => {
    const h = await show(detail());
    await fireEvent.changeText(screen.getByLabelText('Note'), 'dinner');
    await fireEvent.press(screen.getByRole('button', { name: 'Save note' }));
    expect(h.onEdit).toHaveBeenLastCalledWith({ note: 'dinner' });
    await fireEvent.press(screen.getByRole('button', { name: 'Hide this transaction' }));
    expect(h.onEdit).toHaveBeenLastCalledWith({ hidden: true });
  });

  it('R-M053-6 the payment type can be changed here too', async () => {
    const h = await show(detail());
    expect(screen.getByText('Debit (spend)')).toBeTruthy();
    await fireEvent.press(screen.getByRole('button', { name: 'Change payment type' }));
    await fireEvent.press(screen.getByRole('radio', { name: 'Self transfer' }));
    await fireEvent.press(screen.getByRole('button', { name: 'Save' }));
    expect(h.onEdit).toHaveBeenCalledWith({ kind: 'TRANSFER' });
  });

  it('R-M053-5 a conflict says the latest is shown; another error shows its code', async () => {
    await show(detail(), jest.fn(async (): Promise<EditResult> => ({ ok: false, code: 'REVIEW_STALE', conflict: true })));
    await fireEvent.press(screen.getByRole('button', { name: 'Hide this transaction' }));
    expect(await screen.findByText('This changed, here is the latest.')).toBeTruthy();
  });

  it('a failed edit shows its code', async () => {
    await show(detail(), jest.fn(async (): Promise<EditResult> => ({ ok: false, code: 'INTERNAL_ERROR', conflict: false })));
    await fireEvent.press(screen.getByRole('button', { name: 'Hide this transaction' }));
    expect(await screen.findByText(/Not saved: INTERNAL_ERROR/)).toBeTruthy();
  });

  it('a hidden transaction offers to show it again', async () => {
    const h = await show(detail({}, { status: 'HIDDEN' }));
    await fireEvent.press(screen.getByRole('button', { name: 'Show it again' }));
    expect(h.onEdit).toHaveBeenCalledWith({ hidden: false });
  });
});
