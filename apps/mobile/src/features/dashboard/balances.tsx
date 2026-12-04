import type { BalancesAccountBalance, BalancesSummary } from '@hishaab/api';
import { formatInr, formatIst, paise, parseInrInput } from '@hishaab/core';
import { font, radius, size, space } from '@hishaab/tokens';
import { useState } from 'react';
import { Pressable, StyleSheet, TextInput, View } from 'react-native';
import { errorCode } from '../../auth/signInErrors';
import { AppText } from '../../ui/AppText';
import { Card } from '../../ui/Card';
import { PillButton } from '../../ui/PillButton';
import { useTheme } from '../../ui/theme';

const IST_OFFSET_MS = 330 * 60_000;
const DATE = /^(\d{4})-(\d{2})-(\d{2})$/;

/**
 * The time a balance you type is "as of" (Ayan, 2026-12-04): no date = now (the server uses its clock); a date =
 * the end of that IST day, but never later than now. Returns null for a date that does not exist.
 */
export function asOfFor(date: string, nowMs: number): string | undefined | null {
  const d = date.trim();
  if (d === '') return undefined;
  const m = DATE.exec(d);
  if (m === null) return null;
  const [y, mo, day] = [Number(m[1]), Number(m[2]), Number(m[3])];
  const utcMidnight = Date.UTC(y, mo - 1, day);
  const check = new Date(utcMidnight);
  if (check.getUTCFullYear() !== y || check.getUTCMonth() !== mo - 1 || check.getUTCDate() !== day) return null;
  const endOfIstDay = utcMidnight + 86_400_000 - 1000 - IST_OFFSET_MS;
  return new Date(Math.min(endOfIstDay, nowMs)).toISOString();
}

const SOURCE_TEXT: Record<string, string> = { USER: 'set by you', SMS: 'from bank SMS' };

/**
 * Current balance (Ayan, 2026-12-04): the server's total and each savings account's balance (the newest known
 * balance plus the flows after it). Every number is the server's; nothing is added up here (H-4).
 */
export function BalanceCard({ balances, onSet }: { balances: BalancesSummary; onSet: (a: BalancesAccountBalance) => void }) {
  const t = useTheme();
  const accounts = balances.accounts ?? [];
  const total = formatInr(paise(balances.totalPaise));
  return (
    <Card>
      <View accessible accessibilityLabel={`Total balance: ${total}`}>
        <AppText variant="caption" tone="muted">
          Current balance
        </AppText>
        <AppText style={styles.total}>{total}</AppText>
      </View>
      {balances.accountsWithoutBalance > 0 && (
        <AppText variant="caption" tone="soft">
          {balances.accountsWithoutBalance === 1
            ? '1 account without a balance is not in the total.'
            : `${balances.accountsWithoutBalance} accounts without a balance are not in the total.`}
        </AppText>
      )}
      {accounts.length === 0 && <AppText tone="soft">No savings accounts yet.</AppText>}
      {accounts.map((a, i) => {
        const name = a.nickname ?? 'Account';
        const known = a.amountPaise != null;
        const amount = known ? formatInr(paise(a.amountPaise as number)) : null;
        return (
          <View key={a.accountId ?? `acct-${i}`} style={[styles.row, { borderTopColor: t.border }]}>
            <View style={styles.rowText} accessible accessibilityLabel={known ? `${name}: ${amount}` : `${name}: no balance yet`}>
              <AppText>{name}</AppText>
              {known ? (
                <AppText variant="caption" tone="muted">
                  {`as of ${a.asOf == null ? '—' : formatIst(a.asOf)} · ${a.anchorSource == null ? '' : (SOURCE_TEXT[a.anchorSource] ?? a.anchorSource)}`}
                </AppText>
              ) : (
                <AppText variant="caption" tone="muted">
                  No balance yet
                </AppText>
              )}
            </View>
            {known && <AppText style={styles.amount}>{amount}</AppText>}
            <Pressable accessibilityRole="button" accessibilityLabel={`Set balance for ${name}`} hitSlop={8} onPress={() => onSet(a)}>
              <AppText style={{ color: t.accent.gold }}>Set</AppText>
            </Pressable>
          </View>
        );
      })}
    </Card>
  );
}

