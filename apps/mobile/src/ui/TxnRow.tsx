import MaterialIcons from '@expo/vector-icons/MaterialIcons';
import type { TransactionItem } from '@hishaab/api';
import { formatInr, formatIstTime, paise } from '@hishaab/core';
import { space } from '@hishaab/tokens';
import { Pressable, StyleSheet, View } from 'react-native';
import { CATEGORY_SOURCE_TAG, needsReview } from '../features/transactions/filters';
import { kindTag } from '../features/transactions/paymentType';
import { AmountLockup } from './AmountLockup';
import { AppText } from './AppText';
import { useTheme } from './theme';

/** Kinds that count as neither spend nor income: shown without the debit / credit colour. */
const NOT_COUNTED = new Set(['TRANSFER', 'CC_PAYMENT', 'REVERSAL']);

/** Who it was with: the merchant, else the kind of payment ("UPI payment"). */
export function rowTitle(it: TransactionItem): string {
  if (it.merchant?.name != null) return it.merchant.name;
  return it.channel == null || it.channel === 'OTHER' ? 'Payment' : `${it.channel} payment`;
}

/**
 * One transaction in a list (R-M052-2): merchant, amount lockup (sign + arrow), account, category with where it came
 * from, and a needs-review mark (AC-M052-3). Optional API fields can be JSON null, so every check uses `== null`.
 */
export function TxnRow({ item, onPress, onLongPress }: { item: TransactionItem; onPress?: () => void; onLongPress?: () => void }) {
  const t = useTheme();
  const tag = item.categorySource == null || item.categorySource === 'NONE' ? null : (CATEGORY_SOURCE_TAG[item.categorySource] ?? item.categorySource);
  const category = item.category?.name == null ? 'Uncategorised' : tag === null ? item.category.name : `${item.category.name} · ${tag}`;
  const typeTag = kindTag(item);
  const details = [item.account?.nickname, category, item.txnTime == null ? null : formatIstTime(item.txnTime)].filter((x) => x != null).join(' · ');
  const hidden = item.status === 'HIDDEN';

  return (
    <Pressable
      testID={item.id == null ? undefined : `txn-row-${item.id}`}
      disabled={onPress === undefined && onLongPress === undefined}
      onPress={onPress}
      onLongPress={onLongPress}
      accessibilityRole={onPress === undefined ? undefined : 'button'}
      accessibilityHint={onLongPress === undefined ? undefined : 'Long press to change the payment type'}
      style={[styles.row, hidden && styles.hidden]}
    >
      <View style={styles.text}>
        <View style={styles.titleRow}>
          {needsReview(item) && (
            <View accessible accessibilityLabel="Needs review">
              <MaterialIcons name="error-outline" size={16} color={t.status.review} />
            </View>
          )}
          <AppText numberOfLines={1} style={styles.title}>
            {rowTitle(item)}
          </AppText>
          {typeTag !== null && (
            <View accessible accessibilityLabel={`Type: ${typeTag}`} style={[styles.badge, { backgroundColor: t.bg.control }]}>
              <MaterialIcons name={item.kind === 'TRANSFER' ? 'swap-horiz' : 'label-outline'} size={14} color={t.accent.gold} />
              <AppText variant="caption">{typeTag}</AppText>
            </View>
          )}
        </View>
        <AppText variant="caption" tone="muted" numberOfLines={1}>
          {hidden ? `Hidden · ${details}` : details}
        </AppText>
      </View>
      {item.direction == null ? (
        <AppText>{formatInr(paise(item.amountPaise))}</AppText>
      ) : (
        <AmountLockup paise={paise(item.amountPaise)} direction={item.direction} neutral={NOT_COUNTED.has(item.kind ?? '')} />
      )}
    </Pressable>
  );
}

const styles = StyleSheet.create({
  row: { flexDirection: 'row', alignItems: 'center', gap: space.m, paddingVertical: space.m },
  hidden: { opacity: 0.6 },
  text: { flex: 1, gap: 2 },
  titleRow: { flexDirection: 'row', alignItems: 'center', gap: space.xs },
  title: { flexShrink: 1 },
  badge: { flexDirection: 'row', alignItems: 'center', gap: 2, borderRadius: 10, paddingHorizontal: 6, paddingVertical: 1 },
});
