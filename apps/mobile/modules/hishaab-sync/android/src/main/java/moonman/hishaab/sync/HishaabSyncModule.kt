package moonman.hishaab.sync

import `in`.moonman.hishaab.sync.auth.GoogleSignIn
import `in`.moonman.hishaab.sync.core.SyncCore
import expo.modules.kotlin.exception.CodedException
import expo.modules.kotlin.functions.Coroutine
import expo.modules.kotlin.modules.Module
import expo.modules.kotlin.modules.ModuleDefinition

/**
 * Why this package (decision 2026-11-28): Expo autolinking writes this class name verbatim into generated Kotlin
 * (ExpoModulesPackageList.kt) without escaping keywords, so a package segment named `in` breaks the build.
 * Only this entry class lives outside `in.moonman.hishaab.sync`; the app id stays `in.moonman.hishaab`.
 *
 * The Expo bridge for the sync worker (SPEC §4.7). Bridge functions return plain JSON-able values. */
class HishaabSyncModule : Module() {
  override fun definition() = ModuleDefinition {
    Name("HishaabSync")

    // SPEC-M002 bring-up: proves JS → Kotlin works and sync-core is compiled in.
    Function("ping") {
      "pong · sync-core ${SyncCore.VERSION}"
    }

    // SPEC-M010: Google ID token from Credential Manager.
    AsyncFunction("googleIdToken") Coroutine { webClientId: String ->
      val activity = appContext.currentActivity ?: throw CodedException("CONFIG_ERROR", "no activity to show sign-in", null)
      GoogleSignIn.idToken(activity, webClientId)
    }
  }
}
