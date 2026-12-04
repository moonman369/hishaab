import { describe, expect, it, jest } from '@jest/globals';
import type { Summary } from '@hishaab/api';
import { fireEvent, render, screen } from '@testing-library/react-native';
import { DashboardView, freshnessLine, monthLabel, monthParams } from '../../src/features/dashboard/DashboardView';

const NOW = Date.parse('2026-12-02T12:00:00Z');
const HOUR = 3_600_000;

/** Synthetic summary (no real values). Groups deliberately do not add up to anything shown: no client sums. */
function summary(over: Partial<Summary> = {}): Summary {
  return {
    from: '2026-12-01',
    to: '2026-12-31',
    spentPaise: 1_234_567,
    receivedPaise: 5_000_000,
    inflowPaise: 5_123_456,
    refundsPaise: 45_000,
    investedPaise: 300_000,
    pendingPaise: 0,
    pendingCount: 0,
    openReviewCount: 3,
    lastSyncAt: new Date(NOW - 6 * HOUR).toISOString(),
    lastScanAt: new Date(NOW - 5 * HOUR).toISOString(),
    sourceMode: 'SMS_ONLY',
    mail: { status: 'DISCONNECTED' },
    groups: [
      { key: 'c-food', label: 'Food', spentPaise: 700_000, count: 12 },
      { key: 'c-travel', label: 'Travel', spentPaise: 400_000, count: 3 },
    ],
    ...over,
  };
}

const merchants: Summary = summary({
  groups: [
    { key: 'm-1', label: 'Cafe One', spentPaise: 90_000, count: 4 },
    { key: 'm-2', label: 'Grocer Two', spentPaise: 80_000, count: 2 },
  ],
});

async function show(s: Summary, over: Partial<Parameters<typeof DashboardView>[0]> = {}) {
  const props = {
    summary: s,
    merchants,
    nowMs: NOW,
    month: 'December 2026',
    canGoForward: false,
    onPrevMonth: jest.fn(),
    onNextMonth: jest.fn(),
    onOpenCategory: jest.fn(),
    onOpenMerchant: jest.fn(),
    onOpenReview: jest.fn(),
    ...over,
  };
  await render(<DashboardView {...props} />);
  return props;
}

describe('dashboard (SPEC-M051)', () => {
  it('AC-M051-1 the shown totals are exactly the summary fields (no client sums)', async () => {
    await show(summary());
    expect(screen.getByLabelText('Spent: ₹12,345.67')).toBeTruthy();
    expect(screen.getByLabelText('Received: ₹50,000.00')).toBeTruthy();
    expect(screen.getByLabelText('Inflow: ₹51,234.56')).toBeTruthy(); // every credit except self transfers (2026-12-04)
    expect(screen.getByLabelText('Refunds: ₹450.00')).toBeTruthy();
    expect(screen.getByLabelText('Invested: ₹3,000.00')).toBeTruthy();
    // groups show their own amounts; nothing adds them up
    expect(screen.getByLabelText('Food: ₹7,000.00, 12 transactions')).toBeTruthy();
    expect(screen.getByLabelText('Travel: ₹4,000.00, 3 transactions')).toBeTruthy();
    expect(screen.queryByText('₹11,000.00')).toBeNull();
  });

  it('AC-M051-2 with lastScanAt null the bar says "Server scan: never"', async () => {
    await show(summary({ lastScanAt: undefined }));
    expect(screen.getByText(/Server scan: never/)).toBeTruthy();
  });

  it('AC-M051-2 a JSON null (what the server really sends) also reads "never"', async () => {
    const fromServer = JSON.parse(JSON.stringify({ ...summary(), lastScanAt: null, lastSyncAt: null, sourceMode: null })) as Summary;
    expect(freshnessLine(fromServer, NOW)).toBe('Phone synced: never · Server scan: never · 3 need review · mode unknown');
  });

  it('a group with a null key (no category) is shown but cannot be opened', async () => {
    const groups = JSON.parse(JSON.stringify([{ key: null, label: null, spentPaise: 5_000, count: 1 }])) as Summary['groups'];
    const p = await show(summary({ groups }));
    await fireEvent.press(screen.getByLabelText('Uncategorised: ₹50.00, 1 transactions'));
    expect(p.onOpenCategory).not.toHaveBeenCalled();
  });

  it('R-M051-2 the freshness line names phone sync, server scan, review count and mode', () => {
    expect(freshnessLine(summary(), NOW)).toBe('Phone synced 6 h ago · Server scan 5 h ago · 3 need review · SMS only');
    expect(freshnessLine(summary({ lastSyncAt: undefined, lastScanAt: undefined, openReviewCount: 0, sourceMode: 'SMS_AND_EMAIL' }), NOW)).toBe(
      'Phone synced: never · Server scan: never · Nothing to review · SMS + email',
    );
  });

  it('AC-M051-3 pending is shown next to the totals: "₹1,240.00 pending review (2)"', async () => {
    await show(summary({ pendingCount: 2, pendingPaise: 124_000 }));
    expect(screen.getByText('₹1,240.00 pending review (2)')).toBeTruthy();
  });

  it('R-M051-3 no pending line when nothing is pending', async () => {
    await show(summary());
    expect(screen.queryByText(/pending review/)).toBeNull();
  });

  it('R-M051-4 negative spend (refund-heavy month) is shown as negative', async () => {
    await show(summary({ spentPaise: -20_000, groups: [] }));
    expect(screen.getByLabelText('Spent: -₹200.00')).toBeTruthy();
  });

  it('R-M051-5 tapping a category or merchant opens Transactions with that filter', async () => {
    const p = await show(summary());
    await fireEvent.press(screen.getByLabelText('Food: ₹7,000.00, 12 transactions'));
    expect(p.onOpenCategory).toHaveBeenCalledWith('c-food');
    await fireEvent.press(screen.getByLabelText('Cafe One: ₹900.00, 4 transactions'));
    expect(p.onOpenMerchant).toHaveBeenCalledWith('m-1');
  });

  it('R-M051-6 month switcher: previous always, next only before the current month', async () => {
    const p = await show(summary());
    await fireEvent.press(screen.getByRole('button', { name: 'Previous month' }));
    expect(p.onPrevMonth).toHaveBeenCalled();
    expect(screen.getByRole('button', { name: 'Next month' })).toBeDisabled();
    expect(screen.getByText('December 2026')).toBeTruthy();
  });

  it('R-M051-6 month params come from the IST calendar month, offset by the switcher', () => {
    expect(monthParams(0, NOW)).toEqual({ from: '2026-12-01', to: '2026-12-31' });
    expect(monthParams(-1, NOW)).toEqual({ from: '2026-11-01', to: '2026-11-30' });
    expect(monthParams(-12, NOW)).toEqual({ from: '2025-12-01', to: '2025-12-31' });
    expect(monthLabel('2026-11-01')).toBe('November 2026');
  });

  it('an empty month says so instead of showing empty bars', async () => {
    await show(summary({ spentPaise: 0, groups: [] }), { merchants: summary({ groups: [] }) });
    expect(screen.getByText(/No spending this month/)).toBeTruthy();
  });

  it('the review count opens Review', async () => {
    const p = await show(summary());
    await fireEvent.press(screen.getByRole('button', { name: /3 need review/ }));
    expect(p.onOpenReview).toHaveBeenCalled();
  });
});
