import { radius, space } from '@hishaab/tokens';
import type { ReactNode } from 'react';
import { StyleSheet, View, type ViewProps } from 'react-native';
import { AppText } from './AppText';
import { useTheme } from './theme';

/** See-through rounded panel (HLD §6.2). */
export function Card({ style, children, ...rest }: ViewProps & { children: ReactNode }) {
  const t = useTheme();
  return (
    <View {...rest} style={[styles.card, { backgroundColor: t.bg.panel, borderColor: t.border }, style]}>
      {children}
    </View>
  );
}

/** A labelled number in a card; `value` is any node (e.g. an AmountLockup). */
export function MetricCard({ label, value, footnote }: { label: string; value: ReactNode; footnote?: string }) {
  return (
    <Card>
      <AppText variant="caption" tone="muted">
        {label}
      </AppText>
      {typeof value === 'string' ? <AppText variant="heading">{value}</AppText> : value}
      {footnote !== undefined && (
        <AppText variant="caption" tone="soft">
          {footnote}
        </AppText>
      )}
    </Card>
  );
}

const styles = StyleSheet.create({
  card: { borderRadius: radius.card, padding: space.l, gap: space.s, borderWidth: StyleSheet.hairlineWidth },
});
