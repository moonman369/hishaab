import { font, radius, size, space } from '@hishaab/tokens';
import { Pressable, StyleSheet, Text } from 'react-native';
import { useTheme } from './theme';

/** Pill button (HLD §6.2). `primary` = solid inverted pill; `secondary` = control-coloured. */
export function PillButton({
  label,
  onPress,
  kind = 'primary',
  disabled = false,
}: {
  label: string;
  onPress: () => void;
  kind?: 'primary' | 'secondary';
  disabled?: boolean;
}) {
  const t = useTheme();
  const primary = kind === 'primary';
  return (
    <Pressable
      accessibilityRole="button"
      accessibilityLabel={label}
      accessibilityState={{ disabled }}
      disabled={disabled}
      onPress={onPress}
      style={({ pressed }) => [
        styles.pill,
        { backgroundColor: primary ? t.inverse : t.bg.control, opacity: disabled ? 0.4 : pressed ? 0.8 : 1 },
      ]}
    >
      <Text style={[styles.label, { color: primary ? t.onInverse : t.text.primary }]}>{label}</Text>
    </Pressable>
  );
}

const styles = StyleSheet.create({
  pill: { borderRadius: radius.pill, paddingVertical: space.m, paddingHorizontal: space.xl, alignItems: 'center' },
  label: { fontFamily: font.semibold, fontSize: size.body },
});
