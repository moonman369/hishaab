package `in`.moonman.hishaab.sync

import `in`.moonman.hishaab.sync.core.SyncCore
import expo.modules.kotlin.modules.Module
import expo.modules.kotlin.modules.ModuleDefinition

/** The Expo bridge for the sync worker (SPEC §4.7). Bridge functions return plain JSON-able values. */
class HishaabSyncModule : Module() {
  override fun definition() = ModuleDefinition {
    Name("HishaabSync")

    // SPEC-M002 bring-up: proves JS → Kotlin works and sync-core is compiled in.
    Function("ping") {
      "pong · sync-core ${SyncCore.VERSION}"
    }
  }
}
