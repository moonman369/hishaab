import { font, type Theme } from '@hishaab/tokens';
import { useMemo } from 'react';
import { StyleSheet, Text as RNText, type TextProps, type TextStyle } from 'react-native';
import { useTheme } from './theme';

/** Android does not pick a weight from one family name, so a weight maps to its own Urbanist file. */
function family(weight: TextStyle['fontWeight']): string {
  switch (String(weight ?? '400')) {
    case '700':
    case '800':
    case '900':
    case 'bold':
      return font.bold;
    case '600':
      return font.semibold;
    case '500':
      return font.medium;
    default:
      return font.regular;
  }
}

/**
 * Drop-in for React Native's `Text`: the theme's text colour and Urbanist by default (SPEC-M050). A colour or
 * font family in `style` still wins.
 */
export function Text({ style, ...rest }: TextProps) {
  const t = useTheme();
  const flat = StyleSheet.flatten(style) ?? {};
  const { fontWeight, ...others } = flat;
  return <RNText {...rest} style={[{ color: t.text.primary, fontFamily: family(fontWeight) }, others]} />;
}

/** Theme-dependent styles, built once per theme. `make` must be defined at module level. */
export function useStyles<T>(make: (t: Theme) => T): T {
  const t = useTheme();
  return useMemo(() => make(t), [t, make]);
}
