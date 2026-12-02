import { createContext, type ReactNode, useCallback, useContext, useEffect, useState } from 'react';
import { secureStore } from './auth/instance';
import { DEFAULT_PREFS, type Prefs, PrefsStore } from './prefs';

export const prefsStore = new PrefsStore(secureStore);

interface PrefsValue {
  /** null while loading from the store. */
  prefs: Prefs | null;
  update: (change: Partial<Prefs>) => Promise<void>;
  /** Re-read after something else wrote the store (e.g. enableAppLock). */
  reload: () => Promise<void>;
}

const PrefsContext = createContext<PrefsValue>({ prefs: DEFAULT_PREFS, update: async () => undefined, reload: async () => undefined });

export function PrefsProvider({ children }: { children: ReactNode }) {
  const [prefs, setPrefs] = useState<Prefs | null>(null);

  const reload = useCallback(async () => {
    setPrefs(await prefsStore.read().catch(() => DEFAULT_PREFS));
  }, []);

  const update = useCallback(async (change: Partial<Prefs>) => {
    setPrefs(await prefsStore.update(change));
  }, []);

  useEffect(() => {
    void reload();
  }, [reload]);

  return <PrefsContext.Provider value={{ prefs, update, reload }}>{children}</PrefsContext.Provider>;
}

export function usePrefs(): PrefsValue {
  return useContext(PrefsContext);
}
