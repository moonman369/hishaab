import { NativeModule, requireNativeModule } from 'expo';

/**
 * Typed TS API of the Kotlin sync module (SPEC §4.7). Grows spec by spec; today only the
 * SPEC-M002 bring-up call exists.
 */
declare class HishaabSyncModule extends NativeModule {
  /** Returns a short string from Kotlin, including the sync-core version it was built with. */
  ping(): string;
}

export default requireNativeModule<HishaabSyncModule>('HishaabSync');
