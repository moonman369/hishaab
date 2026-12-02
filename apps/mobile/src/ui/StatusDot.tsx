import { space } from '@hishaab/tokens';
import { StyleSheet, View } from 'react-native';
import { AppText } from './AppText';
import { useTheme } from './theme';

export type Tone = 'ok' | 'warn' | 'error' | 'neutral';

/** A coloured dot that always has a text label next to it (status is never colour alone). */
export function StatusDot({ tone, label }: { tone: Tone; label: string }) {
  const t = useTheme();
  const color = { ok: t.status.ok, warn: t.accent.gold, error: t.status.error, neutral: t.text.muted }[tone];
  return (
    <View style={styles.row}>
      <View style={[styles.dot, { backgroundColor: color }]} />
      <AppText variant="caption" tone="soft">
        {label}
      </AppText>
    </View>
  );
}

const styles = StyleSheet.create({
  row: { flexDirection: 'row', alignItems: 'center', gap: space.s },
  dot: { width: 8, height: 8, borderRadius: 4 },
});
