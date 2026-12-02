import { describe, expect, it, jest } from '@jest/globals';
import { ApiProblem, paise } from '@hishaab/core';
import { themes } from '@hishaab/tokens';
import { fireEvent, render, screen } from '@testing-library/react-native';
import { Text } from 'react-native';
import { AmountLockup } from '../../src/ui/AmountLockup';
import { QueryState, type QueryLike } from '../../src/ui/QueryState';
import { StatusDot } from '../../src/ui/StatusDot';
import { SyncStatusBar, syncStatusLine } from '../../src/ui/SyncStatusBar';
import { ThemeContext } from '../../src/ui/theme';

function query<T>(over: Partial<QueryLike<T>>): QueryLike<T> {
  return { isPending: false, isError: false, error: null, data: undefined, refetch: jest.fn(async () => undefined), ...over };
}

describe('AmountLockup (R-M050-1: sign and arrow, never colour alone)', () => {
  it('AC-M050-1 a debit renders -₹450.00 with a down arrow', async () => {
    await render(<AmountLockup paise={paise(45_000)} direction="DR" />);
    expect(screen.getByText('-₹450.00')).toBeTruthy();
    expect(screen.getByTestId('amount-arrow-down')).toBeTruthy();
    expect(screen.queryByTestId('amount-arrow-up')).toBeNull();
    expect(screen.getByLabelText('Debit ₹450.00')).toBeTruthy();
  });

  it('AC-M050-1 a credit renders +₹450.00 with an up arrow', async () => {
    await render(<AmountLockup paise={paise(45_000)} direction="CR" />);
    expect(screen.getByText('+₹450.00')).toBeTruthy();
    expect(screen.getByTestId('amount-arrow-up')).toBeTruthy();
    expect(screen.getByLabelText('Credit ₹450.00')).toBeTruthy();
  });

  it('uses Indian grouping and the money colours of the theme', async () => {
    await render(
      <ThemeContext.Provider value={themes.light}>
        <AmountLockup paise={paise(12_345_678)} direction="DR" />
      </ThemeContext.Provider>,
    );
    const text = screen.getByText('-₹1,23,456.78');
    expect(text.props.style).toEqual(expect.arrayContaining([expect.objectContaining({ color: themes.light.money.debit })]));
  });
});

describe('QueryState (R-M050-2: an error never looks like "no data")', () => {
  it('AC-M050-2 a query error renders the error state with a Retry button', async () => {
    const q = query<string[]>({ isError: true, error: new ApiProblem(500, 'INTERNAL_ERROR', null) });
    await render(
      <QueryState query={q} isEmpty={(d) => d.length === 0} empty={<Text>Nothing yet</Text>}>
        {(d) => <Text>{d.join(',')}</Text>}
      </QueryState>,
    );
    expect(screen.getByText(/Couldn't load/)).toBeTruthy();
    expect(screen.getByText(/INTERNAL_ERROR/)).toBeTruthy();
    expect(screen.queryByText('Nothing yet')).toBeNull();
    await fireEvent.press(screen.getByRole('button', { name: 'Retry' }));
    expect(q.refetch).toHaveBeenCalledTimes(1);
  });

  it('shows loading, then empty, then data', async () => {
    const view = (q: QueryLike<string[]>) => (
      <QueryState query={q} isEmpty={(d) => d.length === 0} empty={<Text>Nothing yet</Text>}>
        {(d) => <Text>{d.join(',')}</Text>}
      </QueryState>
    );
    const r = await render(view(query({ isPending: true })));
    expect(screen.getByTestId('query-loading')).toBeTruthy();
    await r.rerender(view(query({ data: [] })));
    expect(screen.getByText('Nothing yet')).toBeTruthy();
    await r.rerender(view(query({ data: ['a', 'b'] })));
    expect(screen.getByText('a,b')).toBeTruthy();
  });
});

describe('StatusDot', () => {
  it('always carries a text label, not only a colour', async () => {
    await render(<StatusDot tone="error" label="Sync failed" />);
    expect(screen.getByText('Sync failed')).toBeTruthy();
  });
});

describe('SyncStatusBar (HLD §6.6: always show freshness; errors are loud)', () => {
  const HOUR = 3_600_000;
  const base = {
    state: 'IDLE' as const,
    lastRunAtMs: 0,
    lastSuccessAtMs: 0,
    nextRunAtMs: null,
    lastError: null,
    lastRun: null,
    filterVersion: 1,
  };
  const perms = { sms: 'granted' as const, notifications: 'granted' as const, batteryExempt: true };

  it('healthy: how long ago it synced', () => {
    expect(syncStatusLine({ ...base, lastSuccessAtMs: 0 }, perms, 6 * HOUR)).toEqual({ tone: 'ok', label: 'Synced 6 h ago' });
  });

  it('a problem shows the banner title and code', () => {
    expect(syncStatusLine({ ...base, state: 'FAILED', lastError: { code: 'HTTP_500', at: 0 } }, perms, HOUR)).toEqual({
      tone: 'error',
      label: 'Sync failed · HTTP_500',
    });
    expect(syncStatusLine({ ...base }, { ...perms, sms: 'denied' }, HOUR).label).toMatch(/SMS_PERMISSION_MISSING/);
  });

  it('running and unknown are not errors', () => {
    expect(syncStatusLine({ ...base, state: 'RUNNING' }, perms, HOUR).tone).toBe('warn');
    expect(syncStatusLine(null, null, HOUR).tone).toBe('neutral');
  });

  it('is a button leading to Sync home', async () => {
    const onPress = jest.fn();
    await render(<SyncStatusBar status={{ ...base }} perms={perms} nowMs={HOUR} onPress={onPress} />);
    await fireEvent.press(screen.getByRole('button', { name: /Sync status: Synced/ }));
    expect(onPress).toHaveBeenCalled();
  });
});
