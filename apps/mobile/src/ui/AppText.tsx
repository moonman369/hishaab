import { font, size } from '@hishaab/tokens';
import { Text, type TextProps } from 'react-native';
import { useTheme } from './theme';

type Variant = 'body' | 'caption' | 'title' | 'heading';
type Tone = 'primary' | 'soft' | 'muted';

const VARIANT: Record<Variant, { fontFamily: string; fontSize: number }> = {
  body: { fontFamily: font.regular, fontSize: size.body },
  caption: { fontFamily: font.medium, fontSize: size.caption },
  title: { fontFamily: font.semibold, fontSize: size.title },
  heading: { fontFamily: font.bold, fontSize: size.heading },
};

/** Text in Urbanist with the theme's colours. */
export function AppText({ variant = 'body', tone = 'primary', style, ...rest }: TextProps & { variant?: Variant; tone?: Tone }) {
  const t = useTheme();
  return <Text {...rest} style={[VARIANT[variant], { color: t.text[tone] }, style]} />;
}
