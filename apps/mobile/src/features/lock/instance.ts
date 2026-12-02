import * as LocalAuthentication from 'expo-local-authentication';
import { HishaabSync } from '../../../modules/hishaab-sync';
import type { LockApi } from './LockGate';

/** The real app lock: fingerprint / face, or the phone's PIN, pattern or password as a fallback. */
export const lockApi: LockApi = {
  async canAuthenticate() {
    const level = await LocalAuthentication.getEnrolledLevelAsync();
    return level !== LocalAuthentication.SecurityLevel.NONE;
  },
  async authenticate() {
    const r = await LocalAuthentication.authenticateAsync({ promptMessage: 'Unlock Hishaab', disableDeviceFallback: false });
    return r.success;
  },
  setSecureScreen: (on) => HishaabSync.setSecureScreen(on),
};
