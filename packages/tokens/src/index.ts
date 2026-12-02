/**
 * Design tokens (HLD §6.2, SPEC-M050): named once, values per theme. Colours are contrast-checked in
 * `test/tokens.test.ts` (WCAG AA 4.5:1 for every text-like colour on page, panel and control).
 * Pure TS, no React, so the web app can use the same values.
 */
export type ThemeName = 'dark' | 'light';

export interface Theme {
  name: ThemeName;
  bg: {
    /** Screen background. */
    page: string;
    /** See-through panel (cards) drawn over the page. */
    panel: string;
    /** Inputs, chips, inactive pills. */
    control: string;
  };
  text: { primary: string; soft: string; muted: string };
  accent: { gold: string };
  money: { credit: string; debit: string };
  status: { review: string; ok: string; error: string };
  /** Solid pill for the active item (inverted), and the text on it. */
  inverse: string;
  onInverse: string;
  /** Text on a gold background. */
  onAccent: string;
  /** Hairlines and dividers (not text). */
  border: string;
}

export const themes: Record<ThemeName, Theme> = {
  dark: {
    name: 'dark',
    bg: { page: '#0B0B0C', panel: 'rgba(255,255,255,0.09)', control: '#2A2A2E' },
    text: { primary: '#F5F5F7', soft: '#CFCFD6', muted: '#A3A3AD' },
    accent: { gold: '#F2C14E' },
    money: { credit: '#4ADE80', debit: '#FF7A7A' },
    status: { review: '#FFA94D', ok: '#4ADE80', error: '#FF7A7A' },
    inverse: '#F5F5F7',
    onInverse: '#0B0B0C',
    onAccent: '#0B0B0C',
    border: 'rgba(255,255,255,0.14)',
  },
  light: {
    name: 'light',
    bg: { page: '#F7F6F2', panel: 'rgba(0,0,0,0.04)', control: '#E6E5E0' },
    text: { primary: '#141416', soft: '#3A3A40', muted: '#55555C' },
    accent: { gold: '#7A5600' },
    money: { credit: '#11682F', debit: '#B3261E' },
    status: { review: '#9A4A00', ok: '#11682F', error: '#B3261E' },
    inverse: '#141416',
    onInverse: '#F7F6F2',
    onAccent: '#FFFFFF',
    border: 'rgba(0,0,0,0.12)',
  },
};

/** Mobile radii (HLD §6.2: 20 / 24 on mobile, 32 / 36 on web). */
export const radius = { card: 20, pill: 24, control: 12 } as const;

export const space = { xs: 4, s: 8, m: 12, l: 16, xl: 24, xxl: 32 } as const;

/** Urbanist (HLD §6.2). Family names match the loaded font files. */
export const font = {
  regular: 'Urbanist_400Regular',
  medium: 'Urbanist_500Medium',
  semibold: 'Urbanist_600SemiBold',
  bold: 'Urbanist_700Bold',
  boldItalic: 'Urbanist_700Bold_Italic',
} as const;

export const size = { caption: 12, body: 15, title: 18, heading: 24, amount: 32 } as const;

// ---- Contrast (WCAG 2.x)

type Rgb = [number, number, number];

function parse(colour: string): { rgb: Rgb; alpha: number } {
  const hex = /^#([0-9a-f]{6})$/i.exec(colour);
  if (hex?.[1] !== undefined) {
    const h = hex[1];
    return { rgb: [0, 2, 4].map((i) => parseInt(h.slice(i, i + 2), 16)) as Rgb, alpha: 1 };
  }
  const rgba = /^rgba?\((\d+),\s*(\d+),\s*(\d+)(?:,\s*([\d.]+))?\)$/i.exec(colour);
  if (rgba !== null) {
    return { rgb: [Number(rgba[1]), Number(rgba[2]), Number(rgba[3])], alpha: rgba[4] === undefined ? 1 : Number(rgba[4]) };
  }
  throw new Error(`unsupported colour: ${colour}`);
}

const toHex = (rgb: Rgb) => `#${rgb.map((v) => v.toString(16).padStart(2, '0')).join('').toUpperCase()}`;

/** A see-through colour drawn over an opaque background, as an opaque hex colour. */
export function over(colour: string, background: string): string {
  const fg = parse(colour);
  const bg = parse(background);
  return toHex(fg.rgb.map((v, i) => Math.round(v * fg.alpha + (bg.rgb[i] ?? 0) * (1 - fg.alpha))) as Rgb);
}

function luminance(rgb: Rgb): number {
  const lin = (c: number) => {
    const s = c / 255;
    return s <= 0.03928 ? s / 12.92 : ((s + 0.055) / 1.055) ** 2.4;
  };
  return 0.2126 * lin(rgb[0]) + 0.7152 * lin(rgb[1]) + 0.0722 * lin(rgb[2]);
}

/** WCAG contrast ratio of two opaque colours (1..21). */
export function contrastRatio(a: string, b: string): number {
  const x = luminance(parse(a).rgb);
  const y = luminance(parse(b).rgb);
  return (Math.max(x, y) + 0.05) / (Math.min(x, y) + 0.05);
}
