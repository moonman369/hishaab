import type { TransactionItem } from '@hishaab/api';
import { formatInr, paise } from '@hishaab/core';
import { radius, space } from '@hishaab/tokens';
import { useState } from 'react';
import { Pressable, StyleSheet, View } from 'react-native';
import { errorCode } from '../../auth/signInErrors';
import { AppText } from '../../ui/AppText';
import { PillButton } from '../../ui/PillButton';
import { useTheme } from '../../ui/theme';
import { KIND_LABEL } from './filters';

/**
 * Payment type (Ayan, 2026-12-04): how a payment counts, from its direction. It is the transaction's `kind`, not its
 * category. The summary counts spend only as DR + SPEND and income only as CR + INCOME, so a debit can be spend or a
 * self transfer, and a credit can be income or a self transfer; anything else would drop it from every total.
 */
export function paymentTypeOptions(direction: 'DR' | 'CR'): { kind: string; label: string }[] {
  return direction === 'DR'
    ? [
        { kind: 'SPEND', label: 'Debit (spend)' },
        { kind: 'TRANSFER', label: 'Self transfer' },
      ]
    : [
        { kind: 'INCOME', label: 'Credit (income)' },
        { kind: 'TRANSFER', label: 'Self transfer' },
      ];
}

/** A short tag for list rows when the type is not the plain spend / income. */
export function kindTag(it: TransactionItem): string | null {
  if (it.kind == null || it.kind === 'SPEND' || it.kind === 'INCOME') return null;
  if (it.kind === 'TRANSFER') return 'Self transfer';
  return KIND_LABEL[it.kind] ?? it.kind;
}

export function PaymentTypeSheet({
  item,
  setKind,
  onDone,
  onCancel,
}: {
  item: TransactionItem;
  setKind: (id: string, kind: string) => Promise<void>;
  onDone: () => void;
  onCancel: () => void;
}) {
  const t = useTheme();
  const direction = item.direction === 'CR' ? 'CR' : 'DR';
  const options = paymentTypeOptions(direction);
  const current = item.kind ?? null;
  const [picked, setPicked] = useState<string | null>(options.some((o) => o.kind === current) ? current : null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);

  const save = async () => {
    if (picked === null || item.id == null) return;
    setBusy(true);
    setError(null);
    try {
      await setKind(item.id, picked);
      onDone();
    } catch (e) {
      setError(errorCode(e));
      setBusy(false);
    }
  };

  const otherKind = current !== null && !options.some((o) => o.kind === current);
  return (
    <View style={[styles.sheet, { backgroundColor: t.bg.page }]}>
      <AppText variant="title">Payment type</AppText>
      <AppText tone="soft">
        {`${item.merchant?.name ?? 'Payment'} · ${direction === 'DR' ? '-' : '+'}${formatInr(paise(item.amountPaise))}`}
      </AppText>
      {otherKind && <AppText tone="soft">{`Now: ${KIND_LABEL[current] ?? current}`}</AppText>}
      <View style={styles.options}>
        {options.map((o) => {
          const on = picked === o.kind;
          return (
            <Pressable
              key={o.kind}
              accessibilityRole="radio"
              accessibilityLabel={o.label}
              accessibilityState={{ checked: on }}
              onPress={() => setPicked(o.kind)}
              style={[styles.option, { backgroundColor: on ? t.inverse : t.bg.control }]}
            >
              <AppText style={{ color: on ? t.onInverse : t.text.primary }}>{o.label}</AppText>
            </Pressable>
          );
        })}
      </View>
      <AppText variant="caption" tone="muted">
        {direction === 'DR'
          ? 'Self transfer: money moved to another account of yours, so it is not counted as spend.'
          : 'Self transfer: money from another account of yours, so it is not counted as income.'}{' '}
        The category stays as it is.
      </AppText>
      {error !== null && <AppText style={{ color: t.status.error }}>Not saved: {error}</AppText>}
      <View style={styles.buttons}>
        <PillButton label="Cancel" kind="secondary" onPress={onCancel} />
        <PillButton label="Save" disabled={busy || picked === null || picked === current} onPress={() => void save()} />
      </View>
    </View>
  );
}

const styles = StyleSheet.create({
  sheet: { padding: space.xl, gap: space.m, borderTopLeftRadius: radius.card, borderTopRightRadius: radius.card },
  options: { gap: space.s },
  option: { borderRadius: radius.pill, paddingVertical: space.m, paddingHorizontal: space.l },
  buttons: { flexDirection: 'row', justifyContent: 'flex-end', gap: space.s },
});
