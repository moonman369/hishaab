import MaterialIcons from '@expo/vector-icons/MaterialIcons';
import { formatInr, type Paise } from '@hishaab/core';
import { font, size as sizes } from '@hishaab/tokens';
import { StyleSheet, Text, View } from 'react-native';
import { useTheme } from './theme';

/**
 * A money amount with its direction (R-M050-1): sign **and** arrow, plus colour, never colour alone.
 * `paise` is the unsigned amount as the backend gives it; `direction` says which way it went. `neutral`: money that
 * counts as neither spend nor income (a self transfer) keeps its sign and arrow but not the debit / credit colour.
 */
export function AmountLockup({
  paise,
  direction,
  size = 'body',
  neutral = false,
}: {
  paise: Paise;
  direction: 'DR' | 'CR';
  size?: 'body' | 'large';
  neutral?: boolean;
}) {
  const t = useTheme();
  const debit = direction === 'DR';
  const color = neutral ? t.text.soft : debit ? t.money.debit : t.money.credit;
  const unsigned = formatInr(paise, { sign: 'never' });
  const fontSize = size === 'large' ? sizes.amount : sizes.title;
  return (
    <View accessible accessibilityLabel={`${debit ? 'Debit' : 'Credit'} ${unsigned}`} style={styles.row}>
      <MaterialIcons
        testID={debit ? 'amount-arrow-down' : 'amount-arrow-up'}
        name={debit ? 'arrow-downward' : 'arrow-upward'}
        size={fontSize * 0.8}
        color={color}
      />
      <Text testID="amount-text" style={[styles.amount, { color, fontSize }]}>{`${debit ? '-' : '+'}${unsigned}`}</Text>
    </View>
  );
}

const styles = StyleSheet.create({
  row: { flexDirection: 'row', alignItems: 'center', gap: 2 },
  // HLD §6.2: big bold italic amounts.
  amount: { fontFamily: font.boldItalic },
});
