import { type Theme, themes } from '@hishaab/tokens';
import { createContext, useContext } from 'react';
import type { ThemePreference } from '../prefs';

/** R-M050-4: the system scheme unless you picked one. Dark when the system does not say (the design's base). */
export function resolveTheme(pref: ThemePreference, system: 'light' | 'dark' | null | undefined): Theme {
  if (pref === 'light' || pref === 'dark') return themes[pref];
  return system === 'light' ? themes.light : themes.dark;
}

export const ThemeContext = createContext<Theme>(themes.dark);

export function useTheme(): Theme {
  return useContext(ThemeContext);
}
