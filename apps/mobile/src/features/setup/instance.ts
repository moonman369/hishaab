import { registerDevice, updateSettings } from '@hishaab/api';
import { Platform } from 'react-native';
import { HishaabSync } from '../../../modules/hishaab-sync';
import { secureStore } from '../../auth/instance';
import { config } from '../../config';
import { SetupProgressStore } from './progress';
import type { SetupDeps } from './SetupFlow';

export const setupProgress = new SetupProgressStore(secureStore);

/** `Platform.constants` on Android carries the maker and model (React Native's PlatformConstants). */
function deviceInfo(): SetupDeps['device'] {
  const c = Platform.constants as { Manufacturer?: string; Brand?: string; Model?: string };
  const maker = c.Manufacturer ?? c.Brand ?? '';
  const pretty = maker.toLowerCase() === 'oneplus' ? 'OnePlus' : maker.charAt(0).toUpperCase() + maker.slice(1);
  return { defaultName: [pretty, c.Model].filter(Boolean).join(' ') || 'Android phone', manufacturer: maker };
}

/** The real setup dependencies: bridge, generated API client (user session) and the Keystore-backed store. */
export function setupDeps(onFinished: () => void): SetupDeps {
  return {
    sync: HishaabSync,
    registerDevice: (name) => registerDevice({ name }),
    // Q-M2 (2026-12-02): the server allowlist becomes exactly your ticked senders (it replaces ["*"]).
    saveServerAllowlist: async (middleParts) => {
      await updateSettings({ 'senders.allowlist': middleParts });
    },
    progress: setupProgress,
    apiBase: config.apiBase,
    device: deviceInfo(),
    onFinished,
  };
}
