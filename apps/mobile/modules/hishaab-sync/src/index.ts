import { NativeModule, requireNativeModule } from 'expo';

/**
 * Typed TS API of the Kotlin sync module (SPEC §4.7). Grows spec by spec.
 * Errors are thrown as `{code, message}` (R-M023-4); branch on `code`.
 */
declare class HishaabSyncModule extends NativeModule {
  /** SPEC-M002 bring-up: a short string from Kotlin, including the sync-core version. */
  ping(): string;
  /** SPEC-M010: errors CANCELLED | NO_CREDENTIAL | CONFIG_ERROR. */
  googleIdToken(webClientId: string): Promise<{ idToken: string }>;
}

export default requireNativeModule<HishaabSyncModule>('HishaabSync');