/** Type the balance you see in your bank app; it becomes the starting point when it is the newest one known. */
export function SetBalanceSheet({
  account,
  nowMs,
  onSave,
  onClear,
  onClose,
}: {
  account: BalancesAccountBalance;
  nowMs: number;
  onSave: (accountId: string, amountPaise: number, asOf: string | undefined) => Promise<void>;
  onClear: (accountId: string) => Promise<void>;
  onClose: () => void;
}) {
  const t = useTheme();
  const [amount, setAmount] = useState('');
  const [date, setDate] = useState('');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const parsed = amount.trim() === '' ? null : parseInrInput(amount);
  const asOf = asOfFor(date, nowMs);
  const canSave = parsed?.ok === true && asOf !== null && !busy && account.accountId != null;

  const run = async (action: () => Promise<void>) => {
    setBusy(true);
    setError(null);
    try {
      await action();
      onClose();
    } catch (e) {
      setError(errorCode(e));
    } finally {
      setBusy(false);
    }
  };

  const inputStyle = [styles.input, { borderColor: t.text.muted, color: t.text.primary }];
  return (
    <View style={[styles.sheet, { backgroundColor: t.bg.page }]}>
      <AppText variant="title">{`Balance of ${account.nickname ?? 'this account'}`}</AppText>
      <AppText tone="soft">
        Type the balance your bank app shows. Hishaab adds the payments after it. A newer balance printed in an SMS replaces it.
      </AppText>
      <TextInput accessibilityLabel="Balance amount" placeholder="₹ amount" placeholderTextColor={t.text.muted} keyboardType="decimal-pad" value={amount} onChangeText={setAmount} style={inputStyle} />
      <TextInput accessibilityLabel="Balance date" placeholder="Date (yyyy-mm-dd), empty = now" placeholderTextColor={t.text.muted} value={date} onChangeText={setDate} style={inputStyle} />
      {parsed !== null && !parsed.ok && <AppText style={{ color: t.status.error }}>Amounts look like 12,345 or 12,345.50.</AppText>}
      {asOf === null && <AppText style={{ color: t.status.error }}>Dates look like 2026-12-01.</AppText>}
      {error !== null && <AppText style={{ color: t.status.error }}>Not saved: {error}</AppText>}
      <View style={styles.buttons}>
        {account.anchorSource === 'USER' && account.accountId != null && (
          <PillButton label="Remove my balance" kind="secondary" disabled={busy} onPress={() => void run(() => onClear(account.accountId as string))} />
        )}
        <PillButton label="Cancel" kind="secondary" onPress={onClose} />
        <PillButton
          label="Save"
          disabled={!canSave}
          onPress={() => {
            if (parsed?.ok === true && asOf !== null) void run(() => onSave(account.accountId as string, parsed.paise, asOf));
          }}
        />
      </View>
    </View>
  );
}

const styles = StyleSheet.create({
  total: { fontFamily: font.boldItalic, fontSize: size.amount },
  row: { flexDirection: 'row', alignItems: 'center', gap: space.m, paddingTop: space.m, borderTopWidth: StyleSheet.hairlineWidth },
  rowText: { flex: 1, gap: 2 },
  amount: { fontFamily: font.semibold },
  sheet: { padding: space.xl, gap: space.m, borderTopLeftRadius: radius.card, borderTopRightRadius: radius.card },
  input: { borderWidth: 1, borderRadius: radius.control, padding: space.m },
  buttons: { flexDirection: 'row', justifyContent: 'flex-end', flexWrap: 'wrap', gap: space.s },
});
